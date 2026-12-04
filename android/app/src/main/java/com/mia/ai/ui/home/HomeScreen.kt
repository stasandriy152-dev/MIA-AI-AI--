package com.mia.ai.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.R
import com.mia.ai.ui.avatar.MiaAvatar
import com.mia.ai.ui.common.ConnectionStatus
import com.mia.ai.ui.common.StatusChip
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import java.util.Calendar

@Composable
fun HomeScreen(
    onChat: () -> Unit,
    onVoice: () -> Unit,
    onSettings: () -> Unit,
    onMemory: () -> Unit,
    onReminders: () -> Unit,
) {
    val vm = miaViewModel { HomeViewModel(it) }
    val p = LocalMiaPalette.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val memoryCount by vm.memoryCount.collectAsStateWithLifecycle()

    LaunchedEffect(settings.baseUrl, settings.hasAccessToken, settings.apiMode) { vm.refresh() }

    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> R.string.greeting_morning
            in 12..17 -> R.string.greeting_day
            in 18..22 -> R.string.greeting_evening
            else -> R.string.greeting_night
        }
    }

    Box(Modifier.fillMaxSize().background(p.backgroundBrush)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(status)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onReminders) { Icon(Icons.Filled.Alarm, stringResource(R.string.reminders), tint = p.textSecondary) }
                IconButton(onClick = onMemory) { Icon(Icons.Filled.Psychology, stringResource(R.string.memory), tint = p.textSecondary) }
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.settings), tint = p.textSecondary) }
            }

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(36.dp))
                        .border(
                            1.5.dp,
                            Brush.verticalGradient(listOf(p.accent.copy(alpha = 0.7f), p.glow.copy(alpha = 0.2f))),
                            RoundedCornerShape(36.dp),
                        )
                        .background(Brush.verticalGradient(listOf(p.surfaceHigh, p.background)))
                        .clickable(remember { MutableInteractionSource() }, indication = null) { vm.poke() },
                ) {
                    MiaAvatar(mood = mood, speaking = speaking, glowColor = p.glow)
                }
            }

            Text(
                stringResource(R.string.mia_name),
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 40.sp),
                color = p.textPrimary,
                fontWeight = FontWeight.Bold,
            )
            val name = settings.userName
            Text(
                stringResource(greeting) + if (name.isBlank()) "" else ", $name",
                style = MaterialTheme.typography.bodyLarge,
                color = p.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (memoryCount > 0) {
                Text(
                    stringResource(R.string.memory_count, memoryCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.accentSoft.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            if (status == ConnectionStatus.NOT_CONFIGURED) {
                Column(
                    Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(p.surfaceHigh)
                        .clickable(onClick = onSettings)
                        .padding(14.dp),
                ) {
                    Text(stringResource(R.string.setup_needed_title), color = p.accentSoft, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.setup_needed_text), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onChat,
                    modifier = Modifier.weight(1f).height(58.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Box(Modifier.fillMaxSize().background(p.accentBrush), contentAlignment = Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.Chat, null, tint = Color.White)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.open_chat), color = Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                OutlinedButton(
                    onClick = onVoice,
                    modifier = Modifier.size(58.dp),
                    shape = CircleShape,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, p.accent),
                ) {
                    Icon(Icons.Filled.Mic, stringResource(R.string.voice_chat), tint = p.accent, modifier = Modifier.size(28.dp))
                }
            }
        }
    }
}
