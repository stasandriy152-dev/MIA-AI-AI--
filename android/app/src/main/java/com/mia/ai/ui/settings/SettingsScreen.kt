package com.mia.ai.ui.settings

import android.Manifest
import android.app.TimePickerDialog
import android.os.Build
import android.text.format.DateFormat as AndroidDateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mia.ai.BuildConfig
import com.mia.ai.R
import com.mia.ai.data.settings.ApiMode
import com.mia.ai.data.settings.LiveProvider
import com.mia.ai.data.settings.VoiceEngine
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.data.settings.ThemeChoice
import com.mia.ai.data.settings.TtsEngine
import com.mia.ai.ui.common.ConfirmDialog
import com.mia.ai.ui.common.SectionCard
import com.mia.ai.ui.common.errorMessageRes
import com.mia.ai.ui.common.formatMinutes
import com.mia.ai.ui.common.miaViewModel
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.ui.theme.paletteFor
import com.mia.ai.work.NotificationHelper

@Composable
fun SettingsScreen(onBack: () -> Unit, onMemory: () -> Unit, onReminders: () -> Unit) {
    val vm = miaViewModel { SettingsViewModel(it) }
    val p = LocalMiaPalette.current
    val loaded by vm.settings.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().background(p.backgroundBrush).statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = p.textPrimary) }
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge, color = p.textPrimary)
        }
        val s = loaded
        if (s == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = p.accent) }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ConnectionSection(vm, s)
                ProfileSection(vm, s)
                PersonalitySection(vm, s)
                VoiceSection(vm, s)
                MemorySection(vm, s, onMemory, onReminders)
                NotificationsSection(vm, s)
                AppearanceSection(vm, s)
                PrivacySection(vm, onBack)
                AboutSection()
            }
        }
    }
}

// ---------------- helpers ----------------

@Composable
private fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    val p = LocalMiaPalette.current
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = p.textPrimary)
            subtitle?.let { Text(it, color = p.textSecondary, style = MaterialTheme.typography.bodyMedium) }
        }
        Switch(checked, onChange, colors = SwitchDefaults.colors(checkedTrackColor = p.accent))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val p = LocalMiaPalette.current
    Column {
        Text(title, color = p.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.accent.copy(alpha = 0.3f), selectedLabelColor = p.textPrimary),
                )
            }
        }
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String, onChange: (Float) -> Unit) {
    val p = LocalMiaPalette.current
    var local by remember(value) { mutableStateOf(value) }
    Column {
        Row { Text(title, color = p.textPrimary, modifier = Modifier.weight(1f)); Text(format(local), color = p.accentSoft) }
        Slider(value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local) }, valueRange = range)
    }
}

/** Text field with local state that commits every change (avoids cursor jumps from async storage). */
@Composable
private fun CommitTextField(label: String, initial: String, singleLine: Boolean = true, onCommit: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    OutlinedTextField(
        value = text, onValueChange = { text = it; onCommit(it) }, label = { Text(label) },
        singleLine = singleLine, minLines = if (singleLine) 1 else 3, modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TimeRow(title: String, minutes: Int, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    val p = LocalMiaPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = p.textPrimary, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = {
            TimePickerDialog(context, { _, h, m -> onChange(h * 60 + m) }, minutes / 60, minutes % 60, AndroidDateFormat.is24HourFormat(context)).show()
        }) { Text(formatMinutes(minutes)) }
    }
}

@Composable
private fun LinkRow(title: String, onClick: () -> Unit) {
    val p = LocalMiaPalette.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = p.textPrimary, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.textSecondary)
    }
}

// ---------------- sections ----------------

