package com.mia.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.mia.ai.ai.LlmClient
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.data.settings.SettingsRepository
import com.mia.ai.data.settings.TtsEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

data class VoiceOption(val id: String, val label: String, val offline: Boolean)

/**
 * Text-to-speech for Sofia with real lip sync.
 *
 * Android TTS: each chunk is rendered with `synthesizeToFile` (completion via UtteranceProgressListener),
 * the WAV is analysed into a loudness envelope and then played with MediaPlayer; the avatar reads
 * [lipFrame], which follows the player's actual position. The next chunk is synthesized while the current
 * one plays. If an engine can't write files, it falls back to `speak()` and drives the mouth from
 * `onRangeStart` word callbacks.
 *
 * Cloud TTS (Sofia AI backend /v1/audio/speech): the mp3 is decoded with MediaCodec for its envelope;
 * on failure the mouth is paced over the clip's real duration. Cloud errors fall back to Android TTS.
 */
class TtsManager(
    private val context: Context,
    private val cloud: LlmClient,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = mutableListOf<(TextToSpeech?) -> Unit>()
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private val generation = AtomicInteger(0)

    /** Utterance id → completion (true = done, false = error/stopped). */
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /** Utterance id → text, for `speak()` fallback utterances (word ranges drive the mouth). */
    private val spokenTexts = ConcurrentHashMap<String, String>()

    @Volatile private var lip: LipSource? = null
    @Volatile private var rate: Float = 1f

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Id of the chat message currently being spoken (for the speaker icon state). */
    private val _speakingMessageId = MutableStateFlow<Long?>(null)
    val speakingMessageId: StateFlow<Long?> = _speakingMessageId.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val errors: SharedFlow<String> = _errors

    /** Current mouth state, read by the 3D avatar every rendered frame. Safe from any thread. */
    fun lipFrame(): LipFrame = lip?.frame(SystemClock.elapsedRealtime()) ?: LipFrame.SILENT

    // ---------------------------------------------------------------- engine

    private fun ensureEngine(then: (TextToSpeech?) -> Unit) {
        val engine = tts
        if (engine != null && ready) { then(engine); return }
        pending += then
        if (engine != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            val queued = pending.toList()
            pending.clear()
            if (ready) {
                tts?.setOnUtteranceProgressListener(progress)
                queued.forEach { it(tts) }
            } else {
                tts = null // allow a retry next time
                queued.forEach { it(null) }
            }
        }
    }

    private suspend fun engine(): TextToSpeech? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont -> ensureEngine { if (cont.isActive) cont.resume(it) } }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val text = spokenTexts[utteranceId ?: return] ?: return
            // Until the engine reports word ranges, pace the mouth over an estimate for this utterance.
            lip = TrackLip(LipSyncTrack.textPaced(text, estimateMs(text)), SystemClock.elapsedRealtime())
        }

        override fun onDone(utteranceId: String?) { waiters.remove(utteranceId ?: return)?.complete(true) }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { waiters.remove(utteranceId ?: return)?.complete(false) }

        override fun onError(utteranceId: String?, errorCode: Int) { waiters.remove(utteranceId ?: return)?.complete(false) }

        override fun onStop(utteranceId: String?, interrupted: Boolean) { waiters.remove(utteranceId ?: return)?.complete(false) }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            val text = spokenTexts[utteranceId ?: return] ?: return
            val s = start.coerceIn(0, text.length)
            val e = end.coerceIn(s, text.length)
            val word = text.substring(s, e)
            if (word.isNotBlank()) {
                lip = TrackLip(LipSyncTrack.textPaced(word, estimateMs(word)), SystemClock.elapsedRealtime())
            }
        }
    }

    private fun estimateMs(text: String): Long =
        (Visemes.sequence(text).size * 72L / rate.coerceIn(0.5f, 2f)).toLong().coerceAtLeast(120L)

    fun locale(code: String): Locale = when (code) {
        "en" -> Locale.US
        "ru" -> Locale.forLanguageTag("ru-RU")
        else -> Locale.forLanguageTag("uk-UA")
    }

    /** Lists on-device voices for the given language. */
    fun androidVoices(languageCode: String, callback: (List<VoiceOption>) -> Unit) {
        ensureEngine { engine ->
            val lang = locale(languageCode).language
            val voices: Set<Voice> = runCatching { engine?.voices }.getOrNull().orEmpty()
            val list = voices.filter { it.locale.language == lang }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
                .map { VoiceOption(it.name, it.name.substringAfterLast('#').replace('-', ' '), !it.isNetworkConnectionRequired) }
            callback(list)
        }
    }

    // ---------------------------------------------------------------- speaking

    /** Speaks [text]. Interrupts anything currently being spoken. */
    fun speak(text: String, messageId: Long? = null) {
        val clean = TextForSpeech.clean(text)
        if (clean.isEmpty()) return
        stop()
        val gen = generation.incrementAndGet()
        _speakingMessageId.value = messageId
        _speaking.value = true
        job = scope.launch(Dispatchers.Main) {
            try {
                val s = settings.current()
                rate = s.speechRate
                val cloudDone = s.ttsEngine == TtsEngine.CLOUD && s.isConfigured && speakCloud(clean, s)
                if (s.ttsEngine == TtsEngine.CLOUD && s.isConfigured && !cloudDone) _errors.tryEmit("cloud_fallback")
                if (!cloudDone) speakAndroid(clean, s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TtsManager", "speech failed: ${e.message}")
            } finally {
                if (generation.get() == gen) {
                    lip = null
                    finished()
                }
            }
        }
    }

    private suspend fun speakAndroid(text: String, s: AppSettings) {
        val engine = engine() ?: run { _errors.tryEmit("tts_init"); return }
        val voice = runCatching { engine.voices }.getOrNull()?.firstOrNull { it.name == s.androidVoice }
        if (voice != null) engine.voice = voice else {
            val r = engine.setLanguage(locale(s.language))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) _errors.tryEmit("tts_lang")
        }
        engine.setSpeechRate(s.speechRate)
        engine.setPitch(s.speechPitch)
        val parts = TextForSpeech.chunks(text, TextToSpeech.getMaxSpeechInputLength() - 10)
        if (parts.isEmpty()) return

        coroutineScope {
            var useFiles = true
            var next: Deferred<Synth?>? = async { synthesize(engine, parts[0], 0) }
            for (i in parts.indices) {
                val current = if (useFiles) next?.await() else null
                next = null
                if (current == null) {
                    useFiles = false
                    speakDirect(engine, parts[i])
                    continue
                }
                if (i + 1 < parts.size) {
                    val n = i + 1
                    next = async { synthesize(engine, parts[n], n) }
                }
                val played = play(current.file) { LipSyncTrack.fromAudio(current.envelope, parts[i]) }
                if (!played) speakDirect(engine, parts[i])
            }
        }
    }

    private class Synth(val file: File, val envelope: FloatArray)

    /** Renders one chunk to a WAV file and analyses it. Null if the engine can't do it. */
    private suspend fun synthesize(engine: TextToSpeech, text: String, index: Int): Synth? {
        val dir = File(context.cacheDir, "tts").apply { mkdirs() }
        val file = File(dir, "sofia_${index % 2}.wav")
        val id = "sofia_file_${System.nanoTime()}_$index"
        val done = CompletableDeferred<Boolean>()
        waiters[id] = done
        val result = withContext(Dispatchers.Main) { engine.synthesizeToFile(text, Bundle(), file, id) }
        if (result != TextToSpeech.SUCCESS) {
            waiters.remove(id)
            return null
        }
        val ok = withTimeoutOrNull(60_000L) { done.await() } ?: false
        waiters.remove(id)
        if (!ok) return null
        return withContext(Dispatchers.IO) {
            val wav = runCatching { WavReader.read(file.readBytes()) }.getOrNull()
            if (wav == null || wav.samples.isEmpty()) null
            else Synth(file, Envelope.fromPcm16(wav.samples, wav.sampleRate, wav.channels))
        }
    }

    /** Fallback: speak directly; the mouth follows the engine's word-range callbacks. */
    private suspend fun speakDirect(engine: TextToSpeech, text: String) {
        val id = "sofia_say_${System.nanoTime()}"
        val done = CompletableDeferred<Boolean>()
        waiters[id] = done
        spokenTexts[id] = text
        try {
            val r = withContext(Dispatchers.Main) { engine.speak(text, TextToSpeech.QUEUE_ADD, null, id) }
            if (r != TextToSpeech.SUCCESS) return
            withTimeoutOrNull(30_000L + text.length * 250L) { done.await() }
        } finally {
            waiters.remove(id)
            spokenTexts.remove(id)
            lip = null
        }
    }

    /** Cloud voice. Returns false if it failed before any audio was played (caller falls back). */
    private suspend fun speakCloud(text: String, s: AppSettings): Boolean {
        val file = try {
            val instructions = "Speak as Sofia: a warm, gentle, cheerful young woman, natural and expressive, " +
                "in ${locale(s.language).getDisplayLanguage(Locale.ENGLISH)}."
            val audio = cloud.speech(text.take(4000), s.cloudVoice, s.speechRate, instructions)
            withContext(Dispatchers.IO) {
                File(File(context.cacheDir, "tts").apply { mkdirs() }, "sofia_cloud.mp3").apply { writeBytes(audio) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TtsManager", "cloud TTS failed, falling back: ${e.message}")
            return false
        }
        val envelope = withContext(Dispatchers.IO) { AudioEnvelope.decode(file.absolutePath) }
        return play(file) { durationMs ->
            if (envelope != null) LipSyncTrack.fromAudio(envelope, text)
            else LipSyncTrack.textPaced(text, durationMs.toLong())
        }
    }

    /**
     * Plays [file] to the end on the main thread while exposing the lip track at the player's real position.
     * Returns false only if playback could not start.
     */
    private suspend fun play(file: File, track: (durationMs: Int) -> LipSyncTrack): Boolean = withContext(Dispatchers.Main) {
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            val done = CompletableDeferred<Unit>()
            try {
                p.setDataSource(file.absolutePath)
                p.prepare()
            } catch (e: Exception) {
                Log.w("TtsManager", "player prepare failed: ${e.message}")
                return@withContext false
            }
            p.setOnCompletionListener { done.complete(Unit) }
            p.setOnErrorListener { _, _, _ -> done.complete(Unit); true }
            val clock = PlayerLip(track(p.duration))
            lip = clock
            p.start()
            coroutineScope {
                val ticker = launch {
                    while (isActive) {
                        clock.sync(runCatching { p.currentPosition }.getOrDefault(0), SystemClock.elapsedRealtime())
                        delay(33)
                    }
                }
                done.await()
                ticker.cancel()
            }
            true
        } finally {
            if (player === p) player = null
            if (lip is PlayerLip) lip = null
            runCatching { p.stop() }
            runCatching { p.release() }
        }
    }

    private fun finished() {
        _speaking.value = false
        _speakingMessageId.value = null
    }

    /** Interrupts speech immediately. */
    fun stop() {
        generation.incrementAndGet()
        job?.cancel()
        job = null
        player?.let { p -> runCatching { p.stop() } }
        tts?.stop()
        waiters.values.forEach { it.complete(false) }
        waiters.clear()
        spokenTexts.clear()
        lip = null
        finished()
    }
}

/** Something that knows the mouth state at a given wall-clock time. */
private interface LipSource {
    fun frame(nowMs: Long): LipFrame
}

/** Track started at a fixed time (fallback word pacing). */
private class TrackLip(private val track: LipSyncTrack, private val startMs: Long) : LipSource {
    override fun frame(nowMs: Long) = track.at(nowMs - startMs)
}

/** Track bound to MediaPlayer's real position, interpolated between ~30 Hz position updates. */
private class PlayerLip(private val track: LipSyncTrack) : LipSource {
    @Volatile private var positionMs = 0L
    @Volatile private var stampMs = -1L

    fun sync(position: Int, now: Long) {
        positionMs = position.toLong()
        stampMs = now
    }

    override fun frame(nowMs: Long): LipFrame {
        if (stampMs < 0) return LipFrame.SILENT
        return track.at(positionMs + (nowMs - stampMs).coerceIn(0L, 120L))
    }
}
