package com.mia.ai.ui.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.ai.BrainEvent
import com.mia.ai.ai.LlmException
import com.mia.ai.ai.Mood
import com.mia.ai.data.db.Sources
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.data.settings.VoiceEngine
import com.mia.ai.voice.live.LiveError
import com.mia.ai.voice.live.LiveErrorKind
import com.mia.ai.voice.live.LiveState
import com.mia.ai.voice.live.LiveStatus
import com.mia.ai.voice.live.LiveVoiceController
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import com.mia.ai.voice.ListenState
import com.mia.ai.voice.SpeechInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VoicePhase { IDLE, LISTENING, THINKING, SPEAKING }

/** Which engine the voice screen is using right now. */
enum class VoiceMode { LIVE, CLASSIC }

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val heard: String = "",
    val reply: String = "",
    val handsFree: Boolean = true,
    val error: LlmException? = null,
    /** Live voice failed and the screen switched to the Android backup mode; shows why. */
    val fallbackReason: LiveError? = null,
)

class VoiceViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val mood: StateFlow<Mood> = c.brain.mood
    val live = c.live
    val liveState: StateFlow<LiveState> = live.state

    private val _mode = MutableStateFlow(VoiceMode.LIVE)
    val mode: StateFlow<VoiceMode> = _mode.asStateFlow()

    /** Sofia is talking (live call or backup TTS). */
    val speaking: StateFlow<Boolean> = combine(c.tts.speaking, live.speaking) { a, b -> a || b }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Mouth state from the real speech audio, read by the 3D avatar every frame. */
    val lipSync: () -> com.mia.ai.voice.LipFrame = {
        if (_mode.value == VoiceMode.LIVE) live.lipFrame() else c.tts.lipFrame()
    }

    private val _ui = MutableStateFlow(VoiceUiState())
    val ui: StateFlow<VoiceUiState> = _ui.asStateFlow()

    private val speech = SpeechInput(c.appContext) { text -> onHeard(text) }
    val listen: StateFlow<ListenState> = speech.state
    val speechAvailable get() = speech.isAvailable

    private var turn: Job? = null
    private var active = true

    init {
        viewModelScope.launch {
            val s = c.settings.settings.first()
            _mode.value = if (s.voiceEngine == VoiceEngine.LIVE) VoiceMode.LIVE else VoiceMode.CLASSIC
        }
        // Live voice failed to start: switch to the Android backup mode and keep talking.
        viewModelScope.launch {
            live.state.collect { st ->
                val err = st.error
                if (st.status == LiveStatus.FAILED && err != null && _mode.value == VoiceMode.LIVE) {
                    live.clearError()
                    _mode.value = VoiceMode.CLASSIC
                    _ui.update { it.copy(fallbackReason = err) }
                    if (err.kind != LiveErrorKind.MIC && err.kind != LiveErrorKind.NOT_CONFIGURED && speech.isAvailable && active) startListening()
                }
            }
        }
        // When Sofia finishes speaking, continue the conversation hands-free.
        viewModelScope.launch {
            c.tts.speaking.drop(1).collect { isSpeaking ->
                if (isSpeaking) _ui.update { it.copy(phase = VoicePhase.SPEAKING) }
                else if (_ui.value.phase == VoicePhase.SPEAKING) {
                    _ui.update { it.copy(phase = VoicePhase.IDLE) }
                    if (_ui.value.handsFree && active) { delay(350); startListening() }
                }
            }
        }
        viewModelScope.launch {
            speech.state.collect { s ->
                if (s.listening) _ui.update { it.copy(phase = VoicePhase.LISTENING, heard = s.partial.ifEmpty { it.heard }) }
                else if (_ui.value.phase == VoicePhase.LISTENING) _ui.update { it.copy(phase = VoicePhase.IDLE) }
            }
        }
    }

    fun startListening() {
        if (!active) return
        c.tts.stop()
        turn?.cancel()
        _ui.update { it.copy(heard = "", error = null) }
        speech.start(SpeechInput.languageTag(settings.value.language))
    }

    fun stopListening() = speech.stop()

    /** Starts the live call (the screen has already got the microphone permission). */
    fun startLive() {
        if (!active) return
        c.tts.stop()
        speech.cancel()
        _ui.update { it.copy(fallbackReason = null) }
        live.start()
    }

    /** Wake word model download from the voice screen tip: null = idle, 0..1 = downloading, -1 = failed. */
    private val _wakeDownload = MutableStateFlow<Float?>(null)
    val wakeDownload: StateFlow<Float?> = _wakeDownload.asStateFlow()

    /** Turns on "Софіє" / "Соню" (downloads the offline model the first time). */
    fun enableWakeWord() {
        val ctx = c.appContext
        if (_wakeDownload.value?.let { it >= 0f } == true) return
        viewModelScope.launch {
            if (!com.mia.ai.assistant.WakeModel.isReady(ctx)) {
                _wakeDownload.value = 0f
                val ok = runCatching { com.mia.ai.assistant.WakeModel.download(ctx, c.httpClient) { _wakeDownload.value = it } }.isSuccess
                if (!ok) { _wakeDownload.value = -1f; return@launch }
            }
            _wakeDownload.value = null
            c.settings.update { it.copy(wakeWord = true) }
            com.mia.ai.assistant.WakeWordService.start(ctx)
            com.mia.ai.assistant.WakeWordService.askBatteryExemption(ctx)
        }
    }

    fun endLive() = live.stop()

    fun toggleMute() = live.setMuted(!live.state.value.muted)

    /** Back from the backup mode to live voice. */
    fun useLive() {
        speech.cancel()
        c.tts.stop()
        _ui.update { it.copy(phase = VoicePhase.IDLE, fallbackReason = null) }
        _mode.value = VoiceMode.LIVE
    }

    fun useClassic() {
        live.stop()
        _mode.value = VoiceMode.CLASSIC
    }

    fun dismissFallbackNotice() = _ui.update { it.copy(fallbackReason = null) }

    /** Interrupts Sofia's speech (and stops the hands-free loop until the mic is tapped again). */
    fun interrupt() {
        if (_mode.value == VoiceMode.LIVE) { live.interrupt(); return }
        _ui.update { it.copy(phase = VoicePhase.IDLE) }
        c.tts.stop()
        turn?.cancel()
    }

    fun toggleHandsFree() = _ui.update { it.copy(handsFree = !it.handsFree) }
    fun clearListenError() = speech.clearError()

    private fun onHeard(text: String) {
        _ui.update { it.copy(heard = text, reply = "", phase = VoicePhase.THINKING) }
        turn = viewModelScope.launch {
            val id = c.chat.activeConversationId()
            c.brain.send(id, text, Sources.VOICE).collect { e ->
                when (e) {
                    BrainEvent.Thinking -> _ui.update { it.copy(phase = VoicePhase.THINKING) }
                    is BrainEvent.Streaming -> _ui.update { it.copy(reply = e.text) }
                    is BrainEvent.Done -> {
                        c.status.markOnline()
                        _ui.update { it.copy(reply = e.text, phase = VoicePhase.SPEAKING) }
                        c.tts.speak(e.text, e.messageId)
                    }
                    is BrainEvent.Failed -> _ui.update { it.copy(error = e.error, phase = VoicePhase.IDLE) }
                }
            }
        }
    }

    /** Called when the screen goes to background: never keep the microphone open. */
    fun onPause() {
        active = false
        speech.cancel()
        c.tts.stop()
        // A live call keeps going in the background (with a notification) so Sofia can open/close apps.
    }

    fun onResume() { active = true }

    override fun onCleared() {
        speech.destroy()
        c.tts.stop()
        super.onCleared()
    }
}
