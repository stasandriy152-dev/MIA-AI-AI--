package com.mia.ai.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.mia.ai.courier.CourierControl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Presses buttons and types into another app (a messenger, the messages app) through phone control,
 * on the user's voice command. Screen text is only looked at on the phone, never stored.
 */
object ScreenActions {
    private class Node(val node: AccessibilityNodeInfo, val label: String, val bounds: Rect)

    enum class Typed { SENT, NO_FIELD, NO_SEND }

    /** The window of [pkg] (or the active app's when null), if it is on the screen. */
    private fun root(s: AccessibilityService, pkg: String?): AccessibilityNodeInfo? {
        val roots = runCatching {
            s.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedBy { if (it.isActive) 0 else 1 }.mapNotNull { it.root }
        }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(s.rootInActiveWindow) }
        return if (pkg != null) roots.firstOrNull { it.packageName?.toString() == pkg }
        else roots.firstOrNull { it.packageName?.toString() != s.packageName }
    }

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<Node>, depth: Int = 0) {
        if (n == null || depth > 40 || out.size > 500 || !n.isVisibleToUser) return
        val label = (n.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: n.text?.toString()).orEmpty().trim()
        if (label.isNotEmpty() || n.isEditable) {
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (r.width() > 0 && r.height() > 0) out += Node(n, label, r)
        }
        for (i in 0 until n.childCount) collect(n.getChild(i), out, depth + 1)
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p: AccessibilityNodeInfo? = n
        var hops = 0
        while (p != null && hops < 5) {
            if (p.isClickable) return p
            p = p.parent; hops++
        }
        return null
    }

    /** The best button for [words] on the screen: exact label = 100, starts/ends with it = 70 (see CourierControl.labelScore). */
    private fun find(s: AccessibilityService, pkg: String?, words: List<String>, exact: Boolean, topOnly: Boolean): Node? {
        val r = root(s, pkg) ?: return null
        val nodes = ArrayList<Node>().also { collect(r, it) }
        val screenH = s.resources.displayMetrics.heightPixels
        return nodes.asSequence()
            .filter { it.label.length <= 40 && !it.node.isEditable }
            .filter { !topOnly || it.bounds.top < screenH / 4 }
            .map { it to CourierControl.labelScore(it.label, words) }
            .filter { (n, sc) -> sc >= (if (exact) 100 else 70) && clickable(n.node) != null }
            .maxByOrNull { it.second }?.first
    }

    private suspend fun click(s: AccessibilityService, n: Node): Boolean {
        val target = clickable(n.node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val path = Path().apply { moveTo(n.bounds.exactCenterX(), n.bounds.exactCenterY()) }
        val done = CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        val sent = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        return sent && (withTimeoutOrNull(1500) { done.await() } ?: false)
    }

    /** Presses the button now if it is on the screen ([onlyDialog]: only an exact label, e.g. a "Call" confirmation). */
    suspend fun press(pkg: String?, words: List<String>, onlyDialog: Boolean = false): Boolean {
        val s = SofiaAccessibilityService.instance ?: return false
        val n = find(s, pkg, words, exact = onlyDialog, topOnly = false) ?: return false
        return click(s, n)
    }

    /** Waits up to [timeoutMs] for the button to appear (the app is still opening), then presses it. */
    suspend fun pressWhenShown(pkg: String?, words: List<String>, timeoutMs: Long, exact: Boolean = false, topOnly: Boolean = false): Boolean {
        val s = SofiaAccessibilityService.instance ?: return false
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            val n = find(s, pkg, words, exact, topOnly)
            if (n != null) return click(s, n)
            delay(350)
        }
        return false
    }

    /** Types [text] into the message box of [pkg] (when the app opens with it) and presses Send. */
    suspend fun typeAndSend(pkg: String, text: String, sendWords: List<String>, timeoutMs: Long = 7000): Typed {
        val s = SofiaAccessibilityService.instance ?: return Typed.NO_FIELD
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var box: AccessibilityNodeInfo? = null
        while (box == null && SystemClock.elapsedRealtime() < end) {
            box = root(s, pkg)?.let { r -> ArrayList<Node>().also { collect(r, it) } }
                ?.filter { it.node.isEditable }?.maxByOrNull { it.bounds.top }?.node // the chat's box is at the bottom
            if (box == null) delay(350)
        }
        box ?: return Typed.NO_FIELD
        delay(300)
        val already = box.text?.toString()?.trim() == text.trim()
        if (!already) {
            box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            box.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            if (!box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return Typed.NO_FIELD
        }
        // The Send button appears once there is text.
        return if (pressWhenShown(pkg, sendWords, timeoutMs = 2500)) Typed.SENT else Typed.NO_SEND
    }
}
