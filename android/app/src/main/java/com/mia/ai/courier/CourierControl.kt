package com.mia.ai.courier

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.mia.ai.phone.SofiaAccessibilityService
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hands-free work in courier apps (Glovo Couriers, Bolt Courier and similar): Sofia finds a button on the
 * screen by its words (Ukrainian / Russian / English) or by the button the user taught her, and presses it
 * when the user asks by voice. She reads a new order offer aloud (money, distance, address).
 *
 * Safety: an order is accepted ONLY on the user's explicit command ("Соню, бери"). Nothing is ever pressed
 * on its own.
 */
object CourierControl {
    private const val TAG = "Courier"
    private const val PREFS = "sofia_courier"

    /** What the user can ask for, with the words such a button usually carries. */
    enum class Action(val id: String, val uk: String, val words: List<String>) {
        ACCEPT("accept", "прийняти", listOf(
            "прийняти", "прийняти замовлення", "прийняти доставку", "взяти", "взяти замовлення", "беру", "прийміть",
            "accept", "accept order", "accept delivery", "accept offer", "take order", "swipe to accept", "slide to accept",
            "принять", "принять заказ", "взять заказ", "взять", "беру заказ",
        )),
        DECLINE("decline", "відхилити", listOf(
            "відхилити", "відмовитися", "відмовитись", "пропустити", "не брати",
            "decline", "reject", "skip", "pass", "отклонить", "отказаться", "пропустить",
        )),
        PICKED_UP("picked_up", "забрав замовлення", listOf(
            "забрав", "забрала", "забрано", "замовлення забрано", "я забрав", "отримав", "отримав замовлення", "забрати",
            "picked up", "pick up", "collected", "order collected", "i have the order", "confirm pickup",
            "забрал", "заказ получен", "получил заказ", "заказ забран",
        )),
        ARRIVED("arrived", "я на місці", listOf(
            "я на місці", "на місці", "прибув", "прибула", "я прибув", "я тут",
            "arrived", "i'm here", "i am here", "i've arrived", "at the door", "i'm outside",
            "я на месте", "на месте", "прибыл", "я прибыл",
        )),
        DELIVERED("delivered", "доставлено", listOf(
            "доставлено", "доставив", "доставила", "замовлення доставлено", "завершити", "завершити доставку", "передав",
            "delivered", "complete", "complete delivery", "swipe to complete", "slide to complete", "swipe to deliver", "finish", "finish delivery", "order delivered", "mark as delivered",
            "доставлен", "доставил", "заказ доставлен", "завершить", "завершить доставку",
        )),
        NAVIGATE("navigate", "маршрут", listOf(
            "навігація", "маршрут", "почати навігацію", "прокласти маршрут", "відкрити карту", "карта",
            "navigate", "navigation", "directions", "route", "start navigation", "open map", "map",
            "навигация", "построить маршрут", "открыть карту",
        )),
        CALL("call", "зателефонувати", listOf(
            "зателефонувати", "подзвонити", "дзвінок", "зателефонувати клієнту",
            "call", "call customer", "call client", "phone", "позвонить", "звонок", "позвонить клиенту",
        )),
        CHAT("chat", "чат", listOf(
            "чат", "написати", "повідомлення", "написати клієнту",
            "chat", "message", "send message", "chat with customer", "написать", "сообщение", "написать клиенту",
        )),
        ONLINE("online", "вийти на лінію", listOf(
            "вийти онлайн", "вийти в онлайн", "перейти в онлайн", "онлайн",
            "вийти на лінію", "на лінію", "почати зміну", "почати", "почати роботу", "розпочати", "почати сесію",
            "go online", "online", "start shift", "start working", "start", "start session",
            "выйти онлайн", "выйти в онлайн", "выйти на линию", "на линию", "начать смену", "начать работу", "начать сессию",
        )),
        OFFLINE("offline", "вийти з лінії", listOf(
            "вийти з сесії", "завершити сесію", "вийти офлайн", "перейти в офлайн", "закінчити сесію",
            "end session", "go offline", "log off", "выйти из сессии", "завершить сессию", "выйти офлайн",
            "вийти з лінії", "завершити зміну", "закінчити зміну", "закінчити роботу", "офлайн",
            "go offline", "offline", "end shift", "stop working", "stop",
            "уйти с линии", "закончить смену", "завершить смену",
        )),
        CONFIRM("confirm", "підтвердити", listOf(
            "підтвердити", "підтверджую", "так", "готово", "продовжити", "далі",
            "confirm", "ok", "okay", "yes", "done", "continue", "next", "got it",
            "подтвердить", "да", "ок", "продолжить", "далее",
        ));

