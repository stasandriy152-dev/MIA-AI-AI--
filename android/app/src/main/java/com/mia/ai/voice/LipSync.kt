package com.mia.ai.voice

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lip-sync primitives. Everything here is plain Kotlin (no Android types) so it is unit-tested on the JVM.
 *
 * The mouth is driven by the real audio: [Envelope] turns PCM samples into a loudness curve (one value
 * per 20 ms frame) and [LipSyncTrack] maps the playback position to that curve. The mouth *shape*
 * (viseme) comes from the spoken text, aligned to the audio by cumulative voiced energy, so vowels and
 * consonants follow the actual speech timing instead of random movement.
 */

/** Mouth shapes (Oculus / Ready Player Me viseme set). */
enum class Viseme { SIL, PP, FF, TH, DD, KK, CH, SS, NN, RR, AA, E, I, O, U }

/** What the mouth should do right now: loudness 0..1 and the current viseme. */
data class LipFrame(val level: Float, val viseme: Viseme) {
    companion object {
        val SILENT = LipFrame(0f, Viseme.SIL)
    }
}

object Visemes {
    /** Viseme for one letter (Ukrainian, Russian, English), or null for non-letters / silent signs. */
    fun of(c: Char): Viseme? = when (c.lowercaseChar()) {
        'а', 'я', 'a' -> Viseme.AA
        'е', 'є', 'э', 'e' -> Viseme.E
        'и', 'і', 'ї', 'ы', 'й', 'i', 'y' -> Viseme.I
        'о', 'ё', 'o' -> Viseme.O
        'у', 'ю', 'u', 'w' -> Viseme.U
        'п', 'б', 'м', 'p', 'b', 'm' -> Viseme.PP
        'ф', 'в', 'f', 'v' -> Viseme.FF
        'т', 'д', 't', 'd' -> Viseme.DD
        'к', 'г', 'ґ', 'х', 'k', 'g', 'c', 'q', 'h' -> Viseme.KK
        'ч', 'ш', 'щ', 'ж', 'j' -> Viseme.CH
        'с', 'з', 'ц', 's', 'z', 'x' -> Viseme.SS
        'н', 'л', 'n', 'l' -> Viseme.NN
        'р', 'r' -> Viseme.RR
        else -> null
    }

    /** Letters of [text] as visemes, in reading order (spaces and punctuation are dropped). */
    fun sequence(text: String): List<Viseme> {
        val out = ArrayList<Viseme>(text.length)
        val lower = text.lowercase()
        var i = 0
        while (i < lower.length) {
            // English "th" is one sound.
            if (lower[i] == 't' && i + 1 < lower.length && lower[i + 1] == 'h') {
                out += Viseme.TH; i += 2; continue
            }
            of(lower[i])?.let { out += it }
            i++
        }
        return out
    }

    fun isVowel(v: Viseme) = v == Viseme.AA || v == Viseme.E || v == Viseme.I || v == Viseme.O || v == Viseme.U
}

/** Loudness envelope of audio: RMS per frame, normalized to 0..1. */
object Envelope {
    const val FRAME_MS = 20

    /** Below this (after normalization) the frame counts as silence. */
    const val GATE = 0.08f

    fun fromPcm16(samples: ShortArray, sampleRate: Int, channels: Int): FloatArray {
        val b = EnvelopeBuilder(sampleRate, channels)
        b.add(samples, samples.size)
        return b.build()
    }

    /** Normalizes raw RMS values: 95th percentile → 1, noise gate, gentle curve. */
    fun normalize(rms: FloatArray): FloatArray {
        if (rms.isEmpty()) return rms
        val sorted = rms.sorted()
        val ref = sorted[min(sorted.lastIndex, (sorted.size * 0.95f).toInt())]
        // Pure silence (or digital near-silence): no mouth movement at all.
        if (ref < 0.004f) return FloatArray(rms.size)
        return FloatArray(rms.size) { i ->
            val x = min(1f, rms[i] / ref)
            if (x < GATE) 0f else ((x - GATE) / (1f - GATE)).pow(0.8f)
        }
    }
}

/** Streaming RMS accumulator (used for WAV files and for decoded mp3/aac from MediaCodec). */
class EnvelopeBuilder(private val sampleRate: Int, private val channels: Int) {
    private val framesPerWindow = max(1, sampleRate * Envelope.FRAME_MS / 1000)
    private val values = ArrayList<Float>()
    private var sum = 0.0
    private var count = 0
    private var channelIndex = 0
    private var mix = 0f

    /** Adds interleaved 16-bit samples. */
    fun add(samples: ShortArray, length: Int) {
        for (i in 0 until length) push(samples[i] / 32768f)
    }

    /** Adds interleaved float samples in -1..1. */
    fun addFloat(samples: FloatArray, length: Int) {
        for (i in 0 until length) push(samples[i])
    }

    private fun push(v: Float) {
        mix += v
        channelIndex++
        if (channelIndex < max(1, channels)) return
        val mono = mix / max(1, channels)
        channelIndex = 0
        mix = 0f
        sum += mono * mono
        count++
        if (count >= framesPerWindow) {
            values += sqrt(sum / count).toFloat()
            sum = 0.0
            count = 0
        }
    }

    fun build(): FloatArray {
        if (count > framesPerWindow / 4) values += sqrt(sum / count).toFloat()
        sum = 0.0; count = 0
        return Envelope.normalize(values.toFloatArray())
    }
}

