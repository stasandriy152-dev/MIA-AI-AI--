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
import android.view.Surface
import android.view.SurfaceHolder
import com.google.android.filament.Camera
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.KTX1Loader
import com.google.android.filament.utils.Utils
import com.mia.ai.MainActivity
import com.mia.ai.ai.Mood
import com.mia.ai.ui.avatar.AvatarRig
import com.mia.ai.ui.avatar.Framing
import com.mia.ai.ui.avatar.GesturePriority
import com.mia.ai.ui.avatar.GestureRequest
import com.mia.ai.ui.avatar.Mat4
import com.mia.ai.ui.avatar.SOFIA_MODEL_ASSET
import com.mia.ai.ui.avatar.SOFIA_ROOM_ASSET
import com.mia.ai.ui.avatar.SofiaLook
import com.mia.ai.ui.avatar.LivePortrait
import com.mia.ai.ui.avatar.PortraitAnimator
import com.mia.ai.ui.avatar.SofiaAvatarSettings
import com.mia.ai.ui.avatar.OutfitApplier
import com.mia.ai.ui.avatar.SofiaClip
import com.mia.ai.ui.avatar.SofiaOutfit
import com.mia.ai.ui.avatar.SofiaWardrobe
import com.mia.ai.voice.LipFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Live wallpaper: Sofia stands on the home screen, breathes, shifts her weight, looks around, and waves
 * hello when you come back to the phone.
 *
 * - Tap on an empty spot of the home screen: she waves (or nods). Double tap: opens the voice mode.
 * - Swiping between home screen pages turns her slightly (parallax).
 * - Battery: rendering stops completely while the wallpaper is hidden (an app on top, screen off),
 *   runs at most 30 frames per second, with dynamic resolution and no shadows.
 *
 * Plain Filament (no SceneView): a wallpaper has a SurfaceHolder, not a View. All Filament calls run on the
 * main thread; only reading the GLB file happens in the background.
 */
class SofiaWallpaperService : WallpaperService() {

    /** The live photo when it is chosen in Settings (and bundled), otherwise the 3D scene. */
    override fun onCreateEngine(): WallpaperService.Engine {
        val photo = SofiaAvatarSettings.mode(this).photo?.takeIf { LivePortrait.isBundled(this, it) }
        return if (photo != null) PortraitEngine(photo) else SofiaEngine()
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
            // Another photo picked in Settings: switch to it (switching to 3D needs the wallpaper set again).
            stopMode = SofiaAvatarSettings.observe(this@SofiaWallpaperService) { m ->
                val next = m.photo ?: return@observe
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

    private inner class SofiaEngine : WallpaperService.Engine(), Choreographer.FrameCallback {
        private val main = Handler(Looper.getMainLooper())
        private lateinit var engine: com.google.android.filament.Engine
        private lateinit var renderer: Renderer
        private lateinit var scene: Scene
        private lateinit var view: View
        private lateinit var camera: Camera
        private var cameraEntity = 0
        private var sunEntity = 0
        private var rimLights = IntArray(0)
        private var indirectLight: IndirectLight? = null
        private var skybox: Skybox? = null
        private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
        private var swapChain: SwapChain? = null

        private var materialProvider: UbershaderProvider? = null
        private var assetLoader: AssetLoader? = null
        private var resourceLoader: ResourceLoader? = null
        private var asset: FilamentAsset? = null
        private var stage: FilamentAsset? = null
        private var stageLoader: ResourceLoader? = null
        private var loading = false
        private var rig: AvatarRig? = null
        private var outfitApplier: OutfitApplier? = null
        private var outfitSwapped = false
        private var stopOutfit: (() -> Unit)? = null

        private var width = 1
        private var height = 1
        private var visible = false
        private var destroyed = false
        private var lastFrameNanos = 0L
        private var lastRenderNanos = 0L
        private var hiddenSince = SystemClock.elapsedRealtime()
        private var lastTapAt = 0L
        private var yawTarget = 0f
        private var yaw = 0f

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            Gltfio.init(); Filament.init(); Utils.init()
            engine = com.google.android.filament.Engine.create()
            renderer = engine.createRenderer()
            scene = engine.createScene()
            view = engine.createView().apply {
                this.scene = this@SofiaEngine.scene
                renderQuality = renderQuality.apply { hdrColorBuffer = View.QualityLevel.MEDIUM }
                dynamicResolutionOptions = dynamicResolutionOptions.apply {
                    enabled = true; homogeneousScaling = true; minScale = 0.6f; quality = View.QualityLevel.MEDIUM
                }
            }
            SofiaLook.configureView(engine, view)
            cameraEntity = EntityManager.get().create()
            camera = engine.createCamera(cameraEntity).apply { setExposure(16f, 1f / 125f, 100f) }
            view.camera = camera

            // Same "cosy room" lighting as in the app (SofiaLook): dim image-based fill, warm key light with
            // soft shadows, two rim lights from behind.
            runCatching {
                val ibl = readAsset("environments/neutral/neutral_ibl.ktx")
                indirectLight = KTX1Loader.createIndirectLight(engine, ibl).also {
                    it.intensity = SofiaLook.IBL_INTENSITY
                    scene.indirectLight = it
                }
            }.onFailure { Log.w(TAG, "IBL missing: ${it.message}") }
            sunEntity = EntityManager.get().create()
            SofiaLook.keyLight().build(engine, sunEntity)
            scene.addEntity(sunEntity)
            rimLights = SofiaLook.createRimLights(engine).also { scene.addEntities(it) }
            val sky = SofiaLook.SKY
            skybox = Skybox.Builder().color(sky[0], sky[1], sky[2], 1f).build(engine).also { scene.skybox = it }

            uiHelper.renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    swapChain?.let { engine.destroySwapChain(it) }
                    swapChain = engine.createSwapChain(surface)
                }
                override fun onDetachedFromSurface() {
                    swapChain?.let { engine.destroySwapChain(it); engine.flushAndWait() }
                    swapChain = null
                }
                override fun onResized(w: Int, h: Int) {
                    width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
                    view.viewport = Viewport(0, 0, width, height)
                    placeCamera()
                }
            }
            uiHelper.attachTo(surfaceHolder)
            loadModel()
        }

