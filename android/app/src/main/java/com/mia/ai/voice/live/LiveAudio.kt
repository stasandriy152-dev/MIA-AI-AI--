package com.mia.ai.voice.live

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Microphone in, Sofia's voice out, for the live conversation.
 *
 * - Microphone: 16-bit mono PCM from the VOICE_COMMUNICATION source with the phone's echo canceller and
 *   noise suppressor, so Sofia does not hear (and interrupt) herself on the loudspeaker. Chunks of 40 ms
 *   are handed to [onMic].
 * - Speaker: 16-bit mono PCM at 24 kHz streamed into an AudioTrack. [flush] drops everything that hasn't
 *   been played yet, which is how an interruption silences her instantly.
 * - [voiceLevel] follows the loudness of what is actually coming out of the speaker right now (by the
 *   track's playback position), so the avatar's mouth moves in time with the sound.
 */
class LiveAudio(
    private val micRate: Int,
    private val onMic: (ByteArray) -> Unit,
) {
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var micThread: Thread? = null
    private var playThread: Thread? = null
    private val effects = mutableListOf<android.media.audiofx.AudioEffect>()
    private val playQueue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = false
    @Volatile var micEnabled = true

    /** Loudness 0..1 of the microphone (for the voice wave). */
    @Volatile var micLevel = 0f
    /** The microphone stopped delivering (taken by another app, or the recorder died): the call starts a new one. */
    @Volatile var micDead = false
        private set

    // Loudness per 20 ms of written audio, keyed by the frame position where it ends.
    private val levels = ArrayDeque<Pair<Long, Float>>()
    private val levelLock = Any()
    @Volatile private var framesWritten = 0L
    @Volatile private var generation = 0

    @SuppressLint("MissingPermission") // the screen asks for RECORD_AUDIO before starting a call
    fun start() {
        if (running) return
        running = true

        val minIn = AudioRecord.getMinBufferSize(micRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, micRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minIn, micRate / 5 * 2),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            running = false
            throw IllegalStateException("Microphone is not available")
        }
        record = rec
        val session = rec.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.let { it.setEnabled(true); effects += it }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.let { it.setEnabled(true); effects += it }
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.let { it.setEnabled(true); effects += it }

        val minOut = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val out = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(OUT_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(minOut, OUT_RATE / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setSessionId(session) // same session as the mic: helps the echo canceller on some phones
            .build()
        track = out
        out.play()
        rec.startRecording()

        micThread = Thread({ micLoop(rec) }, "sofia-mic").apply { start() }
        playThread = Thread({ playLoop(out) }, "sofia-speaker").apply { start() }
    }

    /** Queues Sofia's audio (16-bit mono PCM, 24 kHz). */
    fun play(pcm: ByteArray) {
        if (running && pcm.isNotEmpty()) playQueue.offer(pcm)
    }

    /** Drops all audio that hasn't been heard yet (interruption). */
    fun flush() {
        generation++
        playQueue.clear()
        val t = track ?: return
        runCatching {
            t.pause()
            t.flush()
            t.play()
        }
        synchronized(levelLock) { levels.clear() }
        framesWritten = 0L
    }

    /** True while Sofia's audio is queued or still coming out of the speaker. */
    val isPlaying: Boolean
        get() {
            if (playQueue.isNotEmpty()) return true
            val t = track ?: return false
            val head = runCatching { t.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(framesWritten)
            return framesWritten - head > OUT_RATE / 50 // more than 20 ms left
        }

    /** Loudness 0..1 of the sound being played right now. */
    fun voiceLevel(): Float {
        val t = track ?: return 0f
        val head = runCatching { t.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0L)
        synchronized(levelLock) {
            while (levels.isNotEmpty() && levels.peekFirst()!!.first < head) levels.pollFirst()
            return levels.peekFirst()?.second ?: 0f
        }
    }

    fun stop() {
        if (!running) return
        running = false
        playQueue.clear()
        runCatching { micThread?.join(300) }
        runCatching { playThread?.interrupt(); playThread?.join(300) }
        runCatching { record?.stop() }
        runCatching { record?.release() }
        effects.forEach { runCatching { it.release() } }
        effects.clear()
        runCatching { track?.pause(); track?.flush(); track?.stop() }
        runCatching { track?.release() }
        record = null; track = null; micThread = null; playThread = null
        micLevel = 0f
        synchronized(levelLock) { levels.clear() }
    }

    private fun micLoop(rec: AudioRecord) {
        val chunk = ByteArray(micRate / 25 * 2) // 40 ms
        var errors = 0
        while (running) {
            val n = rec.read(chunk, 0, chunk.size)
            if (n <= 0) {
                if (n < 0) {
                    Log.w(TAG, "mic read error $n")
                    // a dead recorder returns errors at once, forever: give up after a few and let the call renew it
                    if (++errors >= 10 || n == AudioRecord.ERROR_DEAD_OBJECT) { micDead = true; return }
                    runCatching { Thread.sleep(20) }
                }
                continue
            }
            errors = 0
            val data = chunk.copyOf(n)
            if (!micEnabled) { micLevel = 0f; continue }
            micLevel = level(data)
            runCatching { onMic(data) }
        }
    }

    private fun playLoop(out: AudioTrack) {
        val slice = OUT_RATE / 50 * 2 // 20 ms in bytes
        while (running) {
            val pcm = try { playQueue.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null } ?: continue
            val gen = generation
            var off = 0
            while (off < pcm.size && running && gen == generation) {
                val len = minOf(slice, pcm.size - off)
                val part = pcm.copyOfRange(off, off + len)
                synchronized(levelLock) {
                    framesWritten += len / 2
                    levels.addLast(framesWritten to level(part))
                }
                out.write(part, 0, len) // blocks while the buffer is full: keeps us in step with playback
                off += len
            }
        }
    }

    companion object {
        private const val TAG = "LiveAudio"
        const val OUT_RATE = 24_000

        /** RMS of 16-bit little-endian PCM, mapped to 0..1 with a gentle curve. */
        fun level(pcm: ByteArray): Float {
            val n = pcm.size / 2
            if (n == 0) return 0f
            var sum = 0.0
            for (i in 0 until n) {
                val v = ((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xff)).toShort() / 32768.0
                sum += v * v
            }
            val r = sqrt(sum / n).toFloat()
            return (sqrt(r) * 2.2f).coerceIn(0f, 1f)
        }
    }
}
