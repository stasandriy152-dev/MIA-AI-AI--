package com.mia.ai.ui.voice

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Small live camera view on the voice screen. While it is shown, pictures (JPEG, at most 768 px) go to
 * [onFrame] about twice a second; the live call decides how many it really sends.
 */
@Composable
fun SofiaCameraPreview(front: Boolean, onFrame: (ByteArray) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val frameCallback = rememberUpdatedState(onFrame)
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(front, owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var last = 0L
        var disposed = false
        future.addListener({
            if (disposed) return@addListener // closed before the camera was ready: don't turn it on
            val p = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = p
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { image ->
                try {
                    val now = System.currentTimeMillis()
                    if (now - last >= 500) {
                        last = now
                        val jpeg = toJpeg(image.toBitmap(), image.imageInfo.rotationDegrees)
                        frameCallback.value(jpeg)
                    }
                } catch (e: Exception) {
                    Log.w("SofiaCamera", "frame failed: ${e.message}")
                } finally {
                    image.close()
                }
            }
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, selector, preview, analysis)
            }.onFailure { Log.w("SofiaCamera", "camera failed: ${it.message}") }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            runCatching { provider?.unbindAll() }
        }
    }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    AndroidView(factory = { previewView }, modifier = modifier)
}

private fun toJpeg(src: Bitmap, rotation: Int): ByteArray {
    val scale = minOf(1f, 768f / maxOf(src.width, src.height))
    val m = Matrix().apply { postScale(scale, scale); postRotate(rotation.toFloat()) }
    val bmp = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
    if (bmp !== src) bmp.recycle()
    src.recycle()
    return out.toByteArray()
}
