package com.mia.ai.ui.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.ai.BrainEvent
import com.mia.ai.ai.LlmException
import com.mia.ai.ai.Mood
import com.mia.ai.data.db.Sources
import com.mia.ai.data.settings.AppSettings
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

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val heard: String = "",
    val reply: String = "",
    val handsFree: Boolean = true,
    val error: LlmException? = null,
)

class VoiceViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val mood: StateFlow<Mood> = c.brain.mood
    val speaking: StateFlow<Boolean> = c.tts.speaking

    /** Mouth state from the real speech audio, read by the 3D avatar every frame. */
    val lipSync: () -> com.mia.ai.voice.LipFrame = c.tts::lipFrame

    private val _ui = MutableStateFlow(VoiceUiState())
    val ui: StateFlow<VoiceUiState> = _ui.asStateFlow()

    private val speech = SpeechInput(c.appContext) { text -> onHeard(text) }
    val listen: StateFlow<ListenState> = speech.state
    val speechAvailable get() = speech.isAvailable

    private var turn: Job? = null
    private var active = true

    init {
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

    /** Interrupts Sofia's speech (and stops the hands-free loop until the mic is tapped again). */
    fun interrupt() {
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
    }

    fun onResume() { active = true }

    override fun onCleared() {
        speech.destroy()
        c.tts.stop()
        super.onCleared()
    }
}
