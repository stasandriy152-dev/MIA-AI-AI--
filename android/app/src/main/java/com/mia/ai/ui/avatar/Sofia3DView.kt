package com.mia.ai.ui.avatar

import android.content.Context
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.android.filament.Engine
import com.google.android.filament.Skybox
import com.google.android.filament.View
import com.mia.ai.R
import com.mia.ai.ai.Mood
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.LipFrame
import io.github.sceneview.Scene
import io.github.sceneview.SceneView
import io.github.sceneview.math.Rotation
import io.github.sceneview.environment.Environment
import io.github.sceneview.gesture.CameraGestureDetector
import io.github.sceneview.node.LightNode
import io.github.sceneview.node.ModelNode
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberEnvironment
import io.github.sceneview.rememberEnvironmentLoader
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberNode
import io.github.sceneview.rememberNodes
import io.github.sceneview.rememberView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Asset path of Sofia's 3D model (app/src/main/assets/models/sofia.glb). */
const val SOFIA_MODEL_ASSET = "models/sofia.glb"

/**
 * Key light for Sofia (see [SofiaLook]): warm, from the front-left above, casting soft shadows on the floor.
 * Filament allows one directional light; two rim spot lights and the image based light do the rest.
 */
fun sofiaKeyLight(engine: Engine): LightNode = LightNode(engine, builder = SofiaLook.keyLight())

fun sofiaModelBundled(context: Context): Boolean =
    runCatching { context.assets.list("models")?.contains("sofia.glb") == true }.getOrDefault(false)

private sealed interface LoadState {
    data object Loading : LoadState
    data object Ready : LoadState
    data class Failed(val reason: String) : LoadState
}

/**
 * Sofia3DView: Sofia's realistic 3D character (SceneView / Filament) driven by [AvatarRig].
 * If the GLB is not bundled, shows an honest "model not added" panel with a voice-reactive ring instead
 * of an empty space or a fake picture.
 *
 * Touch: swipe sideways turns Sofia, pinch zooms, double tap resets, single tap calls [onTap]; the chip in
 * the corner switches the camera between face, waist-up and full body.
 *
 * @param lipSync current mouth state from [com.mia.ai.voice.TtsManager.lipFrame]; read every frame.
 */
@Composable
fun Sofia3DView(
    mood: Mood,
    speaking: Boolean,
    lipSync: () -> LipFrame,
    modifier: Modifier = Modifier,
    listening: Boolean = false,
    thinking: Boolean = false,
    initialFraming: Framing = Framing.HALF,
    onTap: (() -> Unit)? = null,
    glowColor: Color = LocalMiaPalette.current.glow,
) {
    val context = LocalContext.current
    val hasModel = remember { sofiaModelBundled(context) }
    if (!hasModel) {
        ModelMissing(speaking, listening, lipSync, glowColor, modifier)
        return
    }
    SofiaScene(mood, speaking, listening, thinking, lipSync, glowColor, initialFraming, onTap, modifier)
}

/** Sofia waves hello once per app launch, the first time she appears. */
private var greetedThisProcess = false

