package com.mia.ai.assistant

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.vosk.Recognizer

/**
 * The wake word's own microphone loop (instead of Vosk's SpeechService), so that what the user says
 * right after Sofia's name is not lost: the last seconds of audio are kept in a ring buffer, and when a
 * call starts the loop keeps recording until the call takes over the microphone. The call then gets
 * that audio first, so «Соню, відкрий ютуб» said in one breath works.
 */
class WakeMic(
    private val recognizer: Recognizer,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
) : Thread("sofia-wake-mic") {
    @Volatile private var stopping = false
    /** False once the loop ended by itself (microphone lost): the service then starts a new one. */
    val alive: Boolean get() = isAlive && !stopping
    /** While a call is connecting: only record (for the call), don't recognise. */
    @Volatile var capturing = false
    private val ring = PcmRing(RATE * 2 * RING_SECONDS)
    private var captureFrom = 0L

    /** Start keeping audio for the call, from [lookbackMs] ago. */
    fun startCapture(lookbackMs: Long) {
        synchronized(ring) { captureFrom = maxOf(0L, ring.total - lookbackMs * RATE * 2 / 1000) }
        capturing = true
    }

    /** Stops the loop (the microphone is free afterwards) and returns the audio kept for the call. */
    fun finish(): ByteArray? {
        val from = synchronized(ring) { captureFrom }
        val wasCapturing = capturing
        shutdown()
        if (!wasCapturing) return null
        return synchronized(ring) { ring.read(from) }
    }

    fun shutdown() {
        stopping = true
        if (currentThread() !== this) runCatching { join(1500) }
    }

    @SuppressLint("MissingPermission") // the service runs only after RECORD_AUDIO was granted
    override fun run() {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Right after a voice call the microphone can still be busy for a moment (the call is releasing
        // it, the phone is leaving call mode): try for a few seconds instead of giving up at once.
        var rec: AudioRecord? = null
        for (attempt in 0 until 20) {
            if (stopping) return
            val r = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2 / 2))
            }.getOrNull()
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) { rec = r; break }
            r?.release()
            runCatching { sleep(300) }
        }
        if (rec == null) {
            onError("microphone not available")
            return
        }
        val buf = ByteArray(CHUNK)
        var lastPartial = ""
        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { onError("recording did not start"); return }
            while (!stopping) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) { onError("read error $n"); break }
                if (n == 0) continue
                synchronized(ring) { ring.write(buf, n) }
                if (capturing) continue
                if (recognizer.acceptWaveForm(buf, n)) {
                    lastPartial = ""
                    onResult(recognizer.result)
                } else {
                    val p = recognizer.partialResult
                    if (p != lastPartial) { lastPartial = p; onPartial(p) }
                }
            }
        } catch (e: Throwable) {
            Log.w("WakeMic", "loop: ${e.message}")
            onError(e.message ?: "error")
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    companion object {
        const val RATE = 16_000
        private const val CHUNK = 3200 // 100 ms
        private const val RING_SECONDS = 20
    }
}

/** Fixed-size ring buffer of PCM bytes; [total] counts every byte ever written. */
class PcmRing(private val capacity: Int) {
    private val data = ByteArray(capacity)
    var total = 0L
        private set

    fun write(src: ByteArray, len: Int) {
        for (i in 0 until len) data[((total + i) % capacity).toInt()] = src[i]
        total += len
    }

    /** Bytes from position [from] (absolute) to now; older bytes than the buffer holds are skipped. */
    fun read(from: Long): ByteArray {
        val start = maxOf(from, total - capacity, 0L)
        var len = (total - start).toInt()
        len -= len % 2 // whole 16-bit samples
        return ByteArray(len) { i -> data[((start + i) % capacity).toInt()] }
    }
}

/** Linear resampling of 16-bit mono PCM (16 kHz wake audio → the call's rate, e.g. 24 kHz). */
fun resamplePcm16(pcm: ByteArray, from: Int, to: Int): ByteArray {
    if (from == to || pcm.size < 4) return pcm
    val n = pcm.size / 2
    fun s(i: Int): Int = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
    val outN = (n.toLong() * to / from).toInt()
    val out = ByteArray(outN * 2)
    for (j in 0 until outN) {
        val pos = j.toDouble() * from / to
        val i = pos.toInt().coerceAtMost(n - 1)
        val f = pos - i
        val v = (s(i) * (1 - f) + s(minOf(i + 1, n - 1)) * f).toInt()
        out[2 * j] = v.toByte()
        out[2 * j + 1] = (v shr 8).toByte()
    }
    return out
}