@Composable
private fun ConnectionSection(vm: SettingsViewModel, s: AppSettings) {
    val p = LocalMiaPalette.current
    val test by vm.test.collectAsStateWithLifecycle()
    var mode by remember { mutableStateOf(s.apiMode) }
    var url by remember { mutableStateOf(s.baseUrl) }
    var token by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(s.model) }
    var showToken by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }

    SectionCard(stringResource(R.string.section_api)) {
        ChoiceRow(
            stringResource(R.string.api_mode),
            listOf(ApiMode.BACKEND to stringResource(R.string.api_mode_backend), ApiMode.DIRECT to stringResource(R.string.api_mode_direct)),
            mode,
        ) { mode = it }
        Text(
            stringResource(if (mode == ApiMode.BACKEND) R.string.api_mode_backend_hint else R.string.api_mode_direct_hint),
            color = p.textSecondary, style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            url, { url = it.trim() }, label = { Text(stringResource(R.string.api_url)) },
            placeholder = { Text(if (mode == ApiMode.BACKEND) "https://mia.example.com" else "http://192.168.1.10:1234/v1") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        if (url.startsWith("http://") && !isLocalAddress(url)) {
            Text(stringResource(R.string.http_warning), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedTextField(
            token, { token = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(if (mode == ApiMode.BACKEND) R.string.api_token else R.string.api_key_optional)) },
            placeholder = { Text(stringResource(if (s.hasAccessToken) R.string.token_saved else R.string.token_empty)) },
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showToken = !showToken }) {
                    Icon(if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, null)
                }
            },
        )
        Text(stringResource(R.string.token_security_note), color = p.textSecondary, style = MaterialTheme.typography.labelSmall)
        Box {
            OutlinedTextField(
                model, { model = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.api_model)) },
                placeholder = { Text(stringResource(if (mode == ApiMode.BACKEND) R.string.model_server_default else R.string.model_required)) },
                trailingIcon = {
                    val models = (test as? TestResult.Ok)?.models.orEmpty()
                    if (models.isNotEmpty()) IconButton(onClick = { modelMenu = true }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }
                },
            )
            DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                (test as? TestResult.Ok)?.models.orEmpty().take(50).forEach { m ->
                    DropdownMenuItem(text = { Text(m) }, onClick = { model = m; modelMenu = false })
                }
            }
        }
        SliderRow(stringResource(R.string.temperature), s.temperature, 0f..1.5f, { "%.2f".format(it) }) { v -> vm.update { it.copy(temperature = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    vm.saveConnection({ it.copy(apiMode = mode, baseUrl = url, model = model) }, token.takeIf { it.isNotBlank() })
                    token = ""
                },
                colors = ButtonDefaults.buttonColors(containerColor = p.accent),
            ) { Text(stringResource(R.string.save_and_test)) }
            OutlinedButton(onClick = vm::testConnection) { Text(stringResource(R.string.test_connection)) }
        }
        when (val t = test) {
            TestResult.Testing -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = p.accent)
                Text("  " + stringResource(R.string.testing), color = p.textSecondary)
            }
            is TestResult.Ok -> Text(
                stringResource(R.string.test_ok, t.models.size) + if (t.models.isNotEmpty()) "\n" + t.models.take(5).joinToString() else "",
                color = p.online,
            )
            is TestResult.Failed -> Text(stringResource(errorMessageRes(t.error)) + "\n" + (t.error.message ?: ""), color = MaterialTheme.colorScheme.error)
            null -> {}
        }
    }
}

private fun isLocalAddress(url: String): Boolean {
    val host = url.removePrefix("http://").substringBefore('/').substringBefore(':')
    return host == "localhost" || host == "10.0.2.2" || host.startsWith("192.168.") || host.startsWith("10.") ||
        host.startsWith("127.") || Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host) || host.endsWith(".local")
}

@Composable
private fun ProfileSection(vm: SettingsViewModel, s: AppSettings) {
    SectionCard(stringResource(R.string.section_profile)) {
        CommitTextField(stringResource(R.string.your_name), s.userName) { v -> vm.update { it.copy(userName = v) } }
    }
}

