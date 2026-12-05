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

sealed interface VoiceEnrollState {
    data class Idle(val saved: Boolean) : VoiceEnrollState
    data class Downloading(val progress: Float) : VoiceEnrollState
    data class Recording(val done: Int) : VoiceEnrollState
    data object Failed : VoiceEnrollState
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

    /** "Only my voice": null = idle, 0..1 = downloading the speaker model, else [VoiceEnrollState]. */
    private val _enroll = MutableStateFlow<VoiceEnrollState>(VoiceEnrollState.Idle(com.mia.ai.assistant.Voiceprint.exists(c.appContext)))
    val enroll: StateFlow<VoiceEnrollState> = _enroll.asStateFlow()
    private var enroller: com.mia.ai.assistant.VoiceEnroller? = null

    /** Records the owner saying "Соню" a few times; afterwards the wake word answers only to their voice. */
    fun recordMyVoice() {
        val ctx = c.appContext
        if (_enroll.value is VoiceEnrollState.Recording || _enroll.value is VoiceEnrollState.Downloading) return
        viewModelScope.launch {
            if (!com.mia.ai.assistant.Voiceprint.isSpkReady(ctx)) {
                _enroll.value = VoiceEnrollState.Downloading(0f)
                val ok = runCatching {
                    com.mia.ai.assistant.Voiceprint.downloadSpk(ctx, c.httpClient) { _enroll.value = VoiceEnrollState.Downloading(it) }
                }.isSuccess
                if (!ok) { _enroll.value = VoiceEnrollState.Failed; return@launch }
            }
            // One microphone: the wake word listener rests while the voice is recorded.
            com.mia.ai.assistant.WakeWordService.stop(ctx)
            // Wait until the listener has really released the microphone.
            var waited = 0
            while (com.mia.ai.assistant.WakeWordService.running && waited < 3000) { kotlinx.coroutines.delay(100); waited += 100 }
            kotlinx.coroutines.delay(300)
            _enroll.value = VoiceEnrollState.Recording(0)
            val e = com.mia.ai.assistant.VoiceEnroller(ctx,
                onProgress = { n -> _enroll.value = VoiceEnrollState.Recording(n) },
                onDone = { ok -> finishEnroll(if (ok) VoiceEnrollState.Idle(true) else VoiceEnrollState.Failed) },
            )
            enroller = e
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { e.start() }
        }
    }

    fun cancelRecording() {
        enroller?.cancel()
        finishEnroll(VoiceEnrollState.Idle(com.mia.ai.assistant.Voiceprint.exists(c.appContext)))
    }

    fun forgetMyVoice() {
        com.mia.ai.assistant.Voiceprint.clear(c.appContext)
        finishEnroll(VoiceEnrollState.Idle(false))
    }

    private fun finishEnroll(state: VoiceEnrollState) {
        enroller = null
        _enroll.value = state
        val ctx = c.appContext
        viewModelScope.launch {
            // Restart the listener so it picks up the new voiceprint.
            com.mia.ai.assistant.WakeWordService.stop(ctx)
            if (c.settings.current().wakeWord) {
                kotlinx.coroutines.delay(300)
                com.mia.ai.assistant.WakeWordService.start(ctx)
            }
        }
    }

    override fun onCleared() {
        if (enroller != null) cancelRecording()
        super.onCleared()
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
