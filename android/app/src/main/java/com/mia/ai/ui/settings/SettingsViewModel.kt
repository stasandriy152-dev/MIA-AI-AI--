package com.mia.ai.ui.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.ai.LlmException
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.voice.VoiceOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface TestResult {
    data object Testing : TestResult
    data class Ok(val models: List<String>) : TestResult
    data class Failed(val error: LlmException) : TestResult
}

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    /** null until settings are loaded from disk (so text fields start with real values). */
    val settings: StateFlow<AppSettings?> = c.settings.settings.map<AppSettings, AppSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _test = MutableStateFlow<TestResult?>(null)
    val test: StateFlow<TestResult?> = _test.asStateFlow()

    private val _voices = MutableStateFlow<List<VoiceOption>>(emptyList())
    val voices: StateFlow<List<VoiceOption>> = _voices.asStateFlow()

    /** Female Gemini Live voices: warm/soft first. */
    val geminiVoices = listOf("Sulafat", "Achernar", "Aoede", "Vindemiatrix", "Leda", "Despina", "Kore", "Zephyr", "Autonoe", "Laomedeia")

    val cloudVoices = listOf("marin", "cedar", "nova", "shimmer", "coral", "sage", "ballad", "alloy", "fable", "verse", "ash", "echo", "onyx")

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { c.settings.update(transform) }
    }

    /** Updates notification-related settings and reschedules Sofia's initiatives. */
    fun updateSchedule(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            c.settings.update(transform)
            c.scheduler.applySettings(c.settings.current(), reset = true)
        }
    }

    fun saveConnection(transform: (AppSettings) -> AppSettings, token: String?) {
        viewModelScope.launch {
            c.settings.update(transform)
            if (token != null) c.settings.setAccessToken(token)
            c.scheduler.applySettings(c.settings.current(), reset = true)
            testConnection()
        }
    }

    fun testConnection() {
        viewModelScope.launch {
            _test.value = TestResult.Testing
            _test.value = try {
                val models = c.llm.listModels()
                c.status.markOnline()
                TestResult.Ok(models)
            } catch (e: LlmException) {
                c.status.refresh()
                TestResult.Failed(e)
            } catch (e: Exception) {
                TestResult.Failed(LlmException(com.mia.ai.ai.ErrorKind.OTHER, e.message ?: "Error"))
            }
        }
    }

    /** Wake word model download: null = idle, 0..1 = downloading, -1 = failed. */
    private val _wakeDownload = MutableStateFlow<Float?>(null)
    val wakeDownload: StateFlow<Float?> = _wakeDownload.asStateFlow()

    /** Turns the "Софіє" wake word on (downloading the offline model the first time) or off. */
    fun setWakeWord(on: Boolean) {
        val ctx = c.appContext
        if (!on) {
            com.mia.ai.assistant.WakeWordService.stop(ctx)
            update { it.copy(wakeWord = false) }
            return
        }
        viewModelScope.launch {
            if (!com.mia.ai.assistant.WakeModel.isReady(ctx)) {
                _wakeDownload.value = 0f
                val ok = runCatching {
                    com.mia.ai.assistant.WakeModel.download(ctx, c.httpClient) { _wakeDownload.value = it }
                }.isSuccess
                if (!ok) { _wakeDownload.value = -1f; return@launch }
            }
            _wakeDownload.value = null
            c.settings.update { it.copy(wakeWord = true) }
            com.mia.ai.assistant.WakeWordService.start(ctx)
            com.mia.ai.assistant.WakeWordService.askBatteryExemption(ctx)
        }
    }

    fun loadVoices(language: String) {
        c.tts.androidVoices(language) { _voices.value = it }
    }

    fun testVoice(sample: String) = c.tts.speak(sample)
    fun stopVoice() = c.tts.stop()

    fun setLanguage(code: String) {
        viewModelScope.launch {
            c.settings.update { it.copy(language = code) }
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
        }
    }

    fun clearHistory() { viewModelScope.launch { c.chat.deleteAllConversations() } }

    fun clearMemory() {
        viewModelScope.launch {
            c.memory.clear()
            c.chat.clearAllSummaries()
        }
    }

    fun deleteAllData(onDone: () -> Unit) {
        viewModelScope.launch {
            c.deleteAllData()
            c.status.refresh()
            onDone()
        }
    }
}
