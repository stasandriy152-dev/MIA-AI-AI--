package com.mia.ai.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.R
import com.mia.ai.ui.avatar.Sofia3DView
import com.mia.ai.ui.common.errorMessageRes
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.ListenError
import com.mia.ai.voice.live.LiveError
import com.mia.ai.voice.live.LiveErrorKind
import com.mia.ai.voice.live.LiveLine
import com.mia.ai.voice.live.LiveStatus
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun VoiceScreen(onBack: () -> Unit) {
    val vm = miaViewModel { VoiceViewModel(it) }
    val p = LocalMiaPalette.current
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val listen by vm.listen.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val live by vm.liveState.collectAsStateWithLifecycle()
    val isLive = mode == VoiceMode.LIVE
    val cameraFront by vm.live.camera.collectAsStateWithLifecycle()
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) { vm.live.setCamera(null); Toast.makeText(context, R.string.camera_permission_denied, Toast.LENGTH_LONG).show() }
    }
    fun hasCamera() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    // Sofia turned the camera on by voice: ask for the permission once if needed.
    LaunchedEffect(cameraFront) { if (cameraFront != null && !hasCamera()) cameraPermission.launch(Manifest.permission.CAMERA) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.onPause()
                Lifecycle.Event.ON_START -> vm.onResume()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingLive by remember { androidx.compose.runtime.mutableStateOf(false) }
    var pendingWake by remember { androidx.compose.runtime.mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            !granted -> Toast.makeText(context, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
            pendingWake -> { pendingWake = false; vm.enableWakeWord() }
            pendingLive -> vm.startLive()
            else -> vm.startListening()
        }
    }
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun onClassicMic() {
        when {
            ui.phase == VoicePhase.LISTENING -> vm.stopListening()
            ui.phase == VoicePhase.SPEAKING || ui.phase == VoicePhase.THINKING -> vm.interrupt()
            !vm.speechAvailable -> Toast.makeText(context, R.string.speech_unavailable, Toast.LENGTH_LONG).show()
            hasMic() -> vm.startListening()
            else -> { pendingLive = false; permission.launch(Manifest.permission.RECORD_AUDIO) }
        }
    }

    fun onLiveMic() {
        when {
            !live.inCall -> if (hasMic()) vm.startLive() else { pendingLive = true; permission.launch(Manifest.permission.RECORD_AUDIO) }
            live.status == LiveStatus.SPEAKING -> vm.interrupt()
            else -> vm.toggleMute()
        }
    }

    LaunchedEffect(listen.error) {
        val e = listen.error ?: return@LaunchedEffect
        if (e != ListenError.NO_MATCH) {
            val res = when (e) {
                ListenError.NO_PERMISSION -> R.string.mic_permission_denied
                ListenError.NETWORK -> R.string.listen_network
                ListenError.BUSY -> R.string.listen_busy
                ListenError.UNAVAILABLE -> R.string.speech_unavailable
                else -> R.string.listen_other
            }
            Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
        }
        vm.clearListenError()
    }

    // Voice level for the wave: the user's mic while listening, Sofia's voice while she speaks.
    val liveListening = isLive && live.inCall && (live.status == LiveStatus.LISTENING || live.status == LiveStatus.USER_SPEAKING)
    val level: () -> Float = {
        when {
            isLive && live.status == LiveStatus.SPEAKING -> vm.live.voiceLevel()
            isLive && live.inCall && !live.muted -> vm.live.micLevel()
            !isLive && ui.phase == VoicePhase.LISTENING -> listen.level
            !isLive && speaking -> vm.lipSync().level
            else -> 0f
        }
    }

    val pulseT = rememberInfiniteTransition(label = "voice")
    val pulse by pulseT.animateFloat(1f, 1.18f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "ring")

    Box(Modifier.fillMaxSize().background(p.backgroundBrush)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
                Text(stringResource(R.string.voice_chat), style = MaterialTheme.typography.titleLarge, color = p.textPrimary, modifier = Modifier.weight(1f))
                AssistChip(
                    onClick = { if (isLive) vm.useClassic() else vm.useLive() },
                    label = { Text(stringResource(if (isLive) R.string.live_voice else R.string.live_fallback_mode)) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = if (isLive) p.accent.copy(alpha = 0.25f) else p.surfaceHigh,
                        labelColor = p.textPrimary,
                    ),
                )
                if (!isLive) {
                    Spacer(Modifier.size(6.dp))
                    FilterChip(
                        selected = ui.handsFree,
                        onClick = vm::toggleHandsFree,
                        label = { Text(stringResource(R.string.hands_free)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.accent.copy(alpha = 0.25f), selectedLabelColor = p.textPrimary),
                    )
                }
            }

            val settingsNow by vm.settings.collectAsStateWithLifecycle()
            val wakeDownload by vm.wakeDownload.collectAsStateWithLifecycle()
            if (isLive && !settingsNow.wakeWord && !live.inCall) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(p.surfaceHigh).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val d = wakeDownload
                    Text(
                        when {
                            d == null -> stringResource(R.string.wake_tip)
                            d < 0f -> stringResource(R.string.wake_download_failed)
                            else -> stringResource(R.string.wake_downloading, (d * 100).toInt())
                        },
                        color = p.textPrimary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    if (d == null || d < 0f) TextButton(onClick = {
                        if (hasMic()) vm.enableWakeWord() else { pendingWake = true; permission.launch(Manifest.permission.RECORD_AUDIO) }
                    }) { Text(stringResource(R.string.wake_tip_on), color = p.accentSoft) }
                }
            }

            ui.fallbackReason?.let { reason ->
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(p.surfaceHigh).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(liveErrorText(reason, fallback = true), color = p.textPrimary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::useLive) { Text(stringResource(R.string.live_retry), color = p.accentSoft) }
                    TextButton(onClick = vm::dismissFallbackNotice) { Text("✕", color = p.textSecondary) }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Sofia3DView(
                    mood = mood,
                    speaking = speaking,
                    lipSync = vm.lipSync,
                    listening = if (isLive) liveListening else ui.phase == VoicePhase.LISTENING,
                    thinking = if (isLive) live.status == LiveStatus.THINKING else ui.phase == VoicePhase.THINKING,
                    glowColor = if (liveListening || ui.phase == VoicePhase.LISTENING) p.accent else p.glow,
                    // Tap on Sofia to interrupt her.
                    onTap = { if (speaking) vm.interrupt() },
                    modifier = Modifier.fillMaxSize(),
                )
                val front = cameraFront
                if (isLive && live.inCall && front != null && hasCamera()) {
                    SofiaCameraPreview(
                        front = front,
                        onFrame = vm.live::sendFrame,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(width = 120.dp, height = 160.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
                    )
                }
            }

            Text(
                if (isLive) stringResource(liveStatusRes(live.status, live.muted)) else stringResource(
                    when (ui.phase) {
                        VoicePhase.IDLE -> R.string.voice_tap_to_talk
                        VoicePhase.LISTENING -> R.string.listening
                        VoicePhase.THINKING -> R.string.thinking
                        VoicePhase.SPEAKING -> R.string.speaking_tap_to_interrupt
                    }
                ),
                color = p.accentSoft, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            )
            VoiceWave(level = level, color = if (speaking) p.glow else p.accent, active = (isLive && live.inCall) || ui.phase != VoicePhase.IDLE,
                modifier = Modifier.fillMaxWidth().height(44.dp).padding(vertical = 4.dp))

            if (isLive) {
                LiveTranscript(live.lines, Modifier.fillMaxWidth().heightIn(max = 170.dp))
                if (live.inCall && live.status == LiveStatus.SPEAKING) {
                    Text(stringResource(R.string.live_hint_interrupt), color = p.textSecondary, style = MaterialTheme.typography.labelSmall)
                }
                live.error?.let { Text(liveErrorText(it, fallback = false), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
            } else {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (ui.heard.isNotBlank()) Text("«${ui.heard}»", color = p.textSecondary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    if (ui.reply.isNotBlank()) Text(ui.reply, color = p.textPrimary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                    ui.error?.let { Text(stringResource(errorMessageRes(it)), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isLive && live.inCall) {
                    // "Look": Sofia sees through the back camera (tap again to turn it off).
                    IconButton(
                        onClick = {
                            if (cameraFront != null) vm.live.setCamera(null)
                            else { vm.live.setCamera(false); if (!hasCamera()) cameraPermission.launch(Manifest.permission.CAMERA) }
                        },
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(p.accent.copy(alpha = 0.25f)),
                    ) {
                        Icon(
                            if (cameraFront != null) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                            stringResource(if (cameraFront != null) R.string.camera_off else R.string.camera_on), tint = Color.White,
                        )
                    }
                } else Spacer(Modifier.size(56.dp))
                Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
                    val ringOn = if (isLive) liveListening && !live.muted else ui.phase == VoicePhase.LISTENING
                    if (ringOn) {
                        Box(Modifier.size(88.dp).scale(pulse + level() * 0.3f).clip(CircleShape).background(p.accent.copy(alpha = 0.22f)))
                    }
                    IconButton(
                        onClick = { if (isLive) onLiveMic() else onClassicMic() },
                        modifier = Modifier.size(88.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(p.userBubbleStart, p.userBubbleEnd))),
                    ) {
                        val icon = if (isLive) when {
                            !live.inCall -> Icons.Filled.Mic
                            live.status == LiveStatus.SPEAKING -> Icons.AutoMirrored.Filled.VolumeOff
                            live.muted -> Icons.Filled.MicOff
                            else -> Icons.Filled.Mic
                        } else when (ui.phase) {
                            VoicePhase.LISTENING, VoicePhase.THINKING -> Icons.Filled.Stop
                            VoicePhase.SPEAKING -> Icons.AutoMirrored.Filled.VolumeOff
                            VoicePhase.IDLE -> Icons.Filled.Mic
                        }
                        val desc = if (isLive) when {
                            !live.inCall -> R.string.voice_input
                            live.status == LiveStatus.SPEAKING -> R.string.live_interrupt
                            live.muted -> R.string.live_unmute
                            else -> R.string.live_mute
                        } else R.string.voice_input
                        Icon(icon, contentDescription = stringResource(desc), tint = Color.White, modifier = Modifier.size(42.dp))
                    }
                }
                if (isLive && live.inCall) {
                    IconButton(
                        onClick = vm::endLive,
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(Color(0xFFE5484D)),
                    ) { Icon(Icons.Filled.CallEnd, stringResource(R.string.live_end_call), tint = Color.White) }
                } else Spacer(Modifier.size(56.dp))
            }
            Text(stringResource(R.string.voice_privacy_note), color = p.textSecondary.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun liveStatusRes(status: LiveStatus, muted: Boolean): Int = when (status) {
    LiveStatus.IDLE, LiveStatus.FAILED -> R.string.live_status_idle
    LiveStatus.CONNECTING -> R.string.live_status_connecting
    LiveStatus.RECONNECTING -> R.string.live_status_reconnecting
    LiveStatus.LISTENING -> if (muted) R.string.live_status_muted else R.string.live_status_listening
    LiveStatus.USER_SPEAKING -> R.string.live_status_you_speak
    LiveStatus.THINKING -> R.string.live_status_thinking
    LiveStatus.SPEAKING -> R.string.live_status_speaking
}

@Composable
private fun liveErrorText(e: LiveError, fallback: Boolean): String {
    val base = when (e.kind) {
        LiveErrorKind.NOT_CONFIGURED -> stringResource(R.string.live_err_not_configured)
        LiveErrorKind.DIRECT_MODE -> stringResource(R.string.live_err_direct)
        LiveErrorKind.OLD_SERVER -> stringResource(R.string.live_err_old_server)
        LiveErrorKind.AUTH -> stringResource(R.string.live_err_auth)
        LiveErrorKind.NETWORK -> stringResource(R.string.live_err_network)
        LiveErrorKind.RATE_LIMIT -> stringResource(R.string.live_err_rate)
        LiveErrorKind.MIC -> stringResource(R.string.speech_unavailable)
        LiveErrorKind.OTHER -> stringResource(R.string.live_err_other, e.detail.take(120))
    }
    return if (fallback && e.kind != LiveErrorKind.DIRECT_MODE && e.kind != LiveErrorKind.OLD_SERVER) base + " " + stringResource(R.string.live_switched_fallback) else base
}

/** The conversation of this call as chat bubbles, newest at the bottom. */
@Composable
private fun LiveTranscript(lines: List<LiveLine>, modifier: Modifier) {
    val p = LocalMiaPalette.current
    val state = rememberLazyListState()
    LaunchedEffect(lines.size, lines.lastOrNull()?.text?.length) {
        if (lines.isNotEmpty()) state.animateScrollToItem(lines.size - 1)
    }
    LazyColumn(modifier, state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(lines, key = { it.id }) { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.fromUser) Arrangement.End else Arrangement.Start) {
                Text(
                    line.text.ifEmpty { "…" },
                    color = if (line.fromUser) Color.White else p.textPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(max = 290.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (line.fromUser) p.accentBrush else Brush.linearGradient(listOf(p.miaBubble, p.miaBubble)))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** Animated voice wave: bars that follow the loudness of whoever is talking. */
@Composable
private fun VoiceWave(level: () -> Float, color: Color, active: Boolean, modifier: Modifier) {
    var smooth by remember { mutableFloatStateOf(0f) }
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                time += dt
                val target = if (active) level().coerceIn(0f, 1f) else 0f
                smooth += (target - smooth) * (dt * 12f).coerceAtMost(1f)
            }
        }
    }
    Canvas(modifier) {
        val bars = 32
        val gap = size.width / bars
        val w = gap * 0.55f
        val mid = size.height / 2
        for (i in 0 until bars) {
            val x = i * gap + (gap - w) / 2
            val phase = i / bars.toFloat() * 2 * PI.toFloat()
            val idle = if (active) 0.12f else 0.06f
            val wave = abs(sin(time * 5f + phase * 2f)) * 0.6f + abs(sin(time * 2.3f + phase * 3f)) * 0.4f
            val h = (idle + smooth * wave) * size.height
            drawRoundRect(
                color = color.copy(alpha = 0.55f + 0.45f * smooth),
                topLeft = Offset(x, mid - h / 2),
                size = Size(w, h.coerceAtLeast(3f)),
                cornerRadius = CornerRadius(w / 2, w / 2),
            )
        }
    }
}
