package com.mia.ai.ui.avatar

import android.content.Context
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.android.filament.Skybox
import com.mia.ai.R
import com.mia.ai.ai.Mood
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.LipFrame
import io.github.sceneview.Scene
import io.github.sceneview.environment.Environment
import io.github.sceneview.gesture.CameraGestureDetector
import io.github.sceneview.node.ModelNode
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberEnvironment
import io.github.sceneview.rememberEnvironmentLoader
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberNodes
import kotlinx.coroutines.CancellationException

/** Asset path of Sofia's 3D model (app/src/main/assets/models/sofia.glb). */
const val SOFIA_MODEL_ASSET = "models/sofia.glb"

fun sofiaModelBundled(context: Context): Boolean =
    runCatching { context.assets.list("models")?.contains("sofia.glb") == true }.getOrDefault(false)

private sealed interface LoadState {
    data object Loading : LoadState
    data object Ready : LoadState
    data class Failed(val reason: String) : LoadState
}

/**
 * Sofia's realistic 3D avatar (SceneView / Filament). If the GLB is not bundled, shows an honest
 * "model not added" panel with a voice-reactive ring instead of an empty space or a fake picture.
 *
 * @param lipSync current mouth state from [com.mia.ai.voice.TtsManager.lipFrame]; read every frame.
 */
@Composable
fun SofiaAvatar(
    mood: Mood,
    speaking: Boolean,
    lipSync: () -> LipFrame,
    modifier: Modifier = Modifier,
    listening: Boolean = false,
    thinking: Boolean = false,
    glowColor: Color = LocalMiaPalette.current.glow,
) {
    val context = LocalContext.current
    val hasModel = remember { sofiaModelBundled(context) }
    if (!hasModel) {
        ModelMissing(speaking, listening, lipSync, glowColor, modifier)
        return
    }
    SofiaScene(mood, speaking, listening, thinking, lipSync, glowColor, modifier)
}

@Composable
private fun SofiaScene(
    mood: Mood,
    speaking: Boolean,
    listening: Boolean,
    thinking: Boolean,
    lipSync: () -> LipFrame,
    glowColor: Color,
    modifier: Modifier,
) {
    val p = LocalMiaPalette.current
    val engine = rememberEngine()
    val modelLoader = rememberModelLoader(engine)
    val environmentLoader = rememberEnvironmentLoader(engine)
    val cameraNode = rememberCameraNode(engine)
    val childNodes = rememberNodes()
    var state by remember { mutableStateOf<LoadState>(LoadState.Loading) }
    var rig by remember { mutableStateOf<AvatarRig?>(null) }

    // Opaque scene: the background colour matches the app theme (a transparent SurfaceView would be
    // forced on top of the whole UI).
    val bg = p.backgroundTop
    val skybox = remember(engine, bg) {
        // Filament expects linear colour values.
        fun lin(c: Float) = Math.pow(c.toDouble(), 2.2).toFloat()
        Skybox.Builder().color(lin(bg.red), lin(bg.green), lin(bg.blue), 1f).build(engine)
    }
    DisposableEffect(skybox) { onDispose { runCatching { engine.destroySkybox(skybox) } } }
    val baseEnvironment = rememberEnvironment(environmentLoader)
    val environment = remember(baseEnvironment, skybox) {
        Environment(baseEnvironment.indirectLight, skybox, baseEnvironment.sphericalHarmonics)
    }

    LaunchedEffect(modelLoader) {
        try {
            val instance = modelLoader.loadModelInstance(SOFIA_MODEL_ASSET)
                ?: throw IllegalStateException("GLB could not be parsed")
            val node = ModelNode(modelInstance = instance, autoAnimate = false, scaleToUnits = null, centerOrigin = null)
            childNodes += node
            val r = AvatarRig(engine, instance)
            r.frameCamera(cameraNode)
            rig = r
            state = LoadState.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("SofiaAvatar", "model load failed", e)
            state = LoadState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    val currentMood by rememberUpdatedState(mood)
    val currentSpeaking by rememberUpdatedState(speaking)
    val currentListening by rememberUpdatedState(listening)
    val currentThinking by rememberUpdatedState(thinking)
    val currentLip by rememberUpdatedState(lipSync)
    val lastFrame = remember { longArrayOf(0L) }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Scene(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = modelLoader,
            environmentLoader = environmentLoader,
            isOpaque = true,
            environment = environment,
            cameraNode = cameraNode,
            childNodes = childNodes,
            // Fixed portrait camera: no orbit/zoom gestures.
            cameraManipulator = null as CameraGestureDetector.CameraManipulator?,
            onFrame = { frameTimeNanos ->
                val r = rig
                if (r != null) {
                    val prev = lastFrame[0]
                    lastFrame[0] = frameTimeNanos
                    val dt = if (prev == 0L) 1f / 60f else ((frameTimeNanos - prev) / 1e9f).coerceIn(0f, 0.1f)
                    try {
                        r.update(dt, currentMood, currentLip(), currentSpeaking, currentListening, currentThinking)
                    } catch (e: Exception) {
                        Log.w("SofiaAvatar", "rig update failed: ${e.message}")
                    }
                }
            },
        )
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
