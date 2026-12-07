package com.mia.ai.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mia.ai.R
import com.mia.ai.data.settings.ThemeChoice
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.ui.theme.MiaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings of the live wallpaper: opened by the gear in the system wallpaper picker (android:settingsActivity) and
 * from the app's settings. Changes apply to the running wallpaper at once.
 */
class WallpaperSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MiaTheme(ThemeChoice.PURPLE_NIGHT) { WallpaperSettingsScreen() } }
    }
}

private val INTERVALS = listOf(0 to R.string.wp_change_never, 20 to R.string.wp_change_20s, 45 to R.string.wp_change_45s,
    120 to R.string.wp_change_2m, 300 to R.string.wp_change_5m)

@Composable
private fun WallpaperSettingsScreen() {
    val context = LocalContext.current
    val p = LocalMiaPalette.current
    val poses = remember { PoseLibrary.load(context) }
    var s by remember { mutableStateOf(SofiaWallpaperSettings.load(context)) }
    fun update(n: WallpaperPrefs) { s = n; SofiaWallpaperSettings.save(context, n) }
    val enabled = if (s.enabledPoses.isEmpty()) poses.map { it.id }.toSet() else s.enabledPoses

    Column(
        Modifier.fillMaxSize().background(p.backgroundBrush).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.wp_settings_title), style = MaterialTheme.typography.headlineSmall, color = p.textPrimary)
        Button(onClick = { WallpaperSetup.open(context) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wallpaper_button)) }

        Toggle(R.string.wp_auto, s.autoAnimations) { update(s.copy(autoAnimations = it)) }
        Toggle(R.string.wp_touch, s.touchReactions) { update(s.copy(touchReactions = it)) }
        Toggle(R.string.wp_double_tap_greets, s.doubleTapGreets) { update(s.copy(doubleTapGreets = it)) }
        Toggle(R.string.wp_saver, s.batterySaver) { update(s.copy(batterySaver = it)) }
        Text(stringResource(R.string.wp_saver_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)

        Labeled(R.string.wp_speed) { Slider(s.speed, { update(s.copy(speed = it)) }, valueRange = 0.5f..1.5f) }
        Labeled(R.string.wp_intensity) { Slider(s.intensity, { update(s.copy(intensity = it)) }, valueRange = 0f..1.5f) }
        Labeled(R.string.wp_zoom) { Slider(s.zoom, { update(s.copy(zoom = it)) }, valueRange = 1f..1.6f) }
        Labeled(R.string.wp_position) { Slider(s.shiftY, { update(s.copy(shiftY = it)) }, valueRange = -0.2f..0.2f) }

        Text(stringResource(R.string.wp_change_every), color = p.textPrimary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            INTERVALS.forEach { (sec, label) ->
                FilterChip(selected = s.changeEveryS == sec, onClick = { update(s.copy(changeEveryS = sec)) }, label = { Text(stringResource(label)) })
            }
        }

        Text(stringResource(R.string.wp_poses), color = p.textPrimary, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.wp_poses_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        poses.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { pose ->
                    val on = pose.id in enabled
                    PoseThumb(pose.id, on, Modifier.weight(1f)) {
                        val n = if (on) enabled - pose.id else enabled + pose.id
                        if (n.isNotEmpty()) update(s.copy(enabledPoses = if (n.size == poses.size) emptySet() else n))
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        // The last crash of the app (if any): to send to whoever fixes it.
        var crash by remember { mutableStateOf(com.mia.ai.CrashLog.last(context)) }
        crash?.let { text ->
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.wp_crash_title), color = p.textPrimary, style = MaterialTheme.typography.titleMedium)
            Text(text.lineSequence().take(4).joinToString("\n"), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { com.mia.ai.CrashLog.share(context, text) }) { Text(stringResource(R.string.wp_crash_share)) }
                Button(onClick = { com.mia.ai.CrashLog.clear(context); crash = null }) { Text(stringResource(R.string.wp_crash_clear)) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Toggle(@StringRes label: Int, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = LocalMiaPalette.current.textPrimary, modifier = Modifier.weight(1f))
        Switch(value, onChange)
    }
}

@Composable
private fun Labeled(@StringRes label: Int, content: @Composable () -> Unit) {
    Column {
        Text(stringResource(label), color = LocalMiaPalette.current.textPrimary)
        content()
    }
}

@Composable
private fun PoseThumb(id: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, id) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("${PoseLibrary.ROOT}/$id/base.jpg").use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                }
            }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.aspectRatio(9f / 16f).clip(shape)
            .border(2.dp, if (on) LocalMiaPalette.current.accent else Color.Transparent, shape)
            .clickable(onClick = onClick),
    ) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().alpha(if (on) 1f else 0.35f), contentScale = ContentScale.Crop) }
        if (on) Text("✓", color = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}
