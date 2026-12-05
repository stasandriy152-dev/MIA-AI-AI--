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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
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
import com.mia.ai.ui.avatar.SofiaAvatar
import com.mia.ai.ui.common.errorMessageRes
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.ListenError

@Composable
fun VoiceScreen(onBack: () -> Unit) {
    val vm = miaViewModel { VoiceViewModel(it) }
    val p = LocalMiaPalette.current
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val listen by vm.listen.collectAsStateWithLifecycle()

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

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening() else Toast.makeText(context, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
    }
    fun onMic() {
        when {
            ui.phase == VoicePhase.LISTENING -> vm.stopListening()
            ui.phase == VoicePhase.SPEAKING || ui.phase == VoicePhase.THINKING -> vm.interrupt()
            !vm.speechAvailable -> Toast.makeText(context, R.string.speech_unavailable, Toast.LENGTH_LONG).show()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> vm.startListening()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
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

    val pulseT = rememberInfiniteTransition(label = "voice")
    val pulse by pulseT.animateFloat(1f, 1.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "ring")

    Box(Modifier.fillMaxSize().background(p.backgroundBrush)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
                Text(stringResource(R.string.voice_chat), style = MaterialTheme.typography.titleLarge, color = p.textPrimary, modifier = Modifier.weight(1f))
                FilterChip(
                    selected = ui.handsFree,
                    onClick = vm::toggleHandsFree,
                    label = { Text(stringResource(R.string.hands_free)) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.accent.copy(alpha = 0.25f), selectedLabelColor = p.textPrimary),
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                SofiaAvatar(
                    mood = mood,
                    speaking = speaking,
                    lipSync = vm.lipSync,
                    listening = ui.phase == VoicePhase.LISTENING,
                    thinking = ui.phase == VoicePhase.THINKING,
                    glowColor = if (ui.phase == VoicePhase.LISTENING) p.accent else p.glow,
                    modifier = Modifier.fillMaxSize(),
                )
                // Tap anywhere on Sofia to interrupt her (overlay above the 3D surface).
                Box(
                    Modifier.matchParentSize()
                        .clickable(remember { MutableInteractionSource() }, indication = null) { if (speaking) vm.interrupt() },
                )
            }

            Text(
                stringResource(
                    when (ui.phase) {
                        VoicePhase.IDLE -> R.string.voice_tap_to_talk
                        VoicePhase.LISTENING -> R.string.listening
                        VoicePhase.THINKING -> R.string.thinking
                        VoicePhase.SPEAKING -> R.string.speaking_tap_to_interrupt
                    }
                ),
                color = p.accentSoft, style = MaterialTheme.typography.titleMedium,
            )
            Column(
                Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (ui.heard.isNotBlank()) Text("«${ui.heard}»", color = p.textSecondary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                if (ui.reply.isNotBlank()) Text(ui.reply, color = p.textPrimary, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                ui.error?.let { Text(stringResource(errorMessageRes(it)), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
            }

            Box(Modifier.padding(vertical = 20.dp).size(110.dp), contentAlignment = Alignment.Center) {
                if (ui.phase == VoicePhase.LISTENING) {
                    Box(
                        Modifier.size(84.dp).scale(pulse + listen.level * 0.35f).clip(CircleShape)
                            .background(p.accent.copy(alpha = 0.25f))
                    )
                }
                IconButton(
                    onClick = { onMic() },
                    modifier = Modifier.size(84.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(p.userBubbleStart, p.userBubbleEnd))),
                ) {
                    Icon(
                        when (ui.phase) {
                            VoicePhase.LISTENING -> Icons.Filled.Stop
                            VoicePhase.SPEAKING -> Icons.AutoMirrored.Filled.VolumeOff
                            VoicePhase.THINKING -> Icons.Filled.Stop
                            VoicePhase.IDLE -> Icons.Filled.Mic
                        },
                        contentDescription = stringResource(R.string.voice_input),
                        tint = Color.White, modifier = Modifier.size(40.dp),
                    )
                }
            }
            Text(stringResource(R.string.voice_privacy_note), color = p.textSecondary.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
        }
    }
}