@Composable
private fun PersonalitySection(vm: SettingsViewModel, s: AppSettings) {
    val levels = listOf(0 to stringResource(R.string.level_low), 1 to stringResource(R.string.level_medium), 2 to stringResource(R.string.level_high))
    SectionCard(stringResource(R.string.section_personality)) {
        ChoiceRow(stringResource(R.string.flirt_level), levels, s.flirtLevel) { v -> vm.update { it.copy(flirtLevel = v) } }
        ChoiceRow(stringResource(R.string.humor_level), levels, s.humorLevel) { v -> vm.update { it.copy(humorLevel = v) } }
        ChoiceRow(
            stringResource(R.string.response_length),
            listOf(0 to stringResource(R.string.length_short), 1 to stringResource(R.string.length_medium), 2 to stringResource(R.string.length_long)),
            s.responseLength,
        ) { v -> vm.update { it.copy(responseLength = v) } }
        SwitchRow(stringResource(R.string.playful_jealousy), s.jealousy, stringResource(R.string.playful_jealousy_hint)) { v -> vm.update { it.copy(jealousy = v) } }
        CommitTextField(stringResource(R.string.pet_name), s.petName) { v -> vm.update { it.copy(petName = v) } }
        CommitTextField(stringResource(R.string.custom_persona), s.customPersona, singleLine = false) { v -> vm.update { it.copy(customPersona = v.take(800)) } }
    }
}