        companion object {
            fun of(id: String?): Action? {
                val n = id?.trim()?.lowercase() ?: return null
                return entries.firstOrNull { it.id == n || it.name.lowercase() == n || it.uk == n }
            }
        }
    }

    /** Glovo Couriers is com.glovoapp.courier; other courier apps are recognised by their package/label words. */
    private val KNOWN = setOf("com.glovoapp.courier")
    private val PKG_HINTS = listOf("courier", "kurier", "driver", "rider", "partner")
    private val BRAND_HINTS = listOf("glovo", "bolt", "mtakso", "uklon", "wolt", "uber", "raketa", "rocket")

    /** Words that mean a slider: "проведіть, щоб прийняти" / "swipe to accept". */
    private val SWIPE_WORDS = listOf("провед", "свайп", "потягн", "посунь", "swipe", "slide", "drag", "проведите", "потяните", "сдвиньте")

    // ------------------------------------------------------------------ state

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Read new orders aloud. On by default: it's the main point for a courier. */
    fun announceOrders(c: Context) = prefs(c).getBoolean("announce", true)
    fun setAnnounceOrders(c: Context, v: Boolean) = prefs(c).edit().putBoolean("announce", v).apply()

    @Volatile private var lastCourierPkg: String? = null
    @Volatile private var teaching: Action? = null
    @Volatile private var teachUntil = 0L
    @Volatile private var lastOffer: Offer? = null

    /** An order offer seen on the screen. */
    data class Offer(val pkg: String, val signature: String, val money: String?, val amount: Double?, val summary: String, val at: Long)

