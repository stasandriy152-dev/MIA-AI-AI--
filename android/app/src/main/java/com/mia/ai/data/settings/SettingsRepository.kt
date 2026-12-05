package com.mia.ai.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "mia_settings")

class SettingsRepository(private val context: Context, private val secureStore: SecureStore) {

    private object K {
        val apiMode = stringPreferencesKey("api_mode")
        val baseUrl = stringPreferencesKey("base_url")
        val model = stringPreferencesKey("model")
        val temperature = floatPreferencesKey("temperature")
        val userName = stringPreferencesKey("user_name")
        val language = stringPreferencesKey("language")
        val flirt = intPreferencesKey("flirt")
        val humor = intPreferencesKey("humor")
        val jealousy = booleanPreferencesKey("jealousy")
        val length = intPreferencesKey("length")
        val petName = stringPreferencesKey("pet_name")
        val persona = stringPreferencesKey("persona")
        val autoSpeak = booleanPreferencesKey("auto_speak")
        val ttsEngine = stringPreferencesKey("tts_engine")
        val androidVoice = stringPreferencesKey("android_voice")
        val cloudVoice = stringPreferencesKey("cloud_voice")
        val rate = floatPreferencesKey("speech_rate")
        val pitch = floatPreferencesKey("speech_pitch")
        val voiceAutoSend = booleanPreferencesKey("voice_auto_send")
        val voiceEngine = stringPreferencesKey("voice_engine")
        val liveVoice = stringPreferencesKey("live_voice")
        val liveProvider = stringPreferencesKey("live_provider")
        val wakeWord = booleanPreferencesKey("wake_word")
        val geminiVoice = stringPreferencesKey("gemini_voice")
        val liveEconomy = booleanPreferencesKey("live_economy")
        val autoMemory = booleanPreferencesKey("auto_memory")
        val autoSummaries = booleanPreferencesKey("auto_summaries")
        val morning = booleanPreferencesKey("morning")
        val morningMin = intPreferencesKey("morning_min")
        val night = booleanPreferencesKey("night")
        val nightMin = intPreferencesKey("night_min")
        val checkIn = booleanPreferencesKey("check_in")
        val checkInHours = intPreferencesKey("check_in_hours")
        val quietStart = intPreferencesKey("quiet_start")
        val quietEnd = intPreferencesKey("quiet_end")
        val reminders = booleanPreferencesKey("reminders")
        val theme = stringPreferencesKey("theme")
    }

    private val tokenVersion = MutableStateFlow(0)

    val settings: Flow<AppSettings> = combine(context.dataStore.data, tokenVersion) { p, _ ->
        val d = AppSettings()
        AppSettings(
            apiMode = enumOr(p[K.apiMode], d.apiMode),
            baseUrl = p[K.baseUrl] ?: d.baseUrl,
            model = p[K.model] ?: d.model,
            temperature = p[K.temperature] ?: d.temperature,
            hasAccessToken = secureStore.get(SecureStore.ACCESS_TOKEN).isNotEmpty(),
            userName = p[K.userName] ?: d.userName,
            language = p[K.language] ?: d.language,
            flirtLevel = p[K.flirt] ?: d.flirtLevel,
            humorLevel = p[K.humor] ?: d.humorLevel,
            jealousy = p[K.jealousy] ?: d.jealousy,
            responseLength = p[K.length] ?: d.responseLength,
            petName = p[K.petName] ?: d.petName,
            customPersona = p[K.persona] ?: d.customPersona,
            autoSpeak = p[K.autoSpeak] ?: d.autoSpeak,
            ttsEngine = enumOr(p[K.ttsEngine], d.ttsEngine),
            androidVoice = p[K.androidVoice] ?: d.androidVoice,
            cloudVoice = p[K.cloudVoice] ?: d.cloudVoice,
            speechRate = p[K.rate] ?: d.speechRate,
            speechPitch = p[K.pitch] ?: d.speechPitch,
            voiceAutoSend = p[K.voiceAutoSend] ?: d.voiceAutoSend,
            voiceEngine = enumOr(p[K.voiceEngine], d.voiceEngine),
            liveVoice = p[K.liveVoice] ?: d.liveVoice,
            liveProvider = enumOr(p[K.liveProvider], d.liveProvider),
            wakeWord = p[K.wakeWord] ?: d.wakeWord,
            geminiVoice = p[K.geminiVoice] ?: d.geminiVoice,
            liveEconomy = p[K.liveEconomy] ?: d.liveEconomy,
            autoMemory = p[K.autoMemory] ?: d.autoMemory,
            autoSummaries = p[K.autoSummaries] ?: d.autoSummaries,
            morningEnabled = p[K.morning] ?: d.morningEnabled,
            morningMinutes = p[K.morningMin] ?: d.morningMinutes,
            nightEnabled = p[K.night] ?: d.nightEnabled,
            nightMinutes = p[K.nightMin] ?: d.nightMinutes,
            checkInEnabled = p[K.checkIn] ?: d.checkInEnabled,
            checkInHours = p[K.checkInHours] ?: d.checkInHours,
            quietStartMinutes = p[K.quietStart] ?: d.quietStartMinutes,
            quietEndMinutes = p[K.quietEnd] ?: d.quietEndMinutes,
            remindersEnabled = p[K.reminders] ?: d.remindersEnabled,
            theme = enumOr(p[K.theme], d.theme),
        )
    }.flowOn(Dispatchers.IO) // token decryption must not run on the main thread

