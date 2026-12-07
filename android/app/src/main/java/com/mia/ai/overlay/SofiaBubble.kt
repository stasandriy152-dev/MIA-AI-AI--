package com.mia.ai.overlay

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.mia.ai.CrashLog
import com.mia.ai.MainActivity
import com.mia.ai.MiaApp
import com.mia.ai.R
import com.mia.ai.ai.Mood
import com.mia.ai.assistant.WakeWordService
import com.mia.ai.ui.avatar.LivePortrait
import com.mia.ai.ui.avatar.PortraitAnimator
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.live.LiveStatus
import com.mia.ai.wallpaper.PoseLibrary
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.min

/** Settings of the floating Sofia: on/off and where she sits. */
object BubblePrefs {
    private const val PREFS = "sofia_bubble"
    private fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = prefs(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()
    fun position(c: Context): Pair<Int, Int>? = prefs(c).let { p -> if (p.contains("x")) p.getInt("x", 0) to p.getInt("y", 0) else null }
    fun setPosition(c: Context, x: Int, y: Int) = prefs(c).edit().putInt("x", x).putInt("y", y).apply()

    /** Calls [onChange] (on the main thread) when the setting is switched; returns the function that stops it. */
    fun observe(c: Context, onChange: (Boolean) -> Unit): () -> Unit {
        val p = prefs(c)
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "enabled") onChange(enabled(c)) }
        p.registerOnSharedPreferenceChangeListener(l)
        return { p.unregisterOnSharedPreferenceChangeListener(l) }
    }
}

/**
 * Sofia "always on": her live face in a small round bubble over every app, shown by the phone-control
 * (accessibility) service, so Android keeps it on after restarts and it needs no extra permission
 * (TYPE_ACCESSIBILITY_OVERLAY). She listens, thinks, moves her lips and smiles with the voice call, like on the
 * wallpaper. Tap: talk / stop talking. Double tap: open the app. Hold: hide (Settings bring her back). Drag: move.
 * Hidden while Sofia's own app is open (she is on the screen there anyway).
 */