@Composable
private fun SofiaScene(
    mood: Mood,
    speaking: Boolean,
    listening: Boolean,
    thinking: Boolean,
    lipSync: () -> LipFrame,
    glowColor: Color,
    initialFraming: Framing,
    onTap: (() -> Unit)?,
    modifier: Modifier,
) {
    val p = LocalMiaPalette.current
    val context = LocalContext.current
    val engine = rememberEngine()
    val modelLoader = rememberModelLoader(engine)
    val environmentLoader = rememberEnvironmentLoader(engine)
    val cameraNode = rememberCameraNode(engine)
    val childNodes = rememberNodes()
    val keyLight = rememberNode { sofiaKeyLight(engine) }
    // Phone-friendly rendering: medium quality colour buffer and dynamic resolution, which lowers the internal
    // resolution on weak GPUs to keep the frame rate smooth.
    val view = rememberView(engine) {
        SceneView.createView(engine).apply {
            dynamicResolutionOptions = dynamicResolutionOptions.apply {
                enabled = true
                homogeneousScaling = true
                minScale = 0.6f
                quality = View.QualityLevel.MEDIUM
            }
            SofiaLook.configureView(engine, this)
        }
    }
    // Rim lights from behind: outline hair and shoulders against the room.
    val rimLights = remember(engine) { SofiaLook.createRimLights(engine) }
    DisposableEffect(rimLights) { onDispose { runCatching { SofiaLook.destroyLights(engine, rimLights) } } }
    var state by remember { mutableStateOf<LoadState>(LoadState.Loading) }
    var rig by remember { mutableStateOf<AvatarRig?>(null) }
    var modelNode by remember { mutableStateOf<ModelNode?>(null) }

    var framing by rememberSaveable { mutableStateOf(initialFraming) }
    val zoom = remember { floatArrayOf(1f) }
    val yaw = remember { floatArrayOf(0f) }
    val reframe = remember { booleanArrayOf(true) }
    LaunchedEffect(framing) { zoom[0] = 1f; reframe[0] = true }

    // Opaque scene (a transparent SurfaceView would be forced on top of the whole UI). The room picture
    // fills the background; the skybox only shows at the far edges of very wide screens.
    val skybox = remember(engine) {
        val c = SofiaLook.SKY
        Skybox.Builder().color(c[0], c[1], c[2], 1f).build(engine)
    }
    DisposableEffect(skybox) { onDispose { runCatching { engine.destroySkybox(skybox) } } }
    val baseEnvironment = rememberEnvironment(environmentLoader)
    val environment = remember(baseEnvironment, skybox) {
        baseEnvironment.indirectLight?.intensity = SofiaLook.IBL_INTENSITY
        Environment(baseEnvironment.indirectLight, skybox, baseEnvironment.sphericalHarmonics)
    }

    LaunchedEffect(modelLoader) {
        try {
            val instance = modelLoader.loadModelInstance(SOFIA_MODEL_ASSET)
                ?: throw IllegalStateException("GLB could not be parsed")
            val node = ModelNode(modelInstance = instance, autoAnimate = false, scaleToUnits = null, centerOrigin = null)
            SofiaLook.setShadows(engine, instance.entities, cast = true, receive = true)
            // The room does not turn with her (only her own node follows the swipe).
            runCatching { modelLoader.loadModelInstance(SOFIA_ROOM_ASSET) }
                .onFailure { Log.w("SofiaAvatar", "room not loaded: ${it.message}") }
                .getOrNull()
                ?.let {
                    SofiaLook.setShadows(engine, it.entities, cast = false, receive = true)
                    childNodes += ModelNode(modelInstance = it, autoAnimate = false, scaleToUnits = null, centerOrigin = null)
                }
            childNodes += node
            modelNode = node
            val r = try {
                AvatarRig(engine, instance, greetOnStart = !greetedThisProcess)
            } catch (e: Throwable) {
                // The model itself loaded: keep showing it (whole body framed), report the animation problem.
                Log.e("SofiaAvatar", "rig init failed", e)
                AvatarRig.frameWholeModel(instance.asset, cameraNode)
                val cause = generateSequence(e) { it.cause }.last()
                state = LoadState.Failed("${cause.javaClass.simpleName}: ${cause.message.orEmpty()}".take(160))
                return@LaunchedEffect
            }
            greetedThisProcess = true
            reframe[0] = true
            rig = r
            state = LoadState.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            Log.e("SofiaAvatar", "model load: out of memory", e)
            state = LoadState.Failed("out of memory")
        } catch (e: Throwable) {
            Log.e("SofiaAvatar", "model load failed", e)
            state = LoadState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    // Wardrobe: the chosen dress colour (shared with the live wallpaper).
    val outfitApplier = remember(engine) { OutfitApplier(engine) }
    var outfit by remember { mutableStateOf(SofiaWardrobe.current(context)) }
    DisposableEffect(context) {
        val stop = SofiaWardrobe.observe(context) { outfit = it }
        onDispose { stop() }
    }
    val outfitSwapped = remember { booleanArrayOf(false) }
    LaunchedEffect(outfit, modelNode) {
        val node = modelNode ?: return@LaunchedEffect
        if (outfit == SofiaOutfit.WINE && !outfitSwapped[0]) return@LaunchedEffect // the GLB already wears it
        val bmp = withContext(Dispatchers.IO) { SofiaWardrobe.decode(context, outfit) } ?: return@LaunchedEffect
        runCatching { outfitApplier.apply(node.modelInstance, bmp); outfitSwapped[0] = true }
            .onFailure { Log.w("SofiaAvatar", "outfit not applied: ${it.message}") }
        bmp.recycle()
    }

    val currentMood by rememberUpdatedState(mood)
    val currentSpeaking by rememberUpdatedState(speaking)
    val currentListening by rememberUpdatedState(listening)
    val currentThinking by rememberUpdatedState(thinking)
    val currentLip by rememberUpdatedState(lipSync)
    val currentOnTap by rememberUpdatedState(onTap)
    val lastFrame = remember { longArrayOf(0L) }
    val pending = remember { floatArrayOf(0f) }

    val gestures = remember(context) {
        val tap = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { currentOnTap?.invoke(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { zoom[0] = 1f; yaw[0] = 0f; reframe[0] = true; return true }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e2.pointerCount > 1) return false
                yaw[0] = (yaw[0] - dx * 0.35f).coerceIn(-170f, 170f)
                reframe[0] = true
                return true
            }
        })
        val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoom[0] = (zoom[0] * d.scaleFactor).coerceIn(AvatarRig.MIN_ZOOM, AvatarRig.MAX_ZOOM)
                reframe[0] = true
                return true
            }
        })
        val handler: (MotionEvent) -> Boolean = { e ->
            pinch.onTouchEvent(e)
            if (!pinch.isInProgress) tap.onTouchEvent(e)
            true
        }
        handler
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Scene(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = modelLoader,
            environmentLoader = environmentLoader,
            view = view,
            isOpaque = true,
            environment = environment,
            mainLightNode = keyLight,
            cameraNode = cameraNode,
            childNodes = childNodes,
            // Camera is placed by the rig; our own gestures turn the character and zoom.
            cameraManipulator = null as CameraGestureDetector.CameraManipulator?,
            onGestureListener = null,
            onTouchEvent = { e, _ -> gestures(e) },
            onFrame = { frameTimeNanos ->
                val r = rig
                if (r != null) {
                    if (reframe[0]) {
                        reframe[0] = false
                        modelNode?.rotation = Rotation(0f, yaw[0], 0f)
                        r.frameCamera(cameraNode, framing, zoom[0])
                    }
                    val prev = lastFrame[0]
                    lastFrame[0] = frameTimeNanos
                    val dt = if (prev == 0L) 1f / 60f else ((frameTimeNanos - prev) / 1e9f).coerceIn(0f, 0.1f)
                    // Animation runs at most ~60 Hz (high refresh screens don't double the CPU cost);
                    // it is time-based, so it looks the same at any frame rate.
                    pending[0] += dt
                    if (pending[0] >= MIN_STEP) {
                        val step = pending[0].coerceAtMost(0.1f)
                        pending[0] = 0f
                        try {
                            r.update(step, currentMood, currentLip(), currentSpeaking, currentListening, currentThinking)
                        } catch (e: Exception) {
                            Log.w("SofiaAvatar", "rig update failed: ${e.message}")
                        }
                    }
                }
            },
        )
        if (state == LoadState.Ready) {
            AssistChip(
                onClick = { framing = Framing.entries[(framing.ordinal + 1) % Framing.entries.size] },
                label = {
                    Text(
                        stringResource(
                            when (framing) {
                                Framing.PORTRAIT -> R.string.framing_portrait
                                Framing.HALF -> R.string.framing_half
                                Framing.FULL -> R.string.framing_full
                            }
                        ),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                leadingIcon = { Icon(Icons.Filled.CenterFocusWeak, stringResource(R.string.avatar_change_view), Modifier.size(16.dp)) },
                colors = AssistChipDefaults.assistChipColors(containerColor = p.surfaceHigh.copy(alpha = 0.7f), labelColor = p.textSecondary, leadingIconContentColor = p.textSecondary),
                border = null,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).semantics { contentDescription = context.getString(R.string.avatar_gestures_hint) },
            )
        }
        when (val s = state) {
            LoadState.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = glowColor)
                Text(
                    stringResource(R.string.model_loading),
                    color = p.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            is LoadState.Failed -> Text(
                stringResource(R.string.model_error, s.reason),
                color = p.offline,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp),
            )
            LoadState.Ready -> Unit
        }
    }
}

