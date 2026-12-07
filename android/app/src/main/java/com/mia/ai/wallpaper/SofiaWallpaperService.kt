package com.mia.ai.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import com.mia.ai.CrashLog
import com.mia.ai.MainActivity
import com.mia.ai.MiaApp
import com.mia.ai.ai.Mood
import com.mia.ai.ui.avatar.LivePortrait
import com.mia.ai.ui.avatar.PortraitAnimator
import com.mia.ai.ui.avatar.PortraitFrame
import com.mia.ai.ui.avatar.SofiaAvatarSettings
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.live.LiveStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Live wallpaper: Sofia from her real photos on the home screen ([PoseEngine]). She breathes, sways, blinks, now and
 * then moves a little or changes pose; tap her face and she smiles and winks, tap elsewhere and she changes pose,
 * double tap and she greets you. While you talk to her by voice (the app, the wake word or the assistant button) she
 * listens, thinks and moves her lips with her voice right on the wallpaper, and keeps one pose. Settings: [WallpaperSettingsActivity]. Nothing is drawn while the wallpaper is
 * hidden. Without the pose set in the APK it falls back to the single live photo ([PortraitEngine]).
 */
class SofiaWallpaperService : WallpaperService() {

    override fun onCreateEngine(): WallpaperService.Engine {
        val poses = PoseLibrary.load(this)
        return if (poses.isNotEmpty()) PoseEngine(poses) else PortraitEngine(SofiaAvatarSettings.mode(this).let { if (it.root == "portrait") it.photo else "portrait" })
    }

    /**
     * The wallpaper shares the process with the app, the wake word and the voice call: an error in a wallpaper
     * frame must not take all of that down (and throw the user out of the app). It is logged and the frame skipped.
     */
    private fun guard(where: String, block: () -> Unit) {
        try { block() } catch (e: Exception) {
            Log.e(TAG, "wallpaper error in $where", e)
            CrashLog.caught(this, "wallpaper $where", e)
        }
    }

