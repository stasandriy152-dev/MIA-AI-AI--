package com.mia.ai

import com.mia.ai.voice.Envelope
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.LipSyncTrack
import com.mia.ai.voice.Viseme
import com.mia.ai.voice.Visemes
import com.mia.ai.voice.WavReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin

class LipSyncTest {
    private val rate = 16000

    /** [ms] of 220 Hz tone at [amp] (0..1), or silence for amp 0. */
    private fun tone(ms: Int, amp: Float) = ShortArray(rate * ms / 1000) { i ->
        (sin(2 * PI * 220 * i / rate) * amp * 32767).toInt().toShort()
    }

    private fun wav(samples: ShortArray, channels: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        fun i32(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
        fun i16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
        out.write("RIFF".toByteArray()); i32(36 + samples.size * 2); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(channels); i32(rate); i32(rate * 2 * channels); i16(2 * channels); i16(16)
        out.write("LIST".toByteArray()); i32(4); out.write("INFO".toByteArray()) // extra chunk must be skipped
        out.write("data".toByteArray()); i32(samples.size * 2)
        samples.forEach { i16(it.toInt()) }
        return out.toByteArray()
    }

    @Test fun visemesForUkrainianRussianEnglish() {
        assertEquals(listOf(Viseme.CH, Viseme.I, Viseme.NN, Viseme.O), Visemes.sequence("Шило"))
        assertEquals(listOf(Viseme.PP, Viseme.RR, Viseme.I, Viseme.FF, Viseme.E, Viseme.DD), Visemes.sequence("Привет"))
        assertEquals(listOf(Viseme.TH, Viseme.AA, Viseme.NN, Viseme.KK, Viseme.SS), Visemes.sequence("thanks!"))
        assertEquals(listOf(Viseme.SS, Viseme.O, Viseme.FF, Viseme.I, Viseme.AA), Visemes.sequence("Софія"))
        assertTrue(Visemes.sequence("123 ... !").isEmpty())
    }

    @Test fun wavIsParsedAndChunksSkipped() {
        val samples = tone(100, 0.5f)
        val w = WavReader.read(wav(samples))
        assertNotNull(w)
        assertEquals(rate, w!!.sampleRate)
        assertEquals(1, w.channels)
        assertEquals(samples.size, w.samples.size)
        assertEquals(samples[37], w.samples[37])
        assertNull(WavReader.read(ByteArray(10)))
        assertNull(WavReader.read(ByteArray(64)))
    }

    @Test fun envelopeFollowsLoudness() {
        val pcm = tone(200, 0f) + tone(300, 0.6f) + tone(200, 0f) + tone(300, 0.2f)
        val env = Envelope.fromPcm16(pcm, rate, 1)
        assertEquals(50, env.size) // 1000 ms / 20 ms
        assertEquals(0f, env[3], 0f)          // silence
        assertTrue(env[15] > 0.9f)            // loud part
        assertEquals(0f, env[30], 0f)         // silence again
        assertTrue(env[45] in 0.1f..0.6f)     // quieter part, mouth less open
    }

    @Test fun pureSilenceNeverMovesMouth() {
        val env = Envelope.fromPcm16(ShortArray(rate), rate, 1)
        assertTrue(env.all { it == 0f })
        assertEquals(LipFrame.SILENT.level, LipSyncTrack.fromAudio(env, "Привіт").at(500).level, 0f)
    }

    @Test fun trackFollowsAudioPosition() {
        val pcm = tone(200, 0f) + tone(400, 0.6f) + tone(200, 0f)
        val track = LipSyncTrack.fromAudio(Envelope.fromPcm16(pcm, rate, 1), "ма")
        assertEquals(Viseme.SIL, track.at(100).viseme)
        assertTrue(track.at(100).level < Envelope.GATE)
        val early = track.at(240)
        val late = track.at(560)
        assertTrue(early.level > 0.5f)
        assertEquals(Viseme.PP, early.viseme)   // "м" first...
        assertEquals(Viseme.AA, late.viseme)    // ...then "а", aligned by voiced energy
        assertEquals(Viseme.SIL, track.at(700).viseme)
        assertEquals(LipFrame.SILENT, track.at(5000))
    }

    @Test fun textPacedUsesRealDuration() {
        val t = LipSyncTrack.textPaced("Так. Ні", 1000)
        assertEquals(1000L, t.durationMs)
        assertTrue(t.at(50).level > 0f)
        assertEquals(Viseme.SIL, t.at(500).viseme) // the pause after the full stop
        assertTrue(t.at(990).level > 0f)
    }
}
