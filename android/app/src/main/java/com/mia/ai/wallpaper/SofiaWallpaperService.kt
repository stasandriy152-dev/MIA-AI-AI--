package com.mia.ai.wallpaper

import android.app.WallpaperManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import com.mia.ai.MainActivity
import com.mia.ai.ai.Mood
import com.mia.ai.ui.avatar.LivePortrait
import com.mia.ai.ui.avatar.PortraitAnimator
import com.mia.ai.ui.avatar.SofiaAvatarSettings
import com.mia.ai.voice.LipFrame
import kotlin.concurrent.thread

/**
 * Live wallpaper: Sofia's live photo (the one chosen in Settings → Appearance) on the home screen.
 * She breathes, tilts her head and blinks; a tap makes her smile, a double tap opens the voice mode, and swiping
 * home screen pages shifts the picture a little. Nothing is drawn while the wallpaper is hidden.
 */
class SofiaWallpaperService : WallpaperService() {

    override fun onCreateEngine(): WallpaperService.Engine = PortraitEngine(SofiaAvatarSettings.mode(this).photo)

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
        private const val DOUBLE_TAP_MS = 400L
    }
}
