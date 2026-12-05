package com.mia.ai.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * Records the owner saying Sofia's name [Voiceprint.SAMPLES] times and saves their voiceprint.
 * [onProgress] gets the number of good recordings so far; [onDone] gets true when saved.
 * The wake word listener must be stopped while this runs (one microphone).
 */
class VoiceEnroller(
    private val context: Context,
    private val onProgress: (Int) -> Unit,
    private val onDone: (Boolean) -> Unit,
) {
    private var model: Model? = null
    private var speaker: SpeakerModel? = null
    private var speech: SpeechService? = null
    private val samples = mutableListOf<FloatArray>()
    private val main = Handler(Looper.getMainLooper())

    /** Call off the main thread: loading the models takes a moment. */
    fun start() {
        try {
            val m = Model(WakeModel.dir(context).absolutePath).also { model = it }
            val spk = SpeakerModel(Voiceprint.spkDir(context).absolutePath).also { speaker = it }
            val grammar = WakeWordService.buildGrammar(WakeModel.vocabulary(context))
            val rec = grammar?.let { g -> runCatching { Recognizer(m, 16000f, g) }.getOrNull() } ?: Recognizer(m, 16000f)
            rec.setSpeakerModel(spk)
            // The wake word listener may still be letting go of the microphone: try for a few seconds.
            var service: SpeechService? = null
            var lastError: Throwable? = null
            for (attempt in 1..8) {
                service = runCatching { SpeechService(rec, 16000f) }.onFailure { lastError = it }.getOrNull()
                if (service != null) break
                Thread.sleep(400)
            }
            speech = (service ?: throw (lastError ?: IllegalStateException("microphone busy"))).also { it.startListening(listener) }
            main.post { onProgress(0) }
        } catch (e: Throwable) {
            Log.w(TAG, "can't record voice: ${e.message}")
            release()
            main.post { onDone(false) }
        }
    }

    fun cancel() = release()

    private val listener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) = take(hypothesis)
        override fun onFinalResult(hypothesis: String?) = take(hypothesis)
        override fun onError(exception: Exception?) { release(); onDone(false) }
        override fun onTimeout() {}
    }

    private fun take(json: String?) {
        // Any clear phrase counts: the user was asked to speak, and the offline model may not catch the name.
        if (json == null || speech == null) return
        if (Voiceprint.spkFrames(json) < MIN_FRAMES) return
        val v = Voiceprint.parseSpk(json) ?: return
        samples += v
        onProgress(samples.size)
        if (samples.size >= Voiceprint.SAMPLES) {
            Voiceprint.save(context, Voiceprint.fromSamples(samples))
            release()
            onDone(true)
        }
    }

    private fun release() {
        speech?.let { runCatching { it.stop(); it.shutdown() } }
        speech = null
        runCatching { speaker?.close() }
        speaker = null
        runCatching { model?.close() }
        model = null
    }

    private companion object {
        const val TAG = "VoiceEnroller"
        /** ~0.4 s of speech: shorter sounds (a cough, a click) say little about the voice. */
        const val MIN_FRAMES = 40
    }
}