        private fun readAsset(path: String): ByteBuffer {
            val bytes = assets.open(path).use { it.readBytes() }
            return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.flip() }
        }

        private fun loadModel() {
            if (loading) return
            loading = true
            thread(name = "sofia-wallpaper-load") {
                val buffer = runCatching { readAsset(SOFIA_MODEL_ASSET) }.getOrElse {
                    Log.e(TAG, "sofia.glb missing", it); null
                }
                val stageBuffer = runCatching { readAsset(SOFIA_ROOM_ASSET) }.getOrNull()
                main.post {
                    if (destroyed || buffer == null) return@post
                    try {
                        val mp = UbershaderProvider(engine).also { materialProvider = it }
                        val loader = AssetLoader(engine, mp, EntityManager.get()).also { assetLoader = it }
                        val a = loader.createAsset(buffer) ?: throw IllegalStateException("GLB could not be parsed")
                        asset = a
                        val rl = ResourceLoader(engine, true).also { resourceLoader = it }
                        rl.asyncBeginLoad(a) // textures decode in the background; finished in doFrame
                        SofiaLook.setShadows(engine, a.entities, cast = true, receive = true)
                        scene.addEntities(a.entities)
                    } catch (e: Throwable) {
                        Log.e(TAG, "wallpaper model load failed", e)
                    }
                    // The room (floor + blurred wall); tiny, loaded synchronously, never rotated.
                    runCatching {
                        val loader = assetLoader ?: return@runCatching
                        val st = stageBuffer?.let { loader.createAsset(it) } ?: return@runCatching
                        ResourceLoader(engine, true).also { stageLoader = it }.loadResources(st)
                        st.releaseSourceData()
                        SofiaLook.setShadows(engine, st.entities, cast = false, receive = true)
                        scene.addEntities(st.entities)
                        stage = st
                    }.onFailure { Log.w(TAG, "room not loaded: ${it.message}") }
                }
            }
        }

        private fun finishLoadIfReady() {
            val a = asset ?: return
            val rl = resourceLoader ?: return
            if (rig != null) return
            rl.asyncUpdateLoad()
            if (rl.asyncGetLoadProgress() < 1f) return
            a.releaseSourceData()
            try {
                rig = AvatarRig(engine, a.instance, greetOnStart = true)
                applyOutfit(SofiaWardrobe.current(this@SofiaWallpaperService))
                if (stopOutfit == null) stopOutfit = SofiaWardrobe.observe(this@SofiaWallpaperService) { applyOutfit(it) }
                placeCamera()
            } catch (e: Throwable) {
                Log.e(TAG, "wallpaper rig init failed", e)
            }
        }

        private fun placeCamera() {
            val r = rig ?: return
            // Full body, a bit lower in the frame so the clock and widgets at the top stay free.
            val portrait = height >= width
            val pose = r.cameraPose(if (portrait) Framing.FULL else Framing.HALF, zoom = if (portrait) 1.05f else 1f, lift = if (portrait) 0.1f else 0f)
            camera.setLensProjection(pose.focal, width.toDouble() / height, pose.near.toDouble(), pose.far.toDouble())
            camera.lookAt(
                pose.eye[0].toDouble(), pose.eye[1].toDouble(), pose.eye[2].toDouble(),
                pose.target[0].toDouble(), pose.target[1].toDouble(), pose.target[2].toDouble(),
                0.0, 1.0, 0.0,
            )
            r.setCameraEye(pose.eye)
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            super.onVisibilityChanged(isVisible)
            if (isVisible == visible) return
            visible = isVisible
            val choreographer = Choreographer.getInstance()
            if (isVisible) {
                // Back after a while (unlocked the phone, closed an app): say hello.
                if (SystemClock.elapsedRealtime() - hiddenSince > GREET_AFTER_MS) {
                    rig?.playGesture(GestureRequest(SofiaClip.WAVE, GesturePriority.GREETING, repeats = 4))
                }
                lastFrameNanos = 0L
                choreographer.postFrameCallback(this)
            } else {
                hiddenSince = SystemClock.elapsedRealtime()
                choreographer.removeFrameCallback(this)
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            // Home screen pages: turn up to ±12° for a little depth.
            yawTarget = (xOffset - 0.5f) * -24f
        }

        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastTapAt < DOUBLE_TAP_MS) {
                    lastTapAt = 0L
                    openVoice()
                } else {
                    lastTapAt = now
                    val clip = if (now % 3L == 0L) SofiaClip.NOD else SofiaClip.WAVE
                    rig?.playGesture(GestureRequest(clip, GesturePriority.REACTION, repeats = if (clip == SofiaClip.WAVE) 3 else 1))
                }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        private fun openVoice() {
            runCatching {
                startActivity(
                    Intent(this@SofiaWallpaperService, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_START_LIVE, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }.onFailure { Log.w(TAG, "could not open voice mode: ${it.message}") }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!visible || destroyed) return
            Choreographer.getInstance().postFrameCallback(this)
            // At most 30 fps: a wallpaper doesn't need more, and it saves battery.
            if (lastRenderNanos != 0L && frameTimeNanos - lastRenderNanos < FRAME_NANOS - 2_000_000L) return
            val dt = if (lastFrameNanos == 0L) 1f / 30f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
            lastFrameNanos = frameTimeNanos
            lastRenderNanos = frameTimeNanos

            finishLoadIfReady()
            val r = rig
            val a = asset
            if (r != null && a != null) {
                yaw += (yawTarget - yaw) * (1f - kotlin.math.exp(-dt * 6f))
                val tm = engine.transformManager
                tm.setTransform(tm.getInstance(a.root), Mat4.rotation(0f, 1f, 0f, Math.toRadians(yaw.toDouble()).toFloat()))
                try {
                    r.update(dt, Mood.NEUTRAL, LipFrame.SILENT, speaking = false, listening = false, thinking = false)
                } catch (e: Exception) {
                    Log.w(TAG, "rig update failed: ${e.message}")
                }
            }
            val sc = swapChain ?: return
            if (uiHelper.isReadyToRender && renderer.beginFrame(sc, frameTimeNanos)) {
                renderer.render(view)
                renderer.endFrame()
            }
        }

        /** Same wardrobe as in the app: decode off the main thread, swap the texture on it. */
        private fun applyOutfit(outfit: SofiaOutfit) {
            if (outfit == SofiaOutfit.WINE && !outfitSwapped) return
            thread(name = "sofia-wallpaper-outfit") {
                val bmp = SofiaWardrobe.decode(this@SofiaWallpaperService, outfit) ?: return@thread
                main.post {
                    val a = asset
                    if (!destroyed && a != null) {
                        runCatching {
                            (outfitApplier ?: OutfitApplier(engine).also { outfitApplier = it }).apply(a.instance, bmp)
                            outfitSwapped = true
                        }.onFailure { Log.w(TAG, "outfit not applied: ${it.message}") }
                    }
                    bmp.recycle()
                }
            }
        }

        override fun onDestroy() {
            destroyed = true
            stopOutfit?.invoke(); stopOutfit = null
            Choreographer.getInstance().removeFrameCallback(this)
            rig = null
            runCatching {
                asset?.let { a ->
                    scene.removeEntities(a.entities)
                    assetLoader?.destroyAsset(a)
                }
                stage?.let { st ->
                    scene.removeEntities(st.entities)
                    assetLoader?.destroyAsset(st)
                }
                stageLoader?.destroy()
                outfitApplier?.release()
                resourceLoader?.apply { asyncCancelLoad(); destroy() }
                assetLoader?.destroy()
                materialProvider?.apply { destroyMaterials(); destroy() }
                uiHelper.detach()
                swapChain?.let { engine.destroySwapChain(it) }
                indirectLight?.let { engine.destroyIndirectLight(it) }
                skybox?.let { engine.destroySkybox(it) }
                SofiaLook.destroyLights(engine, rimLights)
                engine.destroyEntity(sunEntity)
                engine.destroyCameraComponent(cameraEntity)
                EntityManager.get().destroy(sunEntity)
                EntityManager.get().destroy(cameraEntity)
                engine.destroyRenderer(renderer)
                engine.destroyView(view)
                engine.destroyScene(scene)
                engine.destroy()
            }.onFailure { Log.w(TAG, "wallpaper cleanup: ${it.message}") }
            super.onDestroy()
        }
    }

    companion object {
        private const val TAG = "SofiaWallpaper"
        private const val FRAME_NANOS = 1_000_000_000L / 30
        private const val DOUBLE_TAP_MS = 400L
        private const val GREET_AFTER_MS = 5 * 60 * 1000L
    }
}