class SofiaBubble(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null
    private var stopPrefs: (() -> Unit)? = null
    private var appOpen = false
    private val lifecycleObserver = LifecycleEventObserver { _, e ->
        when (e) {
            Lifecycle.Event.ON_START -> { appOpen = true; refresh() }
            Lifecycle.Event.ON_STOP -> { appOpen = false; refresh() }
            else -> {}
        }
    }

    fun start() {
        stopPrefs = BubblePrefs.observe(service) { main.post { refresh() } }
        appOpen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
        refresh()
    }

    fun stop() {
        stopPrefs?.invoke(); stopPrefs = null
        runCatching { ProcessLifecycleOwner.get().lifecycle.removeObserver(lifecycleObserver) }
        remove()
    }

    private fun refresh() {
        val want = BubblePrefs.enabled(service)
        if (!want) { remove(); return }
        if (view == null) add()
        view?.visibility = if (appOpen) View.GONE else View.VISIBLE
        view?.wake()
    }

    private fun add() = runCatching {
        val d = service.resources.displayMetrics
        val size = (IDLE_DP * d.density).toInt()
        val (x, y) = BubblePrefs.position(service) ?: ((d.widthPixels - size - 8 * d.density).toInt() to (d.heightPixels * 0.55f).toInt())
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y }
        val v = BubbleView(service, this)
        wm.addView(v, lp)
        view = v; params = lp
        Log.i(TAG, "bubble shown at ${lp.x},${lp.y} size $size")
    }.onFailure { Log.w(TAG, "bubble not shown: ${it.message}"); CrashLog.caught(service, "bubble add", it) }

    private fun remove() {
        val v = view ?: return
        view = null; params = null
        v.stopLoop()
        runCatching { wm.removeView(v) }
    }

    /** Grows the bubble while a call is on, shrinks it back after. */
    fun resize(dp: Float) {
        val v = view ?: return; val lp = params ?: return
        val px = (dp * service.resources.displayMetrics.density).toInt()
        if (lp.width == px) return
        // keep the centre where it was
        lp.x += (lp.width - px) / 2; lp.y += (lp.height - px) / 2
        lp.width = px; lp.height = px
        clamp(lp)
        runCatching { wm.updateViewLayout(v, lp) }
    }

    fun moveBy(dx: Int, dy: Int) {
        val v = view ?: return; val lp = params ?: return
        lp.x += dx; lp.y += dy
        clamp(lp)
        runCatching { wm.updateViewLayout(v, lp) }
    }

    /** After a drag: to the nearest side, and remember the place. */
    fun settle() {
        val v = view ?: return; val lp = params ?: return
        val w = service.resources.displayMetrics.widthPixels
        val margin = (6 * service.resources.displayMetrics.density).toInt()
        lp.x = if (lp.x + lp.width / 2 < w / 2) margin else w - lp.width - margin
        clamp(lp)
        runCatching { wm.updateViewLayout(v, lp) }
        BubblePrefs.setPosition(service, lp.x, lp.y)
        Log.i(TAG, "moved to ${lp.x},${lp.y}")
    }

    private fun clamp(lp: WindowManager.LayoutParams) {
        val d = service.resources.displayMetrics
        lp.x = lp.x.coerceIn(0, (d.widthPixels - lp.width).coerceAtLeast(0))
        lp.y = lp.y.coerceIn((24 * d.density).toInt(), (d.heightPixels - lp.height - 48 * d.density).toInt().coerceAtLeast(0))
    }

    /** Tap: talk, or stop talking. */
    fun toggleCall() {
        val c = (service.application as MiaApp).container
        val live = c.live
        if (live.state.value.inCall) { Log.i(TAG, "tap: end call"); live.stop(); return }
        val mic = ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (mic && WakeWordService.running) {
            // The listening service holds the microphone in the background: the call takes it over from there,
            // exactly like after "Соню".
            Log.i(TAG, "tap: call in the background")
            live.start(autoEnd = true)
        } else {
            Log.i(TAG, "tap: call from the app (mic=$mic, listening=${WakeWordService.running})")
            // No background microphone (listening off or no permission yet): the call runs from the app.
            openApp(startLive = true)
        }
    }

    fun openApp(startLive: Boolean = false) {
        runCatching {
            service.startActivity(
                Intent(service, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_START_LIVE, startLive)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    fun hideByUser() {
        BubblePrefs.setEnabled(service, false)
        Log.i(TAG, "hidden by the user")
        Toast.makeText(service, R.string.bubble_hidden, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG = "SofiaBubble"
        const val IDLE_DP = 72f
        const val CALL_DP = 104f
    }
}

/** The round live face. Draws at most 30 frames a second in a call, 12 otherwise, nothing while hidden. */
@SuppressLint("ViewConstructor")
private class BubbleView(context: Context, private val owner: SofiaBubble) : View(context), Choreographer.FrameCallback {
    private val container = (context.applicationContext as MiaApp).container
    private val animator = PortraitAnimator()
    private var portrait: LivePortrait? = null
    private var running = false
    private var lastFrame = 0L
    private val clip = Path()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private var ringColor = IDLE_RING
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var smileUntil = 0L

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            smileUntil = SystemClock.elapsedRealtime() + 1500L
            guard { owner.toggleCall() }; wake(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { guard { owner.openApp() }; return true }
        override fun onLongPress(e: MotionEvent) { if (!dragging) guard { owner.hideByUser() } }
    })

    init {
        thread(name = "sofia-bubble-photo") {
            // 1) the full living face (real frames of every expression), 2) the talking close-up (one eye already
            // narrowed: no blinking there), 3) the live photo chosen in Settings.
            val full = LivePortrait.load(context, "talk_1", PoseLibrary.ROOT)
            val talk = if (full == null) LivePortrait.load(context, "reach_talk", PoseLibrary.ROOT) else null
            val p = full ?: talk ?: com.mia.ai.ui.avatar.SofiaAvatarSettings.mode(context).let { LivePortrait.load(context, it.photo, it.root) }
            post { portrait = p; animator.canBlink = talk == null; invalidate() }
        }
    }

    private fun guard(block: () -> Unit) {
        try { block() } catch (e: Exception) { Log.w("SofiaBubble", "action failed", e); CrashLog.caught(context, "bubble", e) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) dragging = true
                if (dragging) { owner.moveBy((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt()); lastX = e.rawX; lastY = e.rawY }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) { owner.settle(); dragging = false }
        }
        return true
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); wake() }
    override fun onDetachedFromWindow() { stopLoop(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) wake() else stopLoop()
    }

    fun wake() {
        if (running || !isAttachedToWindow || visibility != VISIBLE) return
        running = true; lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stopLoop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        try { frame(frameTimeNanos) } catch (e: Exception) {
            Log.w("SofiaBubble", "frame failed", e); CrashLog.caught(context, "bubble frame", e); stopLoop()
        }
    }

    private fun frame(frameTimeNanos: Long) {
        val live = container.live
        val st = live.state.value
        val inCall = st.inCall
        val fps = if (inCall) 30 else 12
        val step = 1_000_000_000L / fps
        if (lastFrame != 0L && frameTimeNanos - lastFrame < step - 2_000_000L) return
        val dt = if (lastFrame == 0L) 1f / fps else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
        lastFrame = frameTimeNanos

        owner.resize(if (inCall) SofiaBubble.CALL_DP else SofiaBubble.IDLE_DP)
        val status = st.status
        val speaking = inCall && live.speaking.value
        val lip = if (speaking) live.lipFrame() else LipFrame.SILENT
        val now = SystemClock.elapsedRealtime()
        val mood = when {
            now < smileUntil -> Mood.HAPPY
            inCall -> container.brain.mood.value
            else -> Mood.NEUTRAL
        }
        val listening = inCall && (status == LiveStatus.LISTENING || status == LiveStatus.USER_SPEAKING)
        val thinking = inCall && (status == LiveStatus.THINKING || status == LiveStatus.CONNECTING || status == LiveStatus.RECONNECTING)
        animator.intensity = 0.8f
        animator.update(dt, lip, speaking = speaking, mood = mood, listening = listening, thinking = thinking)
        ringColor = when {
            WakeWordService.asleep && !inCall -> SLEEP_RING
            status == LiveStatus.FAILED -> FAILED_RING
            speaking || status == LiveStatus.SPEAKING -> SPEAK_RING
            listening -> LISTEN_RING
            thinking -> THINK_RING
            else -> IDLE_RING
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height)
        if (size <= 0) return
        val d = resources.displayMetrics.density
        val stroke = 3f * d
        val r = size / 2f
        canvas.drawCircle(r, r + d, r - stroke / 2, shadow)
        clip.reset(); clip.addCircle(r, r, r - stroke, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(0xFF1A1026.toInt())
        portrait?.drawFace(canvas, size, animator.frame, fill = 1.0f)
        canvas.restore()
        ring.strokeWidth = stroke; ring.color = ringColor
        canvas.drawCircle(r, r, r - stroke / 2, ring)
    }

    private companion object {
        val IDLE_RING = 0xFFB04CFF.toInt()
        val LISTEN_RING = 0xFF4CD97B.toInt()
        val THINK_RING = 0xFFFFC14D.toInt()
        val SPEAK_RING = 0xFFFF4FA3.toInt()
        val FAILED_RING = 0xFFFF5A5A.toInt()
        val SLEEP_RING = Color.GRAY
    }
}
