package com.mia.ai.ui.chat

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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.R
import com.mia.ai.ai.ErrorKind
import com.mia.ai.ui.avatar.MiaAvatar
import com.mia.ai.ui.common.ConnectionStatus
import com.mia.ai.ui.common.EmptyState
import com.mia.ai.ui.common.errorMessageRes
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.ListenError

@Composable
fun ChatScreen(
    requestedConversationId: Long?,
    onBack: () -> Unit,
    onHistory: () -> Unit,
    onVoice: () -> Unit,
) {
    val vm = miaViewModel(key = "chat_${requestedConversationId ?: "active"}") { ChatViewModel(it, requestedConversationId) }
    val p = LocalMiaPalette.current
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val listen by vm.listen.collectAsStateWithLifecycle()
    val speakingId by vm.speakingMessageId.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening()
        else Toast.makeText(context, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
    }
    fun onMic() {
        when {
            listen.listening -> vm.stopListening()
            !vm.speechAvailable -> Toast.makeText(context, R.string.speech_unavailable, Toast.LENGTH_LONG).show()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> vm.startListening()
            else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(messages.size, ui.thinking) { if (messages.isNotEmpty() || ui.thinking) listState.animateScrollToItem(0) }
    LaunchedEffect(Unit) {
        vm.ttsErrors.collect { code ->
            val res = when (code) {
                "cloud_fallback" -> R.string.tts_cloud_fallback
                "tts_lang" -> R.string.tts_lang_missing
                else -> R.string.tts_init_failed
            }
            Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(listen.error) {
        val e = listen.error ?: return@LaunchedEffect
        val res = when (e) {
            ListenError.NO_MATCH -> R.string.listen_no_match
            ListenError.NO_PERMISSION -> R.string.mic_permission_denied
            ListenError.NETWORK -> R.string.listen_network
            ListenError.BUSY -> R.string.listen_busy
            ListenError.UNAVAILABLE -> R.string.speech_unavailable
            ListenError.OTHER -> R.string.listen_other
        }
        Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
        vm.clearListenError()
    }

    Column(Modifier.fillMaxSize().background(p.backgroundBrush).statusBarsPadding().navigationBarsPadding().imePadding()) {
        // ---------- top bar ----------
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(p.surfaceHigh).border(1.5.dp, p.accent, CircleShape),
                contentAlignment = Alignment.TopCenter,
            ) {
                MiaAvatar(Modifier.offset(y = 16.dp).requiredSize(84.dp, 105.dp), mood = mood, speaking = speakingId != null, showBackground = false)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(stringResource(R.string.mia_name), style = MaterialTheme.typography.titleMedium, color = p.textPrimary)
                val statusText = when {
                    ui.generating -> stringResource(R.string.typing)
                    listen.listening -> stringResource(R.string.listening)
                    status == ConnectionStatus.ONLINE -> stringResource(R.string.status_online)
                    status == ConnectionStatus.CHECKING -> stringResource(R.string.status_checking)
                    status == ConnectionStatus.NOT_CONFIGURED -> stringResource(R.string.status_not_configured)
                    else -> stringResource(R.string.status_offline)
                }
                Text(
                    statusText, style = MaterialTheme.typography.labelSmall,
                    color = if (status == ConnectionStatus.ONLINE || ui.generating) p.online else p.textSecondary,
                )
            }
            IconButton(onClick = vm::toggleAutoSpeak) {
                Icon(
                    if (settings.autoSpeak) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    stringResource(R.string.auto_speak), tint = if (settings.autoSpeak) p.accent else p.textSecondary,
                )
            }
            IconButton(onClick = onVoice) { Icon(Icons.Filled.GraphicEq, stringResource(R.string.voice_chat), tint = p.textSecondary) }
            IconButton(onClick = onHistory) { Icon(Icons.Filled.History, stringResource(R.string.history), tint = p.textSecondary) }
            IconButton(onClick = vm::newConversation) { Icon(Icons.Filled.AddComment, stringResource(R.string.new_chat), tint = p.textSecondary) }
        }

        // ---------- messages ----------
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty() && !ui.generating) {
                EmptyState(stringResource(R.string.chat_empty), Modifier.align(Alignment.Center))
            }
            LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize()) {
                if (ui.thinking) item(key = "typing") { TypingIndicator() }
                ui.streaming?.let { text -> if (text.isNotEmpty()) item(key = "streaming") { StreamingBubble(text) } }
                items(messages.asReversed(), key = { it.id }) { m ->
                    MessageBubble(
                        message = m,
                        isSpeaking = speakingId == m.id,
                        onSpeak = { vm.speak(m) },
                        onDelete = { vm.deleteMessage(m.id) },
                    )
                }
            }
        }

        // ---------- error banner ----------
        ui.error?.let { err ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.15f)).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(errorMessageRes(err)), color = p.textPrimary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (err.kind != ErrorKind.NOT_CONFIGURED && err.kind != ErrorKind.NO_MODEL) {
                    TextButton(onClick = vm::retry) { Text(stringResource(R.string.retry), color = p.accent, fontWeight = FontWeight.SemiBold) }
                }
                TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.close), color = p.textSecondary) }
            }
        }

        // ---------- input ----------
        val mic = rememberInfiniteTransition(label = "mic")
        val pulse by mic.animateFloat(1f, 1.18f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "pulse")
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.Bottom) {
            TextField(
                value = if (listen.listening && listen.partial.isNotEmpty()) listen.partial else ui.input,
                onValueChange = vm::onInput,
                placeholder = { Text(stringResource(if (listen.listening) R.string.listening else R.string.message_hint)) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(26.dp),
                maxLines = 5,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = p.surfaceHigh, unfocusedContainerColor = p.surface,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = p.accent,
                ),
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = { onMic() },
                modifier = Modifier.size(52.dp).scale(if (listen.listening) pulse * (1f + listen.level * 0.15f) else 1f)
                    .clip(CircleShape).background(if (listen.listening) p.accent else p.surfaceHigh),
            ) {
                Icon(
                    if (listen.listening) Icons.Filled.Stop else Icons.Filled.Mic,
                    stringResource(R.string.voice_input), tint = if (listen.listening) Color.White else p.accentSoft,
                )
            }
            Spacer(Modifier.width(6.dp))
            val canSend = ui.input.isNotBlank() && !ui.generating
            IconButton(
                onClick = { if (ui.generating) vm.stopGeneration() else vm.send() },
                enabled = canSend || ui.generating,
                modifier = Modifier.size(52.dp).clip(CircleShape)
                    .background(if (canSend || ui.generating) p.accentBrush else androidx.compose.ui.graphics.SolidColor(p.surfaceHigh)),
            ) {
                Icon(
                    if (ui.generating) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                    stringResource(if (ui.generating) R.string.stop else R.string.send), tint = Color.White,
                )
            }
        }
    }
}
