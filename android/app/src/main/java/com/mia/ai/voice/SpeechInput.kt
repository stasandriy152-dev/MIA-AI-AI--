package com.mia.ai.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ListenError { NO_MATCH, NO_PERMISSION, NETWORK, BUSY, UNAVAILABLE, OTHER }

data class ListenState(
    val listening: Boolean = false,
    val partial: String = "",
    /** 0..1 microphone level for UI animation. */
    val level: Float = 0f,
    val error: ListenError? = null,
)

/**
 * Wraps Android [SpeechRecognizer]. The microphone is used only between [start] and the end of the
 * utterance, only after the user taps the mic button, and never in the background.
 * Must be created and used on the main thread.
 */
class SpeechInput(private val context: Context, private val onFinalResult: (String) -> Unit) {
    private var recognizer: SpeechRecognizer? = null
    private val _state = MutableStateFlow(ListenState())
    val state: StateFlow<ListenState> = _state.asStateFlow()

    val isAvailable: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(languageTag: String) {
        if (!isAvailable) { _state.value = ListenState(error = ListenError.UNAVAILABLE); return }
        cancel()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        _state.value = ListenState(listening = true)
        r.startListening(intent)
    }

    /** Stops listening and delivers what was recognized so far. */
    fun stop() { recognizer?.stopListening() }

    fun cancel() {
        recognizer?.let { it.cancel(); it.destroy() }
        recognizer = null
        _state.value = _state.value.copy(listening = false, level = 0f)
    }

    fun clearError() { _state.value = _state.value.copy(error = null) }

    fun destroy() = cancel()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            _state.value = _state.value.copy(level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { _state.value = _state.value.copy(level = 0f) }

        override fun onError(error: Int) {
            val e = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ListenError.NO_MATCH
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> ListenError.NO_PERMISSION
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> ListenError.NETWORK
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> ListenError.BUSY
                SpeechRecognizer.ERROR_CLIENT -> null // usually caused by our own cancel()
                else -> ListenError.OTHER
            }
            recognizer?.destroy()
            recognizer = null
            _state.value = ListenState(error = e)
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            recognizer?.destroy()
            recognizer = null
            _state.value = ListenState()
            if (text.isNotBlank()) onFinalResult(text) else _state.value = ListenState(error = ListenError.NO_MATCH)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) _state.value = _state.value.copy(partial = text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        fun languageTag(code: String) = when (code) {
            "en" -> "en-US"
            "ru" -> "ru-RU"
            else -> "uk-UA"
        }
    }
}
