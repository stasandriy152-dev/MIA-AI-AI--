package com.mia.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.mia.ai.ai.LlmClient
import com.mia.ai.data.settings.SettingsRepository
import com.mia.ai.data.settings.TtsEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class VoiceOption(val id: String, val label: String, val offline: Boolean)

/**
 * Text-to-speech for Mia. Uses Android's TextToSpeech by default; can use high-quality cloud voices
 * through the Mia backend (/v1/audio/speech) with automatic fallback to the on-device engine.
 * Speech can be interrupted at any moment with [stop].
 */
class TtsManager(
    private val context: Context,
    private val cloud: LlmClient,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = mutableListOf<() -> Unit>()
    private var player: MediaPlayer? = null
    private var cloudJob: Job? = null
    private var lastUtterance: String? = null

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Id of the chat message currently being spoken (for the speaker icon state). */
    private val _speakingMessageId = MutableStateFlow<Long?>(null)
    val speakingMessageId: StateFlow<Long?> = _speakingMessageId.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val errors: SharedFlow<String> = _errors

    private fun ensureEngine(then: () -> Unit) {
        val engine = tts
        if (engine != null && ready) { then(); return }
        pending += then
        if (engine != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setOnUtteranceProgressListener(progress)
                val queued = pending.toList()
                pending.clear()
                queued.forEach { it() }
            } else {
                pending.clear()
                tts = null // allow a retry next time
                finished()
                _errors.tryEmit("tts_init")
            }
        }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) { _speaking.value = true }
        override fun onDone(utteranceId: String?) { if (utteranceId == lastUtterance) finished() }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { if (utteranceId == lastUtterance) finished() }
        override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == lastUtterance) finished() }
        override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == lastUtterance) finished() }
    }

    private fun finished() {
        _speaking.value = false
        _speakingMessageId.value = null
    }

    fun locale(code: String): Locale = when (code) {
        "en" -> Locale.US
        "ru" -> Locale.forLanguageTag("ru-RU")
        else -> Locale.forLanguageTag("uk-UA")
    }

    /** Lists on-device voices for the given language. */
    fun androidVoices(languageCode: String, callback: (List<VoiceOption>) -> Unit) {
        ensureEngine {
            val lang = locale(languageCode).language
            val voices: Set<Voice> = runCatching { tts?.voices }.getOrNull().orEmpty()
            val list = voices.filter { it.locale.language == lang }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
                .map { VoiceOption(it.name, it.name.substringAfterLast('#').replace('-', ' '), !it.isNetworkConnectionRequired) }
            callback(list)
        }
    }

    /** Speaks [text]. Interrupts anything currently being spoken. */
    fun speak(text: String, messageId: Long? = null) {
        val clean = TextForSpeech.clean(text)
        if (clean.isEmpty()) return
        stop()
        _speakingMessageId.value = messageId
        _speaking.value = true
        scope.launch {
            val s = settings.current()
            if (s.ttsEngine == TtsEngine.CLOUD && s.isConfigured) speakCloud(clean, s.cloudVoice, s.speechRate, s.language)
            else withContext(Dispatchers.Main) { speakAndroid(clean) }
        }
    }

    private suspend fun speakAndroid(text: String) {
        val s = settings.current()
        ensureEngine {
            val engine = tts ?: return@ensureEngine
            val loc = locale(s.language)
            val voice = engine.voices?.firstOrNull { it.name == s.androidVoice }
            if (voice != null) engine.voice = voice else {
                val r = engine.setLanguage(loc)
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) _errors.tryEmit("tts_lang")
            }
            engine.setSpeechRate(s.speechRate)
            engine.setPitch(s.speechPitch)
            val parts = TextForSpeech.chunks(text, TextToSpeech.getMaxSpeechInputLength() - 10)
            parts.forEachIndexed { i, part ->
                val id = "mia_${System.nanoTime()}_$i"
                if (i == parts.lastIndex) lastUtterance = id
                engine.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
            }
        }
    }

    private fun speakCloud(text: String, voice: String, rate: Float, language: String) {
        cloudJob = scope.launch {
            try {
                val instructions = "Speak as Mia: a warm, gentle, cheerful young woman, natural and expressive, in ${locale(language).getDisplayLanguage(Locale.ENGLISH)}."
                val audio = cloud.speech(text.take(4000), voice, rate, instructions)
                val file = File(context.cacheDir, "mia_tts.mp3")
                withContext(Dispatchers.IO) { file.writeBytes(audio) }
                withContext(Dispatchers.Main) {
                    val p = MediaPlayer()
                    player = p
                    p.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                    )
                    p.setDataSource(file.absolutePath)
                    p.setOnCompletionListener { releasePlayer(); finished() }
                    p.setOnErrorListener { _, _, _ -> releasePlayer(); finished(); true }
                    p.prepare()
                    p.start()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TtsManager", "cloud TTS failed, falling back: ${e.message}")
                _errors.tryEmit("cloud_fallback")
                withContext(Dispatchers.Main) { speakAndroid(text) }
            }
        }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }

    /** Interrupts speech immediately. */
    fun stop() {
        cloudJob?.cancel()
        cloudJob = null
        scope.launch(Dispatchers.Main) { releasePlayer() }
        lastUtterance = null
        tts?.stop()
        finished()
    }
}