    private fun openVoiceMode() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_START_LIVE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }.onFailure { Log.w(TAG, "could not open voice mode: ${it.message}") }
    }

    /**
     * The pose wallpaper. One render path on the main thread (Choreographer, at most 30 or 15 frames a second), one
     * small background thread that decodes photos; at most [CACHE] photos in memory. Bitmaps are never recycled by
     * hand (a frame might still draw them: that crashed before), the garbage collector frees evicted ones.
     */
    private inner class PoseEngine(private val poses: List<PoseInfo>) : WallpaperService.Engine(), Choreographer.FrameCallback {
        private val main = Handler(Looper.getMainLooper())
        private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "sofia-wallpaper-poses").apply { isDaemon = true } }
        private val cache = object : LinkedHashMap<String, LivePortrait>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LivePortrait>?) = size > CACHE
        }
        private val loading = HashSet<String>()
        private val director = SofiaPoseDirector(poses, startId = if (poses.any { it.id == "talk_1" }) "talk_1" else "lean_1")
        private val animator = PortraitAnimator()
        private val plain = PortraitFrame()
        private var prefs = SofiaWallpaperSettings.load(this@SofiaWallpaperService)
        private var stopPrefs: (() -> Unit)? = null
        private var visible = false
        private var running = false
        private var destroyed = false
        private var lastFrameNanos = 0L
        private var parallax = 0f
        private var width = 1
        private var height = 1
        private var smileUntil = 0L
        private var pendingTap: Runnable? = null
        private var saver = false
        private var nextPowerCheck = 0L
        private val container = runCatching { (application as MiaApp).container }.getOrNull()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(false) // taps come as COMMAND_TAP from the launcher: real taps only, no swipes
            applyPrefs(prefs)
            stopPrefs = SofiaWallpaperSettings.observe(this@SofiaWallpaperService) { p ->
                main.post { if (!destroyed) { applyPrefs(p); wake() } }
            }
            ensureLoaded(director.view.current)
            // The voice conversation runs in this same process: follow it so she reacts on the wallpaper too.
            container?.let { c ->
                combine(c.live.state, c.live.speaking) { s, sp -> s.status to sp }
                    .distinctUntilChanged()
                    .onEach { if (!destroyed) wake() }
                    .launchIn(scope)
            }
        }

        private fun applyPrefs(p: WallpaperPrefs) {
            prefs = p
            director.autoEnabled = p.autoAnimations
            director.touchEnabled = p.touchReactions
            director.autoIntervalS = p.changeEveryS.toFloat()
            director.setEnabled(if (p.enabledPoses.isEmpty()) poses.map { it.id }.toSet() else p.enabledPoses)
            animator.speed = p.speed
            animator.intensity = if (p.autoAnimations) p.intensity else 0f
        }

        private fun ensureLoaded(id: String) {
            if (destroyed || cache.containsKey(id) || !loading.add(id)) return
            runCatching { loader.execute {
                val portrait = LivePortrait.load(this@SofiaWallpaperService, id, PoseLibrary.ROOT)
                main.post {
                    loading.remove(id)
                    if (destroyed || portrait == null) return@post
                    cache[id] = portrait
                    wake()
                }
            } }.onFailure { loading.remove(id) }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
            drawFrame()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            super.onVisibilityChanged(isVisible)
            if (isVisible == visible) return
            visible = isVisible
            if (isVisible) wake() else stop()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            stop()
            super.onSurfaceDestroyed(holder)
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            parallax = (xOffset - 0.5f) * 2f
            wake()
        }

        /** (Re)starts the frame loop if the wallpaper is visible. */
        private fun wake() {
            if (!visible || destroyed || running) return
            running = true; lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }

        private fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(this)
        }

        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP && !inSystemGestureZone(x, y)) guard("tap") {
                val second = pendingTap
                if (second != null) {
                    // Double tap.
                    main.removeCallbacks(second); pendingTap = null
                    if (prefs.doubleTapGreets) { if (director.onDoubleTap()) react() } else openVoiceMode()
                } else {
                    val r = Runnable { pendingTap = null; guard("tap") { singleTap(x.toFloat(), y.toFloat()) } }
                    pendingTap = r
                    main.postDelayed(r, DOUBLE_TAP_MS)
                }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        /** Edges where Android's own gestures start (back, home, notifications): taps there are not for Sofia. */
        private fun inSystemGestureZone(x: Int, y: Int): Boolean {
            val dp = resources.displayMetrics.density
            return x < 24 * dp || x > width - 24 * dp || y < 32 * dp || y > height - 56 * dp
        }

        private fun singleTap(x: Float, y: Float) {
            val p = cache[director.view.current]
            val onFace = p?.face?.let { f ->
                val (px, py) = p.toPhoto(x, y, width, height, animator.frame, prefs.zoom, prefs.shiftY)
                px in f[0]..f[2] && py in f[1]..f[3]
            } ?: false
            if (onFace) {
                if (director.onTapFace()) { smileUntil = SystemClock.elapsedRealtime() + 3500L; animator.wink(); react() }
            } else if (director.onTapElsewhere()) {
                // In a conversation she doesn't change pose: she just smiles at you.
                if (director.inConversation) smileUntil = SystemClock.elapsedRealtime() + 2500L
                react()
            }
        }

        private fun react() {
            director.view.next?.let { ensureLoaded(it) }
            wake()
        }

        private fun checkPower(now: Long) {
            if (now < nextPowerCheck) return
            nextPowerCheck = now + 5000L
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            // Battery saver: chosen in settings, Android's power saving mode, or a phone getting warm.
            saver = prefs.batterySaver || pm.isPowerSaveMode || pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        }

        override fun doFrame(frameTimeNanos: Long) {
            var ok = false
            guard("frame") { frame(frameTimeNanos); ok = true }
            // After an error: try again on the next frame (an error every frame would just keep being logged once a
            // second at most, the wallpaper still shows the last picture).
            if (!ok && visible && !destroyed && running) main.postDelayed({ if (running) Choreographer.getInstance().postFrameCallback(this) }, 1000L)
        }

        private fun frame(frameTimeNanos: Long) {
            if (!visible || destroyed || !running) { running = false; return }
            val now = SystemClock.elapsedRealtime()
            checkPower(now)
            val frameNanos = if (saver) 1_000_000_000L / 15 else 1_000_000_000L / 30
            if (lastFrameNanos != 0L && frameTimeNanos - lastFrameNanos < frameNanos - 2_000_000L) {
                Choreographer.getInstance().postFrameCallback(this); return
            }
            val dt = if (lastFrameNanos == 0L) frameNanos / 1e9f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
            lastFrameNanos = frameTimeNanos

            val v = director.view
            ensureLoaded(v.current)
            // Don't start a cross-fade before the next photo is decoded.
            val nextReady = v.next == null || cache.containsKey(v.next)
            if (v.next != null) ensureLoaded(v.next)
            // Voice conversation: she keeps a pose that can talk, listens, thinks and moves her lips with her voice.
            val live = container?.live
            val status = live?.state?.value?.status ?: LiveStatus.IDLE
            val inCall = live?.state?.value?.inCall == true
            director.setConversation(inCall)
            director.view.next?.let { ensureLoaded(it) }
            if (nextReady) director.update(dt)
            val pose = poses.firstOrNull { it.id == director.view.current }
            pose?.let { animator.canBlink = it.canBlink; animator.canSmile = it.canSmile }
            // Lips only on the photo that has mouth patches and only once the cross-fade to it is over.
            val speaking = inCall && live?.speaking?.value == true && pose?.canTalk == true && director.view.next == null
            val lip = if (speaking) live!!.lipFrame() else LipFrame.SILENT
            val mood = when {
                now < smileUntil -> Mood.HAPPY
                inCall -> container?.brain?.mood?.value ?: Mood.NEUTRAL
                else -> Mood.NEUTRAL
            }
            val listening = inCall && (status == LiveStatus.LISTENING || status == LiveStatus.USER_SPEAKING)
            val thinking = inCall && (status == LiveStatus.THINKING || status == LiveStatus.CONNECTING || status == LiveStatus.RECONNECTING)
            animator.intensity = when { prefs.autoAnimations -> prefs.intensity; inCall -> 0.6f; else -> 0f }
            animator.update(dt, lip, speaking = speaking, parallax = parallax, mood = mood, listening = listening, thinking = thinking)
            drawFrame()

            // Everything still (animations off, no call, no fade, no reaction): stop drawing until something happens.
            val still = !prefs.autoAnimations && !inCall && !director.isFading && now >= smileUntil && director.view.next == null
            if (still) running = false else Choreographer.getInstance().postFrameCallback(this)
        }

        private fun drawFrame() {
            val v = director.view
            val cur = cache[v.current] ?: return
            val holder = surfaceHolder
            val c = runCatching { holder.lockHardwareCanvas() }.getOrNull() ?: return
            try {
                c.drawColor(android.graphics.Color.BLACK)
                cur.draw(c, width, height, animator.frame, 255, prefs.zoom, prefs.shiftY)
                val nxt = v.next?.let { cache[it] }
                if (nxt != null && v.fade > 0f) {
                    // The incoming photo: same sway and breathing, no blink/smile patches (they belong to the other photo).
                    plain.swayDeg = animator.frame.swayDeg; plain.breath = animator.frame.breath; plain.parallax = animator.frame.parallax
                    val a = v.fade * v.fade * (3f - 2f * v.fade) // smoothstep
                    nxt.draw(c, width, height, plain, (a * 255f).toInt(), prefs.zoom, prefs.shiftY)
                }
            } catch (e: Exception) {
                Log.e(TAG, "wallpaper draw failed", e)
                CrashLog.caught(this@SofiaWallpaperService, "wallpaper draw", e)
            } finally {
                runCatching { holder.unlockCanvasAndPost(c) }
            }
        }

        override fun onDestroy() {
            destroyed = true
            stop()
            pendingTap?.let { main.removeCallbacks(it) }; pendingTap = null
            stopPrefs?.invoke(); stopPrefs = null
            scope.cancel()
            loader.shutdownNow()
            cache.clear()
            super.onDestroy()
        }
    }

    /**
     * Live-photo wallpaper: Sofia's photo breathes, tilts her head and blinks; swiping home screen pages shifts it
     * slightly. Tap: she smiles. Double tap opens the voice mode. Drawn with a hardware canvas at most 30 times a second, and
     * not at all while hidden.
     */
    private inner class PortraitEngine(private var photo: String) : WallpaperService.Engine(), Choreographer.FrameCallback {
        private val main = Handler(Looper.getMainLooper())
        private val animator = PortraitAnimator()
        private var portrait: LivePortrait? = null
        private var visible = false
        private var destroyed = false
        private var lastFrameNanos = 0L
        private var lastTapAt = 0L
        private var smileUntil = 0L
        private var parallax = 0f
        private var width = 1
        private var height = 1
        private var stopMode: (() -> Unit)? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            load()
            // Another photo picked in Settings: switch to it.
            stopMode = SofiaAvatarSettings.observe(this@SofiaWallpaperService) { m ->
                val next = m.photo
                if (next != photo && LivePortrait.isBundled(this@SofiaWallpaperService, next)) { photo = next; load() }
            }
        }

        private fun load() {
            val which = photo
            thread(name = "sofia-wallpaper-photo") {
                val p = LivePortrait.load(this@SofiaWallpaperService, which)
                main.post {
                    if (destroyed || which != photo) { p?.release(); return@post }
                    portrait?.release()
                    portrait = p
                    drawFrame()
                }
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
            drawFrame()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            super.onVisibilityChanged(isVisible)
            if (isVisible == visible) return
            visible = isVisible
            val choreographer = Choreographer.getInstance()
            if (isVisible) { lastFrameNanos = 0L; choreographer.postFrameCallback(this) } else choreographer.removeFrameCallback(this)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            Choreographer.getInstance().removeFrameCallback(this)
            super.onSurfaceDestroyed(holder)
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            parallax = (xOffset - 0.5f) * 2f
        }

        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP) {
                val now = SystemClock.elapsedRealtime()
                // Tap: she smiles for a few seconds. Double tap: voice mode.
                if (now - lastTapAt < DOUBLE_TAP_MS) { lastTapAt = 0L; openVoiceMode() } else { lastTapAt = now; smileUntil = now + 3500L }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!visible || destroyed) return
            Choreographer.getInstance().postFrameCallback(this)
            guard("frame") { frame(frameTimeNanos) }
        }

        private fun frame(frameTimeNanos: Long) {
            if (lastFrameNanos != 0L && frameTimeNanos - lastFrameNanos < FRAME_NANOS - 2_000_000L) return
            val dt = if (lastFrameNanos == 0L) 1f / 30f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
            lastFrameNanos = frameTimeNanos
            val mood = if (SystemClock.elapsedRealtime() < smileUntil) Mood.HAPPY else Mood.NEUTRAL
            animator.update(dt, LipFrame.SILENT, speaking = false, parallax = parallax, mood = mood)
            drawFrame()
        }

        private fun drawFrame() {
            val p = portrait ?: return
            val holder = surfaceHolder
            val c = runCatching { holder.lockHardwareCanvas() }.getOrNull() ?: return
            try {
                c.drawColor(android.graphics.Color.BLACK)
                p.draw(c, width, height, animator.frame)
            } catch (e: Exception) {
                Log.e(TAG, "wallpaper draw failed", e)
                CrashLog.caught(this@SofiaWallpaperService, "wallpaper draw", e)
            } finally {
                runCatching { holder.unlockCanvasAndPost(c) }
            }
        }

        override fun onDestroy() {
            destroyed = true
            Choreographer.getInstance().removeFrameCallback(this)
            stopMode?.invoke(); stopMode = null
            portrait?.release(); portrait = null
            super.onDestroy()
        }
    }

    companion object {
        private const val TAG = "SofiaWallpaper"
        private const val FRAME_NANOS = 1_000_000_000L / 30
        private const val DOUBLE_TAP_MS = 350L
        private const val CACHE = 3
    }
}
