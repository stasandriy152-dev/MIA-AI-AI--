package com.mia.ai.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.mia.ai.R
import com.mia.ai.data.db.MessageEntity
import com.mia.ai.data.db.Roles
import com.mia.ai.data.db.Sources
import com.mia.ai.ui.theme.LocalMiaPalette
import java.text.DateFormat
import java.util.Date

private val MiaShape = RoundedCornerShape(topStart = 6.dp, topEnd = 22.dp, bottomEnd = 22.dp, bottomStart = 22.dp)
private val UserShape = RoundedCornerShape(topStart = 22.dp, topEnd = 6.dp, bottomEnd = 22.dp, bottomStart = 22.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: MessageEntity,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
    onDelete: () -> Unit,
) {
    val p = LocalMiaPalette.current
    val isUser = message.role == Roles.USER
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val time = remember(message.createdAt) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)) }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (!isUser && (message.source == Sources.INITIATIVE || message.source == Sources.REMINDER)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 6.dp, bottom = 2.dp)) {
                Icon(Icons.Filled.AutoAwesome, null, tint = p.accentSoft, modifier = Modifier.size(12.dp))
                Text(
                    stringResource(if (message.source == Sources.REMINDER) R.string.label_reminder else R.string.label_initiative),
                    style = MaterialTheme.typography.labelSmall, color = p.accentSoft,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        Box {
            Box(
                Modifier
                    .widthIn(max = 310.dp)
                    .clip(if (isUser) UserShape else MiaShape)
                    .then(
                        if (isUser) Modifier.background(p.accentBrush)
                        else Modifier.background(p.miaBubble).border(1.dp, p.glow.copy(alpha = 0.25f), MiaShape)
                    )
                    .combinedClickable(onClick = {}, onLongClick = { menu = true })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(message.content, color = if (isUser) Color.White else p.textPrimary, style = MaterialTheme.typography.bodyLarge)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.copy)) },
                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                    onClick = { clipboard.setText(AnnotatedString(message.content)); menu = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.speak)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null) },
                    onClick = { onSpeak(); menu = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete)) },
                    leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = { onDelete(); menu = false },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(time, style = MaterialTheme.typography.labelSmall, color = p.textSecondary.copy(alpha = 0.7f), modifier = Modifier.padding(horizontal = 6.dp))
            if (!isUser) {
                IconButton(onClick = onSpeak, modifier = Modifier.size(28.dp)) {
                    Icon(
                        if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(if (isSpeaking) R.string.stop_speaking else R.string.speak),
                        tint = if (isSpeaking) p.accent else p.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/** Bubble shown while Sofia's reply is streaming in. */
@Composable
fun StreamingBubble(text: String) {
    val p = LocalMiaPalette.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Box(
            Modifier
                .widthIn(max = 310.dp)
                .clip(MiaShape)
                .background(p.miaBubble)
                .border(1.dp, p.accent.copy(alpha = 0.4f), MiaShape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text("$text▍", color = p.textPrimary, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Animated "Sofia is typing" dots. */
@Composable
fun TypingIndicator() {
    val p = LocalMiaPalette.current
    val transition = rememberInfiniteTransition(label = "typing")
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(
            Modifier
                .clip(MiaShape)
                .background(p.miaBubble)
                .border(1.dp, p.glow.copy(alpha = 0.25f), MiaShape)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { i ->
                val y by transition.animateFloat(
                    initialValue = 0f, targetValue = -6f,
                    animationSpec = infiniteRepeatable(tween(420, delayMillis = i * 140), RepeatMode.Reverse),
                    label = "dot$i",
                )
                Box(
                    Modifier
                        .offset(y = y.dp)
                        .size(8.dp)
                        .background(Brush.verticalGradient(listOf(p.accentSoft, p.accent)), CircleShape)
                )
            }
            Spacer(Modifier.size(2.dp))
        }
    }
}
