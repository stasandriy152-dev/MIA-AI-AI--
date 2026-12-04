package com.mia.ai.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.ai.BrainEvent
import com.mia.ai.ai.ErrorKind
import com.mia.ai.ai.LlmException
import com.mia.ai.ai.Mood
import com.mia.ai.data.db.MessageEntity
import com.mia.ai.data.db.Sources
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.ui.common.ConnectionStatus
import com.mia.ai.voice.ListenState
import com.mia.ai.voice.SpeechInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val input: String = "",
    val thinking: Boolean = false,
    val streaming: String? = null,
    val generating: Boolean = false,
    val error: LlmException? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val c: AppContainer, requestedId: Long?) : ViewModel() {

    private val conversationId = MutableStateFlow<Long?>(null)

    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val messages: StateFlow<List<MessageEntity>> = conversationId.filterNotNull()
        .flatMapLatest { c.chat.observeMessages(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val mood: StateFlow<Mood> = c.brain.mood
    val status: StateFlow<ConnectionStatus> = c.status.status
    val speakingMessageId: StateFlow<Long?> = c.tts.speakingMessageId
    val ttsErrors: SharedFlow<String> = c.tts.errors

    private val _ui = MutableStateFlow(ChatUiState())
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    private val speech = SpeechInput(c.appContext) { text -> onVoiceResult(text) }
    val listen: StateFlow<ListenState> = speech.state
    val speechAvailable: Boolean get() = speech.isAvailable

    private var job: Job? = null

    init {
        viewModelScope.launch {
            conversationId.value = requestedId ?: c.chat.activeConversationId()
            if (c.status.status.value != ConnectionStatus.ONLINE) c.status.refresh()
        }
    }

    fun onInput(text: String) = _ui.update { it.copy(input = text) }

    fun send(source: String = Sources.CHAT) {
        val text = _ui.value.input.trim()
        val id = conversationId.value ?: return
        if (text.isEmpty() || _ui.value.generating) return
        c.tts.stop()
        _ui.update { it.copy(input = "", error = null, generating = true, thinking = true) }
        launchTurn { c.brain.send(id, text, source) }
    }

    fun retry() {
        val id = conversationId.value ?: return
        if (_ui.value.generating) return
        _ui.update { it.copy(error = null, generating = true, thinking = true) }
        launchTurn { c.brain.reply(id) }
    }

    private fun launchTurn(block: () -> kotlinx.coroutines.flow.Flow<BrainEvent>) {
        job = viewModelScope.launch {
            block().collect { e ->
                when (e) {
                    BrainEvent.Thinking -> _ui.update { it.copy(thinking = true) }
                    is BrainEvent.Streaming -> _ui.update { it.copy(thinking = false, streaming = e.text) }
                    is BrainEvent.Done -> {
                        _ui.update { it.copy(thinking = false, streaming = null, generating = false) }
                        c.status.markOnline()
                        if (settings.value.autoSpeak) c.tts.speak(e.text, e.messageId)
                    }
                    is BrainEvent.Failed -> {
                        _ui.update { it.copy(thinking = false, streaming = null, generating = false, error = e.error) }
                        if (e.error.kind == ErrorKind.NETWORK) c.status.markOffline()
                    }
                }
            }
        }.also { j ->
            j.invokeOnCompletion { _ui.update { it.copy(thinking = false, streaming = null, generating = false) } }
        }
    }

    fun stopGeneration() { job?.cancel() }

    fun dismissError() = _ui.update { it.copy(error = null) }

    fun newConversation() {
        if (_ui.value.generating) return
        viewModelScope.launch {
            c.tts.stop()
            conversationId.value = c.brain.startNewConversation()
            _ui.update { ChatUiState() }
        }
    }

    fun toggleAutoSpeak() {
        viewModelScope.launch {
            val now = !settings.value.autoSpeak
            c.settings.update { it.copy(autoSpeak = now) }
            if (!now) c.tts.stop()
        }
    }

    fun speak(message: MessageEntity) {
        if (speakingMessageId.value == message.id) c.tts.stop() else c.tts.speak(message.content, message.id)
    }

    fun stopSpeaking() = c.tts.stop()

    fun deleteMessage(id: Long) { viewModelScope.launch { c.chat.deleteMessage(id) } }

    // --- voice input ---
    fun startListening() {
        c.tts.stop()
        speech.start(SpeechInput.languageTag(settings.value.language))
    }

    fun stopListening() = speech.stop()
    fun clearListenError() = speech.clearError()

    private fun onVoiceResult(text: String) {
        if (settings.value.voiceAutoSend) {
            _ui.update { it.copy(input = text) }
            send(Sources.VOICE)
        } else {
            _ui.update { it.copy(input = (it.input + " " + text).trim()) }
        }
    }

    override fun onCleared() {
        speech.destroy()
        super.onCleared()
    }
}