    suspend fun current(): AppSettings = settings.first()

    fun accessToken(): String = secureStore.get(SecureStore.ACCESS_TOKEN)

    suspend fun setAccessToken(token: String) {
        withContext(Dispatchers.IO) { secureStore.put(SecureStore.ACCESS_TOKEN, token.trim()) }
        tokenVersion.value++
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val old = current()
        val n = transform(old)
        context.dataStore.edit { p -> write(p, n) }
    }

    private fun write(p: MutablePreferences, s: AppSettings) {
        p[K.apiMode] = s.apiMode.name
        p[K.baseUrl] = s.baseUrl.trim()
        p[K.model] = s.model.trim()
        p[K.temperature] = s.temperature
        p[K.userName] = s.userName.trim()
        p[K.language] = s.language
        p[K.flirt] = s.flirtLevel
        p[K.humor] = s.humorLevel
        p[K.jealousy] = s.jealousy
        p[K.length] = s.responseLength
        p[K.petName] = s.petName.trim()
        p[K.persona] = s.customPersona
        p[K.autoSpeak] = s.autoSpeak
        p[K.ttsEngine] = s.ttsEngine.name
        p[K.androidVoice] = s.androidVoice
        p[K.cloudVoice] = s.cloudVoice
        p[K.rate] = s.speechRate
        p[K.pitch] = s.speechPitch
        p[K.voiceAutoSend] = s.voiceAutoSend
        p[K.voiceEngine] = s.voiceEngine.name
        p[K.liveVoice] = s.liveVoice
        p[K.liveProvider] = s.liveProvider.name
        p[K.wakeWord] = s.wakeWord
        p[K.geminiVoice] = s.geminiVoice
        p[K.liveEconomy] = s.liveEconomy
        p[K.autoMemory] = s.autoMemory
        p[K.autoSummaries] = s.autoSummaries
        p[K.morning] = s.morningEnabled
        p[K.morningMin] = s.morningMinutes
        p[K.night] = s.nightEnabled
        p[K.nightMin] = s.nightMinutes
        p[K.checkIn] = s.checkInEnabled
        p[K.checkInHours] = s.checkInHours
        p[K.quietStart] = s.quietStartMinutes
        p[K.quietEnd] = s.quietEndMinutes
        p[K.reminders] = s.remindersEnabled
        p[K.theme] = s.theme.name
    }

    suspend fun resetAll() {
        context.dataStore.edit { it.clear() }
        tokenVersion.value++
    }

    private inline fun <reified E : Enum<E>> enumOr(raw: String?, default: E): E =
        raw?.let { r -> enumValues<E>().firstOrNull { it.name == r } } ?: default
}