@Composable
private fun VoiceSection(vm: SettingsViewModel, s: AppSettings) {
    val p = LocalMiaPalette.current
    val voices by vm.voices.collectAsStateWithLifecycle()
    var voiceMenu by remember { mutableStateOf(false) }
    LaunchedEffect(s.language) { vm.loadVoices(s.language) }
    val sample = stringResource(R.string.voice_sample)

    SectionCard(stringResource(R.string.section_voice)) {
        ChoiceRow(
            stringResource(R.string.voice_engine),
            listOf(VoiceEngine.LIVE to stringResource(R.string.voice_engine_live), VoiceEngine.CLASSIC to stringResource(R.string.voice_engine_classic)),
            s.voiceEngine,
        ) { v -> vm.update { it.copy(voiceEngine = v) } }
        Text(stringResource(R.string.voice_engine_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        if (s.voiceEngine == VoiceEngine.LIVE) {
            ChoiceRow(
                stringResource(R.string.live_provider),
                listOf(
                    LiveProvider.AUTO to stringResource(R.string.live_provider_auto),
                    LiveProvider.GEMINI to stringResource(R.string.live_provider_gemini),
                    LiveProvider.OPENAI to stringResource(R.string.live_provider_openai),
                ),
                s.liveProvider,
            ) { v -> vm.update { it.copy(liveProvider = v) } }
            Text(stringResource(R.string.live_provider_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
            if (s.liveProvider != LiveProvider.OPENAI) {
                ChoiceRow(stringResource(R.string.gemini_voice_choice), vm.geminiVoices.map { it to it }, s.geminiVoice) { v -> vm.update { it.copy(geminiVoice = v) } }
                Text(stringResource(R.string.gemini_voice_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
            }
            if (s.liveProvider != LiveProvider.GEMINI) {
                ChoiceRow(stringResource(R.string.openai_voice_choice), listOf("marin" to "Marin", "cedar" to "Cedar"), s.liveVoice) { v -> vm.update { it.copy(liveVoice = v) } }
                Text(stringResource(R.string.live_voice_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
                SwitchRow(stringResource(R.string.live_economy), s.liveEconomy, stringResource(R.string.live_economy_hint)) { v -> vm.update { it.copy(liveEconomy = v) } }
            }
            PhoneControlRow()
            BubbleRow()
            CourierRow()
            MessagesRow()
            AssistantRows(vm, s)
        }
        SwitchRow(stringResource(R.string.auto_speak), s.autoSpeak, stringResource(R.string.auto_speak_hint)) { v -> vm.update { it.copy(autoSpeak = v) } }
        SwitchRow(stringResource(R.string.voice_auto_send), s.voiceAutoSend) { v -> vm.update { it.copy(voiceAutoSend = v) } }
        ChoiceRow(
            stringResource(R.string.tts_engine),
            listOf(TtsEngine.ANDROID to stringResource(R.string.tts_android), TtsEngine.CLOUD to stringResource(R.string.tts_cloud)),
            s.ttsEngine,
        ) { v -> vm.update { it.copy(ttsEngine = v) } }
        if (s.ttsEngine == TtsEngine.CLOUD) {
            Text(stringResource(R.string.tts_cloud_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        Box {
            val current = if (s.ttsEngine == TtsEngine.CLOUD) s.cloudVoice
            else voices.firstOrNull { it.id == s.androidVoice }?.label ?: stringResource(R.string.voice_default)
            OutlinedButton(onClick = { voiceMenu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.voice) + ": " + current)
            }
            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                if (s.ttsEngine == TtsEngine.CLOUD) {
                    vm.cloudVoices.forEach { v ->
                        DropdownMenuItem(text = { Text(v) }, onClick = { vm.update { it.copy(cloudVoice = v) }; voiceMenu = false })
                    }
                } else {
                    DropdownMenuItem(text = { Text(stringResource(R.string.voice_default)) }, onClick = { vm.update { it.copy(androidVoice = "") }; voiceMenu = false })
                    voices.forEach { v ->
                        DropdownMenuItem(
                            text = { Text(v.label + if (v.offline) "" else " ☁") },
                            onClick = { vm.update { it.copy(androidVoice = v.id) }; voiceMenu = false },
                        )
                    }
                    if (voices.isEmpty()) DropdownMenuItem(text = { Text(stringResource(R.string.no_voices)) }, onClick = { voiceMenu = false })
                }
            }
        }
        SliderRow(stringResource(R.string.speech_rate), s.speechRate, 0.5f..2f, { "×%.1f".format(it) }) { v -> vm.update { it.copy(speechRate = v) } }
        if (s.ttsEngine == TtsEngine.ANDROID) {
            SliderRow(stringResource(R.string.speech_pitch), s.speechPitch, 0.5f..2f, { "×%.1f".format(it) }) { v -> vm.update { it.copy(speechPitch = v) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.testVoice(sample) }) { Text(stringResource(R.string.test_voice)) }
            OutlinedButton(onClick = vm::stopVoice) { Text(stringResource(R.string.stop_speaking)) }
        }
    }
}

@Composable
private fun MemorySection(vm: SettingsViewModel, s: AppSettings, onMemory: () -> Unit, onReminders: () -> Unit) {
    SectionCard(stringResource(R.string.section_memory)) {
        SwitchRow(stringResource(R.string.auto_memory), s.autoMemory, stringResource(R.string.auto_memory_hint)) { v -> vm.update { it.copy(autoMemory = v) } }
        SwitchRow(stringResource(R.string.auto_summaries), s.autoSummaries, stringResource(R.string.auto_summaries_hint)) { v -> vm.update { it.copy(autoSummaries = v) } }
        LinkRow(stringResource(R.string.open_memory), onMemory)
        LinkRow(stringResource(R.string.reminders), onReminders)
    }
}

@Composable
private fun NotificationsSection(vm: SettingsViewModel, s: AppSettings) {
    val p = LocalMiaPalette.current
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun ensurePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !NotificationHelper.canNotify(context)) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    SectionCard(stringResource(R.string.section_notifications)) {
        Text(stringResource(R.string.notifications_hint), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        SwitchRow(stringResource(R.string.morning_greeting), s.morningEnabled) { v -> if (v) ensurePermission(); vm.updateSchedule { it.copy(morningEnabled = v) } }
        if (s.morningEnabled) TimeRow(stringResource(R.string.time), s.morningMinutes) { m -> vm.updateSchedule { it.copy(morningMinutes = m) } }
        SwitchRow(stringResource(R.string.good_night), s.nightEnabled) { v -> if (v) ensurePermission(); vm.updateSchedule { it.copy(nightEnabled = v) } }
        if (s.nightEnabled) TimeRow(stringResource(R.string.time), s.nightMinutes) { m -> vm.updateSchedule { it.copy(nightMinutes = m) } }
        SwitchRow(stringResource(R.string.check_ins), s.checkInEnabled, stringResource(R.string.check_ins_hint)) { v -> if (v) ensurePermission(); vm.updateSchedule { it.copy(checkInEnabled = v) } }
        if (s.checkInEnabled) {
            ChoiceRow(
                stringResource(R.string.check_in_frequency),
                listOf(2, 4, 6, 8, 12).map { it to stringResource(R.string.every_hours, it) },
                s.checkInHours,
            ) { h -> vm.updateSchedule { it.copy(checkInHours = h) } }
            TimeRow(stringResource(R.string.quiet_start), s.quietStartMinutes) { m -> vm.updateSchedule { it.copy(quietStartMinutes = m) } }
            TimeRow(stringResource(R.string.quiet_end), s.quietEndMinutes) { m -> vm.updateSchedule { it.copy(quietEndMinutes = m) } }
        }
        SwitchRow(stringResource(R.string.reminders_enabled), s.remindersEnabled, stringResource(R.string.reminders_enabled_hint)) { v -> if (v) ensurePermission(); vm.update { it.copy(remindersEnabled = v) } }
        if (!s.isConfigured) Text(stringResource(R.string.notifications_need_api), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection(vm: SettingsViewModel, s: AppSettings) {
    val p = LocalMiaPalette.current
    SectionCard(stringResource(R.string.section_appearance)) {
        Text(stringResource(R.string.theme), color = p.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ThemeChoice.PURPLE_NIGHT to R.string.theme_purple,
                ThemeChoice.PINK_NEON to R.string.theme_pink,
                ThemeChoice.MIDNIGHT to R.string.theme_midnight,
                ThemeChoice.AMOLED to R.string.theme_amoled,
            ).forEach { (choice, label) ->
                val tp = paletteFor(choice)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { vm.update { it.copy(theme = choice) } }) {
                    Box(
                        Modifier.size(48.dp)
                            .background(Brush.linearGradient(listOf(tp.backgroundTop, tp.accent)), CircleShape)
                            .border(if (s.theme == choice) 3.dp else 1.dp, if (s.theme == choice) p.accent else p.textSecondary.copy(alpha = 0.3f), CircleShape)
                    )
                    Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = p.textSecondary)
                }
            }
        }
        ChoiceRow(
            stringResource(R.string.language),
            listOf("uk" to "Українська", "en" to "English", "ru" to "Русский"),
            s.language,
        ) { vm.setLanguage(it) }
        AvatarModeRow()
        WallpaperRow()
    }
}

/** Live portrait or full-body live photo; applies in the app and on the live wallpaper. */
@Composable
private fun AvatarModeRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var current by remember { mutableStateOf(com.mia.ai.ui.avatar.SofiaAvatarSettings.mode(context)) }
    ChoiceRow(
        stringResource(R.string.avatar_mode_title),
        com.mia.ai.ui.avatar.SofiaAvatarMode.entries.map { it.id to stringResource(it.label) },
        current.id,
    ) { id ->
        current = com.mia.ai.ui.avatar.SofiaAvatarMode.fromId(id)
        com.mia.ai.ui.avatar.SofiaAvatarSettings.setMode(context, current)
    }
    Text(stringResource(R.string.avatar_mode_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
}

/** Sets Sofia as the live wallpaper of the home screen. */
@Composable
private fun WallpaperRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.wallpaper_title), color = p.textPrimary)
        OutlinedButton(onClick = { com.mia.ai.wallpaper.WallpaperSetup.open(context) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.wallpaper_button))
        }
        OutlinedButton(
            onClick = {
                context.startActivity(android.content.Intent(context, com.mia.ai.wallpaper.WallpaperSettingsActivity::class.java))
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.wp_settings_title)) }
        Text(stringResource(R.string.wallpaper_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PrivacySection(vm: SettingsViewModel, onBack: () -> Unit) {
    val p = LocalMiaPalette.current
    var confirm by remember { mutableStateOf<Int?>(null) }
    SectionCard(stringResource(R.string.section_privacy)) {
        Text(stringResource(R.string.privacy_text), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { confirm = 1 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.clear_history)) }
        OutlinedButton(onClick = { confirm = 2 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.clear_memory)) }
        Button(
            onClick = { confirm = 3 }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) { Text(stringResource(R.string.delete_all_data)) }
    }
    when (confirm) {
        1 -> ConfirmDialog(stringResource(R.string.clear_history), stringResource(R.string.clear_history_text), stringResource(R.string.clear), vm::clearHistory) { confirm = null }
        2 -> ConfirmDialog(stringResource(R.string.clear_memory), stringResource(R.string.clear_memory_text), stringResource(R.string.clear), vm::clearMemory) { confirm = null }
        3 -> ConfirmDialog(stringResource(R.string.delete_all_data), stringResource(R.string.delete_all_data_text), stringResource(R.string.delete), { vm.deleteAllData(onBack) }) { confirm = null }
    }
}

@Composable
private fun AboutSection() {
    val p = LocalMiaPalette.current
    SectionCard(stringResource(R.string.section_about)) {
        Text(stringResource(R.string.app_name) + " ${BuildConfig.VERSION_NAME}", color = p.textPrimary)
        Text(stringResource(R.string.ai_disclosure), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        CrashReportRow()
    }
}

/** Why the app last closed by itself, with a button to copy it (to send to the developer). */
@Composable
private fun CrashReportRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var report by remember { mutableStateOf(com.mia.ai.diag.CrashLog.report(context)) }
    val text = report ?: return
    Text(stringResource(R.string.crash_title), color = p.textPrimary)
    Text(text.take(700), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val cm = context.getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Sofia crash", text))
        }) { Text(stringResource(R.string.crash_copy)) }
        TextButton(onClick = { com.mia.ai.diag.CrashLog.clear(context); report = com.mia.ai.diag.CrashLog.report(context) }) {
            Text(stringResource(R.string.crash_clear))
        }
    }
}

/** Status of Sofia's optional phone control (accessibility service) and a button to turn it on. */
@Composable
private fun PhoneControlRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var enabled by remember { mutableStateOf(com.mia.ai.phone.SofiaAccessibilityService.isEnabled) }
    var stopped by remember { mutableStateOf(!enabled && com.mia.ai.phone.SofiaAccessibilityService.enabledInSettings(context)) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                enabled = com.mia.ai.phone.SofiaAccessibilityService.isEnabled
                stopped = !enabled && com.mia.ai.phone.SofiaAccessibilityService.enabledInSettings(context)
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.phone_control), color = p.textPrimary)
        Text(
            stringResource(when { enabled -> R.string.phone_control_on; stopped -> R.string.phone_control_stopped; else -> R.string.phone_control_off }),
            color = if (enabled) p.online else if (stopped) MaterialTheme.colorScheme.error else p.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!enabled) {
            OutlinedButton(onClick = { com.mia.ai.phone.PhoneActions.openAccessibilitySettings(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.phone_control_button))
            }
        }
        Text(stringResource(R.string.phone_control_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

/** Sofia always on: her floating face over every app (shown by phone control). */
@Composable
private fun BubbleRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var on by remember { mutableStateOf(com.mia.ai.overlay.BubblePrefs.enabled(context)) }
    val control = com.mia.ai.phone.SofiaAccessibilityService.isEnabled
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SwitchRow(stringResource(R.string.bubble_title), on, stringResource(R.string.bubble_hint)) { v ->
            on = v
            com.mia.ai.overlay.BubblePrefs.setEnabled(context, v)
            if (v && !control) com.mia.ai.phone.PhoneActions.openAccessibilitySettings(context)
        }
        if (on && !control) Text(stringResource(R.string.bubble_needs_control), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

/** Hearing check: shows what the wake word listener heard last and whether it answered, live. */
@Composable
private fun HearingCheckRow() {
    val p = LocalMiaPalette.current
    val heard by com.mia.ai.assistant.WakeWordService.heard.collectAsStateWithLifecycle()
    Text(stringResource(R.string.hearing_check), color = p.textPrimary)
    Text(stringResource(R.string.hearing_check_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
    val h = heard
    if (h == null) {
        Text(stringResource(R.string.hearing_nothing), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text("«${h.text}»", color = p.textPrimary, style = MaterialTheme.typography.titleMedium)
    val verdict = when (h.outcome) {
        com.mia.ai.assistant.WakeWordService.Heard.Outcome.HEARD -> stringResource(R.string.hearing_ok)
        com.mia.ai.assistant.WakeWordService.Heard.Outcome.OTHER_VOICE -> stringResource(R.string.hearing_other_voice)
        com.mia.ai.assistant.WakeWordService.Heard.Outcome.ASLEEP -> stringResource(R.string.hearing_asleep)
        com.mia.ai.assistant.WakeWordService.Heard.Outcome.NO_NAME -> stringResource(R.string.hearing_no_name)
    }
    val voice = if (h.similarity != null && h.threshold != null)
        " " + stringResource(R.string.hearing_voice, (h.similarity * 100).toInt(), (h.threshold * 100).toInt()) else ""
    Text(
        verdict + voice,
        color = if (h.outcome == com.mia.ai.assistant.WakeWordService.Heard.Outcome.HEARD) p.online else if (h.outcome == com.mia.ai.assistant.WakeWordService.Heard.Outcome.NO_NAME) p.textSecondary else MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** Courier work in Glovo / Bolt: read new orders aloud, the voice commands, forget taught buttons. */
@Composable
private fun CourierRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var announce by remember { mutableStateOf(com.mia.ai.courier.CourierControl.announceOrders(context)) }
    var learned by remember { mutableStateOf(com.mia.ai.courier.CourierControl.learnedCount(context)) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.courier_section), color = p.textPrimary)
        SwitchRow(stringResource(R.string.courier_announce), announce, stringResource(R.string.courier_announce_hint)) { v ->
            announce = v
            com.mia.ai.courier.CourierControl.setAnnounceOrders(context, v)
        }
        Text(stringResource(R.string.courier_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        if (learned > 0) {
            Text(stringResource(R.string.courier_learned, learned), color = p.textSecondary, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { com.mia.ai.courier.CourierControl.forgetLearned(context); learned = 0 }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.courier_forget))
            }
        }
    }
}

/** Notification access for reading and answering messages, and "read new messages aloud". */
@Composable
private fun MessagesRow() {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val skills = remember { (context.applicationContext as com.mia.ai.MiaApp).container.skills }
    var enabled by remember { mutableStateOf(com.mia.ai.skills.SofiaNotificationListener.isEnabled(context)) }
    var announce by remember { mutableStateOf(skills.announceMessages) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) enabled = com.mia.ai.skills.SofiaNotificationListener.isEnabled(context)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.messages_access), color = p.textPrimary)
        Text(
            stringResource(if (enabled) R.string.messages_access_on else R.string.messages_access_off),
            color = if (enabled) p.online else p.textSecondary, style = MaterialTheme.typography.bodyMedium,
        )
        if (!enabled) {
            OutlinedButton(onClick = { com.mia.ai.skills.SofiaNotificationListener.openSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.messages_access_button))
            }
        }
        Text(stringResource(R.string.messages_access_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        if (enabled) {
            SwitchRow(stringResource(R.string.announce_messages), announce, stringResource(R.string.announce_messages_hint)) { v ->
                announce = v
                skills.announceMessages = v
            }
        }
    }
}

/** "Only my voice": record the owner's voiceprint for the wake word, or forget it. */
@Composable
private fun MyVoiceRows(vm: SettingsViewModel) {
    val p = LocalMiaPalette.current
    val st by vm.enroll.collectAsStateWithLifecycle()
    Text(stringResource(R.string.my_voice), color = p.textPrimary)
    Text(
        when (val e = st) {
            is VoiceEnrollState.Idle -> stringResource(if (e.saved) R.string.my_voice_on else R.string.my_voice_hint)
            is VoiceEnrollState.Downloading -> stringResource(R.string.wake_downloading, (e.progress * 100).toInt())
            is VoiceEnrollState.Recording -> stringResource(R.string.my_voice_say, com.mia.ai.assistant.Voiceprint.SAMPLES - e.done)
            VoiceEnrollState.Failed -> stringResource(R.string.my_voice_failed)
        },
        color = when (st) {
            is VoiceEnrollState.Recording -> p.accentSoft
            VoiceEnrollState.Failed -> MaterialTheme.colorScheme.error
            else -> p.textSecondary
        },
        style = if (st is VoiceEnrollState.Recording) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (val e = st) {
            is VoiceEnrollState.Recording -> OutlinedButton(onClick = vm::cancelRecording) { Text(stringResource(R.string.cancel)) }
            is VoiceEnrollState.Downloading -> {}
            else -> {
                OutlinedButton(onClick = vm::recordMyVoice) { Text(stringResource(if (e is VoiceEnrollState.Idle && e.saved) R.string.my_voice_again else R.string.my_voice_record)) }
                if (e is VoiceEnrollState.Idle && e.saved) TextButton(onClick = vm::forgetMyVoice) { Text(stringResource(R.string.my_voice_forget)) }
            }
        }
    }
}

/** Wake word "Софіє", default assistant, and permissions for calls. */
@Composable
private fun AssistantRows(vm: SettingsViewModel, s: AppSettings) {
    val p = LocalMiaPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val download by vm.wakeDownload.collectAsStateWithLifecycle()
    fun granted(perm: String) = androidx.core.content.ContextCompat.checkSelfPermission(context, perm) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    var callsAllowed by remember { mutableStateOf(granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.SEND_SMS)) }
    val callPerms = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { res ->
        callsAllowed = res.values.all { it } || (granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.SEND_SMS))
    }
    var pendingWake by remember { mutableStateOf(false) }
    val micPerm = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && pendingWake) vm.setWakeWord(true)
        pendingWake = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SwitchRow(stringResource(R.string.wake_word), s.wakeWord, stringResource(R.string.wake_word_hint)) { on ->
            if (on && !granted(Manifest.permission.RECORD_AUDIO)) { pendingWake = true; micPerm.launch(Manifest.permission.RECORD_AUDIO) }
            else vm.setWakeWord(on)
        }
        download?.let { d ->
            if (d < 0f) Text(stringResource(R.string.wake_download_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            else Text(stringResource(R.string.wake_downloading, (d * 100).toInt()), color = p.accentSoft, style = MaterialTheme.typography.bodySmall)
        }
        if (s.wakeWord) MyVoiceRows(vm)
        if (s.wakeWord) HearingCheckRow()

        Text(stringResource(R.string.assistant_default), color = p.textPrimary)
        Text(stringResource(R.string.assistant_default_hint), color = p.textSecondary, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = {
            val intents = listOf(
                android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS),
                android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            )
            intents.firstOrNull { runCatching { context.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.assistant_default_button)) }

        Text(stringResource(R.string.calls_permission), color = p.textPrimary)
        Text(
            stringResource(if (callsAllowed) R.string.calls_permission_on else R.string.calls_permission_off),
            color = if (callsAllowed) p.online else p.textSecondary, style = MaterialTheme.typography.bodySmall,
        )
        if (!callsAllowed) OutlinedButton(
            onClick = { callPerms.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.calls_permission_button)) }
    }
}