    fun isCourierPackage(c: Context, pkg: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == c.packageName) return false
        if (pkg in KNOWN || pkg in learnedPackages(c)) return true
        val p = pkg.lowercase()
        return (BRAND_HINTS.any { it in p } && PKG_HINTS.any { it in p }) || pkg in labelled(c)
    }

    @Volatile private var labelledPkgs: Set<String> = emptySet()
    @Volatile private var labelledAt = 0L

    /** Apps called like "Bolt Courier" / "Glovo Кур'єр", whatever their package name is (refreshed every 10 min). */
    private fun labelled(c: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        if (labelledAt == 0L || now - labelledAt > 600_000) {
            labelledAt = now
            labelledPkgs = runCatching { installedCourierApps(c).map { it.first }.toSet() }.getOrDefault(emptySet())
        }
        return labelledPkgs
    }

    private fun learnedPackages(c: Context): Set<String> = prefs(c).getStringSet("pkgs", emptySet()) ?: emptySet()

    private fun appLabel(c: Context, pkg: String): String = runCatching {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** Courier apps installed on the phone, e.g. "Glovo Couriers", for the voice model. */
    fun installedCourierApps(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList()).mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            val label = ri.loadLabel(pm).toString()
            val l = label.lowercase()
            val byLabel = BRAND_HINTS.any { it in l } && listOf("courier", "кур'єр", "курьер", "driver", "водій", "partner", "rider").any { it in l }
            val p = pkg.lowercase()
            val byPkg = pkg in KNOWN || pkg in learnedPackages(c) || (BRAND_HINTS.any { it in p } && PKG_HINTS.any { it in p })
            if (byPkg || byLabel) pkg to label else null
        }.distinctBy { it.first }
    }

    // ------------------------------------------------------------------ screen reading

    /** One visible piece of text / button on the screen. */
    private class Item(val node: AccessibilityNodeInfo, val text: String, val norm: String, val viewId: String?,
                       val bounds: Rect, val clickable: Boolean, val slider: Boolean)

    private class Screen(val pkg: String, val items: List<Item>) {
        val texts get() = items.map { it.text }.filter { it.isNotBlank() }.distinct()
    }

    /** The courier app's window if one is visible (also a pop-up offer over another app), else the active app's. */
    private fun readWindow(s: AccessibilityService, courierOnly: Boolean): Screen? {
        val roots = runCatching {
            s.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
                .sortedBy { if (it.isActive) 0 else 1 }.mapNotNull { it.root }
        }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(s.rootInActiveWindow) }
        val root = roots.firstOrNull { isCourierPackage(s, it.packageName?.toString()) }
            ?: if (courierOnly) null else roots.firstOrNull { it.packageName?.toString() != s.packageName } ?: roots.firstOrNull()
        root ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val items = ArrayList<Item>()
        collect(root, items, 0)
        return Screen(pkg, items)
    }

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<Item>, depth: Int) {
        if (n == null || depth > 40 || out.size > 400) return
        if (!n.isVisibleToUser) return
        val text = (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()).orEmpty().trim()
        val cls = n.className?.toString().orEmpty()
        val slider = "SeekBar" in cls || "Slider" in cls || SWIPE_WORDS.any { it in text.lowercase() }
        if (text.isNotEmpty() || n.isClickable || slider) {
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (r.width() > 0 && r.height() > 0) out += Item(n, text, norm(text), n.viewIdResourceName, r, n.isClickable, slider)
        }
        for (i in 0 until n.childCount) collect(n.getChild(i), out, depth + 1)
    }

    /** Lower case, no accents or punctuation, single spaces: "  Прийняти! " → "прииняти" (й loses its mark on both sides). */
    fun norm(s: String): String =
        java.text.Normalizer.normalize(s.lowercase().replace('ё', 'е'), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    /** How well a label matches the action's words, 0 = no; a real button gets a bonus, plain text half. */
    private fun score(item: Item, words: List<String>): Int {
        val best = labelScore(item.text, words)
        if (best == 0) return 0
        // Plain text (a status line, a title) is a weak match: a real button wins.
        return if (item.clickable || item.slider || clickableParent(item.node) != null) best + 10 else best / 2
    }

    /** The label without numbers: "Прийняти 0:15" (a countdown) is the same button as "Прийняти 0:12". */
    internal fun key(label: String) = norm(label).split(' ').filter { tok -> tok.any { !it.isDigit() } }.joinToString(" ")

    /** 100 = the label is exactly one of [words], 70 = starts/ends with one, 50 = contains one; long texts only match exactly. */
    internal fun labelScore(label: String, words: List<String>): Int {
        val t = key(label)
        if (t.isEmpty()) return 0
        var best = 0
        for (w in words) {
            val nw = norm(w)
            if (nw.isEmpty()) continue
            // A short single word ("взяти", "start", "так") must be the whole label: "Взяти перерву" is not "взяти".
            val loose = ' ' in nw || nw.length >= 7
            val s = when {
                t == nw -> 100
                loose && t.length <= 32 && (t.startsWith("$nw ") || t.endsWith(" $nw")) -> 70
                loose && t.length <= 32 && Regex("(^| )${Regex.escape(nw)}( |$)").containsMatchIn(t) -> 50
                else -> 0
            }
            if (s > best) best = s
        }
        return best
    }

    private fun isButton(it: Item) = it.clickable || it.slider || clickableParent(it.node) != null

    private fun clickableParent(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p: AccessibilityNodeInfo? = n
        var hops = 0
        while (p != null && hops < 6) {
            if (p.isClickable) return p
            p = p.parent
            hops++
        }
        return null
    }

    /** The button the user taught her for [action], if it is on the screen. */
    private fun findLearned(c: Context, screen: Screen, action: Action): Item? {
        val l = learned(c, screen.pkg, action) ?: return null
        return screen.items.firstOrNull { l.viewId != null && it.viewId == l.viewId && (l.text.isEmpty() || key(it.text) == key(l.text)) }
            ?: screen.items.firstOrNull { l.text.isNotEmpty() && key(it.text) == key(l.text) }
            ?: screen.items.firstOrNull { l.viewId != null && it.viewId == l.viewId }
    }

    private fun find(c: Context, screen: Screen, action: Action): Item? {
        // A button the user taught her wins.
        findLearned(c, screen, action)?.let { return it }
        return screen.items.map { it to score(it, action.words) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }

    /** Presses a button: a tap for a normal one, a swipe across it for a slider. */
    private suspend fun press(s: AccessibilityService, item: Item, swipe: Boolean): Boolean {
        if (swipe || item.slider) {
            // A slider: swipe across the whole row from the left edge to the right edge.
            val row = sliderRow(item)
            val y = row.exactCenterY()
            val path = Path().apply { moveTo(row.left + row.width() * 0.06f, y); lineTo(row.right - row.width() * 0.04f, y) }
            return gesture(s, path, 450)
        }
        val target = clickableParent(item.node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = item.bounds
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return gesture(s, path, 60)
    }

    /** The slider's track: the widest of the item and its parents (the label is often only part of it). */
    private fun sliderRow(item: Item): Rect {
        var best = Rect(item.bounds)
        var p = item.node.parent
        var hops = 0
        while (p != null && hops < 3) {
            val r = Rect().also { p!!.getBoundsInScreen(it) }
            if (r.width() > best.width() && r.height() < best.height() * 3) best = r
            p = p.parent
            hops++
        }
        return best
    }

    private suspend fun gesture(s: AccessibilityService, path: Path, ms: Long): Boolean {
        val done = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val sent = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        if (!sent) return false
        return kotlinx.coroutines.withTimeoutOrNull(ms + 1500) { done.await() } ?: false
    }

    // ------------------------------------------------------------------ actions (voice tools)

    /**
     * Presses the button for [action] in the courier app. Returns a short English note for the voice model:
     * it starts with "Pressed" when done.
     */
    suspend fun perform(c: Context, action: Action, openIfHidden: Boolean = true): String {
        val s = SofiaAccessibilityService.instance ?: return NO_SERVICE
        var screen = readWindow(s, courierOnly = true)
        // Not on the screen, but an order notification came: accept / open it from there.
        // Only for an offer (accept / decline): other buttons belong to the order already open in the app.
        if ((action == Action.ACCEPT || action == Action.DECLINE) && (screen == null || find(c, screen, action) == null)) {
            fromNotification(s, action)?.let { return it }
            screen = readWindow(s, courierOnly = true)
        }
        if (screen == null && !openIfHidden) return "No courier app on the screen."
        if (screen == null) {
            // The courier app isn't on the screen: open it (the offer or order stays there) and look again.
            val pkg = recentNotified()?.pkg ?: lastCourierPkg ?: installedCourierApps(c).firstOrNull()?.first
                ?: return "No courier app is open or installed. Ask the user to open Glovo or Bolt first."
            c.packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            delay(1800)
            screen = readWindow(s, courierOnly = true) ?: return "Opened ${appLabel(c, pkg)}, but can't see its screen yet. Ask the user to try again in a moment."
        }
        lastCourierPkg = screen.pkg
        val app = appLabel(c, screen.pkg)
        val item = find(c, screen, action)
            ?: return "No \"${action.uk}\" button on the ${app} screen right now. Buttons visible: ${buttons(screen).take(12).joinToString(", ") { "«$it»" }}. " +
                "If one of them is it, call tap_on_screen with its words. Otherwise tell the user they can teach you this button: " +
                "say \"Соню, запам'ятай кнопку ${action.uk}\" and then tap it once."
        val swipe = learned(c, screen.pkg, action)?.swipe == true
        val offer = lastOffer
        val before = screen.items.map { spot(it) }.toSet()
        val ok = press(s, item, swipe)
        Log.i(TAG, "$action in ${screen.pkg}: «${item.text}» ok=$ok")
        if (!ok) return "Tried to press «${item.text}» in $app but the phone refused. Ask the user to press it."
        if (action == Action.ACCEPT && offer != null && offer.pkg == screen.pkg) countAccepted(c, offer)
        val pressed = "Pressed «${item.text.ifBlank { action.uk }}» in $app"
        // Bolt asks again: "Вийти онлайн" → "Підтвердити", "Вийти з сесії" → "OK". The user already said what they
        // want, so the confirmation that pops up right after is pressed too.
        if (action !in NO_CONFIRM) confirmAfter(s, action, before)?.let { return "$pressed and confirmed «$it»." }
        return "$pressed."
    }

    // Not after accepting: the next screen's "Підтвердити" belongs to the next step (pickup), not to the offer.
    private val NO_CONFIRM = setOf(Action.ACCEPT, Action.NAVIGATE, Action.CHAT, Action.CONFIRM)
    private val CONFIRM_EXTRA = listOf("ок", "ok", "так", "yes", "вийти", "выйти", "завершити", "завершить", "підтвердити вихід")

    /** Where an item is: its words and place, so a button that appears in a new dialog differs from one behind it. */
    private fun spot(it: Item) = "${key(it.text)}@${it.bounds.flattenToString()}"

    /**
     * Waits up to 3 s for a confirmation that appeared after a press (a dialog or a new screen with "Підтвердити",
     * "OK", or the same action's words in a new place) and presses it. Returns its words, or null if none came.
     */
    private suspend fun confirmAfter(s: AccessibilityService, action: Action, before: Set<String>): String? {
        val generic = Action.CONFIRM.words + CONFIRM_EXTRA
        repeat(10) {
            delay(300)
            val sc = readWindow(s, courierOnly = true) ?: return@repeat
            // A new button that is exactly "OK" / "Підтвердити" / "Так", or carries this action's words again.
            val btn = sc.items.filter { spot(it) !in before && it.text.length <= 40 && isButton(it) }
                .map { it to maxOf(if (labelScore(it.text, generic) == 100) 100 else 0, labelScore(it.text, action.words)) }
                .filter { it.second >= 70 }.maxByOrNull { it.second }?.first
                ?: return@repeat
            val ok = press(s, btn, swipe = false)
            Log.i(TAG, "confirm $action: «${btn.text}» ok=$ok")
            return if (ok) btn.text else null
        }
        return null
    }

    /** Presses any button on the current screen by its words (any app). */
    suspend fun tap(c: Context, words: String): String {
        val s = SofiaAccessibilityService.instance ?: return NO_SERVICE
        val screen = readWindow(s, courierOnly = false) ?: return "Can't see the screen."
        val item = screen.items.map { it to score(it, listOf(words)) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            ?: screen.items.filter { it.norm.isNotEmpty() && norm(words) in it.norm && it.norm.length <= 40 }.minByOrNull { it.norm.length }
            ?: return "No «$words» on the screen. Visible buttons: ${buttons(screen).take(15).joinToString(", ") { "«$it»" }}."
        if (isCourierPackage(c, screen.pkg) && labelScore(item.text, Action.ACCEPT.words) >= 70)
            lastOffer?.let { if (it.pkg == screen.pkg) countAccepted(c, it) }
        return if (press(s, item, swipe = false)) "Pressed «${item.text}»." else "The phone refused to press «${item.text}»."
    }

    /**
     * Writes to the customer in the courier app's chat: opens the chat, types [text] and presses Send.
     * Returns "Pressed ..." when sent.
     */
    suspend fun messageCustomer(c: Context, text: String): String {
        if (text.isBlank()) return "No message text."
        val s = SofiaAccessibilityService.instance ?: return NO_SERVICE
        fun field(): AccessibilityNodeInfo? = readWindow(s, courierOnly = true)?.items
            ?.firstOrNull { it.node.isEditable }?.node
        var input = field()
        if (input == null) {
            val r = perform(c, Action.CHAT)
            if (!r.startsWith("Pressed")) return "Couldn't open the chat with the customer. $r"
            repeat(8) { if (input == null) { delay(400); input = field() } }
        }
        val box = input ?: return "Opened the chat but can't find where to type. Ask the user to type it."
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Couldn't type the message. Ask the user to type it."
        delay(300)
        val screen = readWindow(s, courierOnly = true) ?: return "Typed the message but lost the screen; ask the user to press Send."
        val send = screen.items.map { it to score(it, SEND_WORDS) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            ?: return "Typed «$text», but can't find the Send button. Ask the user to press it."
        return if (press(s, send, swipe = false)) "Pressed Send: the customer got «$text»." else "Typed «$text», but the phone refused to press Send."
    }

    private val SEND_WORDS = listOf("надіслати", "відправити", "send", "send message", "отправить", "отправить сообщение")

    /** What is on the screen now (courier app first): texts and buttons, for "що там?", "яка адреса?". */
    fun readScreen(c: Context): String {
        val s = SofiaAccessibilityService.instance ?: return NO_SERVICE
        val screen = readWindow(s, courierOnly = true) ?: readWindow(s, courierOnly = false) ?: return "Can't see the screen."
        val texts = screen.texts.joinToString(" | ").take(1800)
        return "Screen of ${appLabel(c, screen.pkg)}: $texts. Buttons: ${buttons(screen).take(20).joinToString(", ")}. " +
            "Read only what the user asked about, briefly (they are driving)."
    }

    private fun buttons(screen: Screen): List<String> =
        screen.items.filter { it.text.isNotBlank() && it.text.length <= 40 && (it.clickable || clickableParent(it.node) != null || it.slider) }
            .map { it.text }.distinct()

    // ------------------------------------------------------------------ teaching

    private data class Learned(val viewId: String?, val text: String, val swipe: Boolean)

    private fun learned(c: Context, pkg: String, action: Action): Learned? {
        val raw = prefs(c).getString("btn:$pkg:${action.id}", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Learned(o.optString("id").takeIf { it.isNotBlank() }, o.optString("text"), o.optBoolean("swipe"))
        }.getOrNull()
    }

    /** After this, the next button the user taps (or slides) in any app is saved for [action]. */
    fun startTeaching(action: Action): String {
        teaching = action
        teachUntil = SystemClock.elapsedRealtime() + 45_000
        return "Teaching mode for \"${action.uk}\" is on for 45 seconds. Tell the user in one short line: open the courier app and tap " +
            "(or slide) the \"${action.uk}\" button once — you'll remember it. Then end the conversation."
    }

    fun forgetLearned(c: Context) {
        val p = prefs(c)
        p.edit().apply { p.all.keys.filter { it.startsWith("btn:") || it == "pkgs" }.forEach { remove(it) } }.apply()
    }

    fun learnedCount(c: Context): Int = prefs(c).all.keys.count { it.startsWith("btn:") }

    private fun onUserTouched(s: AccessibilityService, e: AccessibilityEvent) {
        val action = teaching ?: return
        if (SystemClock.elapsedRealtime() > teachUntil) { teaching = null; return }
        val pkg = e.packageName?.toString() ?: return
        if (pkg == s.packageName || pkg.startsWith("com.android.systemui")) return
        val node = e.source
        val text = (node?.text?.toString()?.takeIf { it.isNotBlank() } ?: node?.contentDescription?.toString()
            ?: e.text.joinToString(" ").takeIf { it.isNotBlank() } ?: e.contentDescription?.toString()).orEmpty().trim()
        val id = node?.viewIdResourceName
        if (text.isEmpty() && id == null) return
        val swipe = e.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED && e.eventType != AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
        teaching = null
        val p = prefs(s)
        p.edit()
            .putString("btn:$pkg:${action.id}", JSONObject().put("id", id ?: "").put("text", text).put("swipe", swipe).toString())
            .putStringSet("pkgs", (p.getStringSet("pkgs", emptySet()) ?: emptySet()) + pkg)
            .apply()
        lastCourierPkg = pkg
        Log.i(TAG, "learned ${action.id} in $pkg: «$text» id=$id swipe=$swipe")
        say(s, "Запам'ятала: «${text.ifBlank { "ця кнопка" }}» — це ${action.uk}.")
    }

    // ------------------------------------------------------------------ new order offers

    private var lastCheckAt = 0L
    private var lastSpokenSig: String? = null
    private var lastSpokenAt = 0L

    /** Called by the accessibility service for every screen change and tap. */
    fun onEvent(s: AccessibilityService, e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> { onNotification(s, pkg, e); return }
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                if (teaching != null) onUserTouched(s, e)
                // The user pressed "Прийняти" themselves: count it for today's earnings too.
                else if (e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && isCourierPackage(s, pkg)) {
                    val t = (e.source?.text ?: e.text.joinToString(" ")).toString()
                    if (labelScore(t, Action.ACCEPT.words) >= 70) lastOffer?.let { if (it.pkg == pkg) countAccepted(s, it) }
                }
                return
            }
        }
        if (!isCourierPackage(s, pkg)) return
        lastCourierPkg = pkg
        val now = SystemClock.elapsedRealtime()
        if (now - lastCheckAt < 700) return
        lastCheckAt = now
        val screen = runCatching { readWindow(s, courierOnly = true) }.getOrNull() ?: return
        // An offer = an "accept" button is on the screen.
        val accept = screen.items.firstOrNull { score(it, Action.ACCEPT.words) >= 60 }
            ?: findLearned(s, screen, Action.ACCEPT) ?: return
        val texts = screen.texts.filter { it != accept.text }
        val sig = texts.joinToString("|").take(300)
        val money = MONEY.find(texts.joinToString("  "))?.value?.trim()
        val offer = Offer(screen.pkg, sig, money, money?.let { amountOf(it) }, summarize(s, screen.pkg, texts, money), System.currentTimeMillis())
        lastOffer = offer
        if (!announceOrders(s)) return
        if (sig == lastSpokenSig && now - lastSpokenAt < 120_000) return
        if (lastSpokenSig != null && now - lastSpokenAt < 8_000) return
        lastSpokenSig = sig
        lastSpokenAt = now
        val inCall = runCatching { (s.application as com.mia.ai.MiaApp).container.live.state.value.inCall }.getOrDefault(false)
        if (!inCall) say(s, offer.summary)
    }

    // ------------------------------------------------------------------ orders from notifications / SMS

    /** The last order notification from a courier app: lets "Соню, бери" work while another app is on screen. */
    private class Notified(val pkg: String, val notification: android.app.Notification, val at: Long)
    @Volatile private var notified: Notified? = null
    private var lastNotifText: String? = null
    private var lastNotifAt = 0L

    private val SMS_APPS = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
        "com.android.messaging", "com.miui.mms", "com.oneplus.mms")
    private val COURIER_WORDS = listOf("bolt", "болт", "glovo", "глово")
    private val ORDER_WORDS = listOf("замовлен", "заказ", "order", "доставк", "delivery", "пропозиц", "offer", "запит", "request")

    private fun recentNotified(): Notified? = notified?.takeIf { SystemClock.elapsedRealtime() - it.at < 120_000 }

    /**
     * A new order in Glovo or Bolt while another app is open (or the screen is off): it comes as a notification
     * (or an SMS that mentions Bolt/Glovo). Sofia reads it aloud: what, from where, where to, how much.
     */
    private fun onNotification(s: AccessibilityService, pkg: String, e: AccessibilityEvent) {
        val n = e.parcelableData as? android.app.Notification ?: return
        val x = n.extras ?: return
        val title = x.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val body = (x.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(android.app.Notification.EXTRA_TEXT))
            ?.toString().orEmpty().trim()
        val text = listOf(title, body).filter { it.isNotEmpty() }.joinToString(". ")
        if (text.isEmpty()) return
        val low = text.lowercase()
        val courier = isCourierPackage(s, pkg)
        val sms = pkg in SMS_APPS && COURIER_WORDS.any { it in low }
        if (!courier && !sms) return
        // Only orders, not "you're online" / promos: an order word, an amount, or an "accept" button on it.
        val hasAccept = n.actions?.any { a -> labelScore(a.title?.toString().orEmpty(), Action.ACCEPT.words) >= 50 } == true
        if (!hasAccept && MONEY.find(text) == null && ORDER_WORDS.none { it in low }) return
        if (courier) notified = Notified(pkg, n, SystemClock.elapsedRealtime())
        if (!announceOrders(s)) return
        val now = SystemClock.elapsedRealtime()
        if (text == lastNotifText && now - lastNotifAt < 120_000) return
        lastNotifText = text; lastNotifAt = now
        // The same order is also on the screen and was read from there a moment ago.
        if (now - lastSpokenAt < 6_000) return
        val inCall = runCatching { (s.application as com.mia.ai.MiaApp).container.live.state.value.inCall }.getOrDefault(false)
        if (inCall) return
        val app = if (courier) appLabel(s, pkg).replace(Regex("(?i)\\s*(couriers?|кур'єр\\w*)"), "") else "Bolt чи Glovo, есемеска"
        val spoken = MONEY.replace(text.take(260)) { spokenMoney(it.value) }.let { t -> DISTANCE.replace(t) { spokenKm(it.value) } }
        lastSpokenAt = now
        say(s, "$app: $spoken." + if (courier) " Скажи «Соню, бери», щоб прийняти." else "")
    }

    /** Accepts from the notification: its own "Прийняти" button, or opens the offer from it. */
    private suspend fun fromNotification(s: AccessibilityService, action: Action): String? {
        val n = recentNotified() ?: return null
        val button = n.notification.actions?.firstOrNull { a -> labelScore(a.title?.toString().orEmpty(), action.words) >= 50 }
        if (button != null && runCatching { button.actionIntent.send() }.isSuccess) {
            if (action == Action.ACCEPT) lastOffer?.let { if (it.pkg == n.pkg) countAccepted(s, it) }
            return "Pressed «${button.title}» in the ${appLabel(s, n.pkg)} notification."
        }
        // Open the offer from the notification, then look for the button on the screen.
        val opened = runCatching { n.notification.contentIntent?.send(); n.notification.contentIntent != null }.getOrDefault(false)
        if (!opened) s.packageManager.getLaunchIntentForPackage(n.pkg)?.let { runCatching { s.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        repeat(6) {
            delay(400)
            readWindow(s, courierOnly = true)?.let { sc -> find(s, sc, action)?.let { return null } }
        }
        return null
    }

    private val MONEY = Regex(
        "(?:(?:₴|\\$|€|£|zł|pln|lei|грн\\.?|uah)\\s?\\d{1,5}(?:[.,]\\d{1,2})?)|(?:\\d{1,5}(?:[.,]\\d{1,2})?\\s?(?:₴|грн\\.?|uah|zł|pln|lei|ron|€|eur|\\$|kč|czk|ft|huf|₸|руб|₽))",
        RegexOption.IGNORE_CASE,
    )
    private val DISTANCE = Regex("\\d{1,3}(?:[.,]\\d{1,2})?\\s?(?:км|km|м|m)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val MINUTES = Regex("\\d{1,3}\\s?(?:хв|мин|min)\\.?", RegexOption.IGNORE_CASE)
    private val STREET = Regex("(?i)(вул\\.?|вулиця|просп|пр\\.|бульв|пров\\.|провулок|площа|пл\\.|шосе|ул\\.|улица|str\\.?|street|st\\.|ave|avenue|road|rd\\.|al\\.|ul\\.|strada)")

    private fun amountOf(money: String): Double? = Regex("\\d{1,5}(?:[.,]\\d{1,2})?").find(money)?.value?.replace(',', '.')?.toDoubleOrNull()

    /** Labels before the pickup place / the customer's address in offer cards. */
    private val FROM_LABELS = listOf("забрати", "забрати з", "заклад", "ресторан", "магазин", "звідки", "pickup", "pick up", "pick up at",
        "restaurant", "store", "from", "забрать", "откуда", "заведение")
    private val TO_LABELS = listOf("доставити", "доставка", "клієнт", "куди", "адреса клієнта", "drop off", "drop-off", "dropoff",
        "deliver to", "customer", "to", "доставить", "клиент", "куда")

    /** The text right after a label like "Забрати:" (or on the same line after the colon). */
    private fun afterLabel(texts: List<String>, labels: List<String>): String? {
        val ls = labels.map { norm(it) }
        texts.forEachIndexed { i, t ->
            val head = norm(t.substringBefore(':'))
            if (head in ls) {
                val rest = t.substringAfter(':', "").trim()
                if (rest.length >= 3) return rest.take(80)
                texts.getOrNull(i + 1)?.takeIf { it.length in 3..80 && MONEY.find(it) == null }?.let { return it }
            }
        }
        return null
    }

    private fun summarize(c: Context, pkg: String, texts: List<String>, money: String?): String =
        describeOffer(appLabel(c, pkg), texts, money)

    /** "Нове замовлення в Glovo. 120 гривень. 3,2 кілометра. Звідки: ... Куди: ..." (pure: unit-tested). */
    internal fun describeOffer(appName: String, texts: List<String>, money: String? = MONEY.find(texts.joinToString("  "))?.value?.trim()): String {
        val all = texts.joinToString("  ")
        val km = DISTANCE.findAll(all).map { it.value }.distinct().take(2).toList()
        val min = MINUTES.find(all)?.value
        val places = texts.filter { STREET.containsMatchIn(it) && it.length in 6..80 }.distinct()
        val from = afterLabel(texts, FROM_LABELS) ?: places.getOrNull(0)?.takeIf { places.size >= 2 }
        val to = afterLabel(texts, TO_LABELS)?.takeIf { it != from } ?: places.lastOrNull()?.takeIf { it != from }
        val parts = buildList {
            add("Нове замовлення в ${appName.replace(Regex("(?i)\\s*(couriers?|кур'єр\\w*)"), "")}")
            money?.let { add(spokenMoney(it)) }
            if (km.isNotEmpty()) add(km.joinToString(", ") { spokenKm(it) })
            min?.let { add(it.replace("хв", "хвилин").replace("min", "хвилин").replace("мин", "хвилин")) }
            from?.let { add("Звідки: $it") }
            to?.let { add("Куди: $it") }
        }
        return parts.joinToString(". ") + ". Скажи «Соню, бери», щоб прийняти."
    }

    private fun spokenMoney(m: String): String {
        val n = Regex("\\d{1,5}(?:[.,]\\d{1,2})?").find(m)?.value ?: return m
        val cur = m.lowercase()
        val word = when {
            "₴" in cur || "грн" in cur || "uah" in cur -> "гривень"
            "zł" in cur || "pln" in cur -> "злотих"
            "€" in cur || "eur" in cur -> "євро"
            "$" in cur -> "доларів"
            "lei" in cur || "ron" in cur -> "леїв"
            else -> m.replace(n, "").trim()
        }
        return "$n $word"
    }

    private fun spokenKm(d: String) = d.replace(Regex("(?i)км|km"), "кілометра").replace(Regex("(?i)(?<![\\p{L}])(м|m)(?![\\p{L}])"), "метрів")

    // ------------------------------------------------------------------ earnings

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun countAccepted(c: Context, offer: Offer) {
        val p = prefs(c)
        if (p.getString("last_counted", null) == offer.signature) return
        val day = today()
        val count = if (p.getString("day", null) == day) p.getInt("count", 0) else 0
        val sum = if (p.getString("day", null) == day) p.getFloat("sum", 0f) else 0f
        p.edit().putString("day", day).putInt("count", count + 1).putFloat("sum", sum + (offer.amount ?: 0.0).toFloat())
            .putString("last_counted", offer.signature).apply()
    }

    fun earningsToday(c: Context): String {
        val p = prefs(c)
        if (p.getString("day", null) != today()) return "No accepted orders counted today yet."
        val count = p.getInt("count", 0)
        val sum = p.getFloat("sum", 0f)
        return "Today Sofia counted $count accepted orders, about ${"%.0f".format(sum)} (from the amounts shown in the offers). " +
            "Tell the user it's an estimate; the exact earnings are in the courier app."
    }

    // ------------------------------------------------------------------ helpers

    private fun say(c: Context, text: String) {
        // Sleep mode = total silence: no order announcements either (the offer stays on the screen).
        if (com.mia.ai.assistant.WakeWordService.isAsleep(c)) return
        runCatching { (c.applicationContext as com.mia.ai.MiaApp).container.tts.speak(text) }
    }

    private const val NO_SERVICE =
        "Phone control is off, so you can't see or press buttons. Tell the user: Sofia AI settings → Voice → Phone control → Turn on " +
            "(Accessibility), and if it is on, switch it off and on again."
}