private const val MIN_STEP = 1f / 62f

/**
 * Shown when sofia.glb is not in the APK. States it plainly and still reacts to the real voice:
 * the ring follows the lip-sync loudness of the actual speech audio.
 */
@Composable
private fun ModelMissing(
    speaking: Boolean,
    listening: Boolean,
    lipSync: () -> LipFrame,
    glowColor: Color,
    modifier: Modifier,
) {
    val p = LocalMiaPalette.current
    var level by remember { mutableFloatStateOf(0f) }
    var phase by remember { mutableFloatStateOf(0f) }
    val currentLip by rememberUpdatedState(lipSync)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                phase += dt
                val target = currentLip().level
                level += (target - level) * (1f - kotlin.math.exp(-dt * 18f))
            }
        }
    }
    Column(
        modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val base = size.minDimension / 2f * 0.62f
                val breathe = 1f + 0.03f * kotlin.math.sin(phase * 1.5f)
                val listenBoost = if (listening) 0.08f else 0f
                val r = base * (breathe + listenBoost + (if (speaking) level * 0.35f else 0f))
                drawCircle(
                    Brush.radialGradient(listOf(glowColor.copy(alpha = 0.45f), Color.Transparent), center, r * 1.5f),
                    radius = r * 1.5f,
                )
                drawCircle(glowColor.copy(alpha = 0.9f), radius = r, style = Stroke(width = 3.dp.toPx()))
                drawCircle(p.surfaceHigh, radius = r * 0.86f)
            }
            Text("S", color = p.textPrimary, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        }
        Text(
            stringResource(R.string.model_missing_title),
            color = p.accentSoft,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 14.dp),
        )
        Text(
            stringResource(R.string.model_missing_text),
            color = p.textSecondary,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