/** Minimal RIFF/WAVE reader for 16-bit PCM files produced by TextToSpeech.synthesizeToFile. */
object WavReader {
    class Wav(val sampleRate: Int, val channels: Int, val samples: ShortArray)

    fun read(bytes: ByteArray): Wav? {
        if (bytes.size < 44) return null
        if (str(bytes, 0) != "RIFF" || str(bytes, 8) != "WAVE") return null
        var pos = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var format = 0
        while (pos + 8 <= bytes.size) {
            val id = str(bytes, pos)
            var size = int32(bytes, pos + 4)
            val body = pos + 8
            // Some engines write 0 / garbage size for a streamed data chunk: use the rest of the file.
            if (size < 0 || body + size > bytes.size) size = bytes.size - body
            when (id) {
                "fmt " -> {
                    if (size < 16) return null
                    format = int16(bytes, body)
                    channels = int16(bytes, body + 2)
                    sampleRate = int32(bytes, body + 4)
                    bits = int16(bytes, body + 14)
                }
                "data" -> {
                    // 1 = PCM, 0xFFFE = WAVE_FORMAT_EXTENSIBLE (PCM sub-format in practice).
                    if ((format != 1 && format != 0xFFFE) || bits != 16 || sampleRate <= 0 || channels <= 0) return null
                    val n = size / 2
                    val out = ShortArray(n)
                    for (i in 0 until n) out[i] = int16(bytes, body + i * 2).toShort()
                    return Wav(sampleRate, channels, out)
                }
            }
            pos = body + size + (size and 1)
        }
        return null
    }

    private fun str(b: ByteArray, o: Int) = String(b, o, 4, Charsets.US_ASCII)
    private fun int16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun int32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}

/**
 * Maps a playback position (ms) to a [LipFrame].
 *
 * [fromAudio]: loudness from the real audio envelope; viseme from the text, aligned by cumulative voiced
 * energy (the n-th letter is shown while the speech has used up n/total of its voiced energy).
 * [textPaced]: used only when the audio itself can't be analysed: letters spread over the real duration.
 */
class LipSyncTrack private constructor(
    private val envelope: FloatArray,
    private val visemes: List<Viseme>,
    private val perFrame: Array<Viseme>?,
    private val frameMs: Int,
) {
    private val cumulative: FloatArray
    private val total: Float

    init {
        cumulative = FloatArray(envelope.size)
        var acc = 0f
        for (i in envelope.indices) {
            if (envelope[i] >= Envelope.GATE) acc += envelope[i]
            cumulative[i] = acc
        }
        total = acc
    }

    val durationMs: Long get() = envelope.size.toLong() * frameMs

    fun at(ms: Long): LipFrame {
        if (envelope.isEmpty() || ms < 0) return LipFrame.SILENT
        val pos = ms.toFloat() / frameMs
        val i = floor(pos).toInt()
        if (i >= envelope.size) return LipFrame.SILENT
        val next = if (i + 1 < envelope.size) envelope[i + 1] else 0f
        val frac = pos - i
        val level = envelope[i] + (next - envelope[i]) * frac
        if (level < Envelope.GATE) return LipFrame(level, Viseme.SIL)
        perFrame?.let { return LipFrame(level, it[i]) }
        if (visemes.isEmpty() || total <= 0f) return LipFrame(level, Viseme.AA)
        val f = cumulative[i] / total
        val idx = min(visemes.lastIndex, (f * visemes.size).toInt())
        return LipFrame(level, visemes[idx])
    }

    companion object {
        fun fromAudio(envelope: FloatArray, text: String, frameMs: Int = Envelope.FRAME_MS) =
            LipSyncTrack(envelope, Visemes.sequence(text), null, frameMs)

        /**
         * Fallback when the audio can't be decoded: the real [durationMs] of the clip is known, so letters
         * are spread across it (vowels open, closed lips for p/b/m, pauses at spaces and punctuation).
         */
        fun textPaced(text: String, durationMs: Long, frameMs: Int = Envelope.FRAME_MS): LipSyncTrack {
            val frames = max(1, (durationMs / frameMs).toInt())
            data class Seg(val v: Viseme, val level: Float, val weight: Float)
            val segs = ArrayList<Seg>()
            val lower = text.lowercase()
            for (c in lower) {
                val v = Visemes.of(c)
                when {
                    v == null && (c.isWhitespace() || c in ",;:") -> segs += Seg(Viseme.SIL, 0f, 1f)
                    v == null && c in ".!?…" -> segs += Seg(Viseme.SIL, 0f, 3f)
                    v == null -> Unit
                    Visemes.isVowel(v) -> segs += Seg(v, 0.85f, 1.3f)
                    v == Viseme.PP -> segs += Seg(v, 0.12f, 0.9f)
                    else -> segs += Seg(v, 0.4f, 0.8f)
                }
            }
            if (segs.isEmpty()) return LipSyncTrack(FloatArray(frames), emptyList(), Array(frames) { Viseme.SIL }, frameMs)
            val totalWeight = segs.sumOf { it.weight.toDouble() }.toFloat()
            val env = FloatArray(frames)
            val per = Array(frames) { Viseme.SIL }
            var start = 0f
            for (s in segs) {
                val len = s.weight / totalWeight * frames
                val a = start.toInt()
                val b = min(frames, max(a + 1, (start + len).toInt()))
                for (k in a until b) {
                    env[k] = s.level
                    per[k] = s.v
                }
                start += len
            }
            return LipSyncTrack(env, emptyList(), per, frameMs)
        }
    }
}
