package com.mia.ai

import com.mia.ai.ai.Mood
import com.mia.ai.ui.avatar.BodyState
import com.mia.ai.ui.avatar.ExpressionMixer
import com.mia.ai.ui.avatar.Shape
import com.mia.ai.ui.avatar.ShapeNames
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.Viseme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FaceRigTest {
    @Test fun blendShapeNamesAreRecognised() {
        assertEquals(Shape.BLINK_L, ShapeNames.classify("eyeBlinkLeft"))
        assertEquals(Shape.BLINK_R, ShapeNames.classify("blendShape1.eyeBlink_R"))
        assertEquals(Shape.JAW_OPEN, ShapeNames.classify("jawOpen"))
        assertEquals(Shape.SMILE_L, ShapeNames.classify("Mouth_Smile_L"))
        assertEquals(Shape.V_AA, ShapeNames.classify("viseme_aa"))
        assertEquals(Shape.V_O, ShapeNames.classify("viseme_O"))
        assertEquals(Shape.V_PP, ShapeNames.classify("V_Explosive"))
        assertEquals(Shape.BLINK, ShapeNames.classify("Blink"))
        assertEquals(Shape.V_AA, ShapeNames.classify("A"))
        assertEquals(Shape.JOY, ShapeNames.classify("Fcl_ALL_Joy"))
        assertEquals(Shape.BLINK_L, ShapeNames.classify("Fcl_EYE_Close_L"))
        assertEquals(Shape.LOOK_UP_R, ShapeNames.classify("eyeLookUpRight"))
        assertNull(ShapeNames.classify("Hair_Long_01"))
        assertNull(ShapeNames.classify(""))
    }

    @Test fun clipsPickedByStateWithFallback() {
        val clips = listOf("Armature|Idle_Breathing", "Talking_01", "Listening", "Thinking", "Happy", "Sad_Idle", "Blink")
        assertEquals(1, BodyState.pickClip(clips, BodyState.TALKING))
        assertEquals(2, BodyState.pickClip(clips, BodyState.LISTENING))
        assertEquals(3, BodyState.pickClip(clips, BodyState.THINKING))
        assertEquals(4, BodyState.pickClip(clips, BodyState.HAPPY))
        assertEquals(5, BodyState.pickClip(clips, BodyState.SAD))
        assertEquals(0, BodyState.pickClip(clips, BodyState.IDLE))
        assertEquals(0, BodyState.pickClip(listOf("Idle", "Blink"), BodyState.TALKING))
        assertEquals(0, BodyState.pickClip(listOf("mixamo.com"), BodyState.SAD))
        assertNull(BodyState.pickClip(emptyList(), BodyState.IDLE))
        assertEquals(BodyState.TALKING, BodyState.from(Mood.SAD, speaking = true, listening = false, thinking = false))
        assertEquals(BodyState.THINKING, BodyState.from(Mood.HAPPY, speaking = false, listening = true, thinking = true))
    }

    private fun run(mixer: ExpressionMixer, seconds: Float, mood: Mood, lip: LipFrame = LipFrame.SILENT, speaking: Boolean = false) {
        var t = 0f
        while (t < seconds) { mixer.update(1f / 60f, mood, lip, speaking, false, false); t += 1f / 60f }
    }

    @Test fun mouthFollowsLipSyncOnlyWhileSpeaking() {
        val arkit = setOf(Shape.JAW_OPEN, Shape.MOUTH_FUNNEL, Shape.MOUTH_PUCKER, Shape.MOUTH_CLOSE)
        val m = ExpressionMixer(arkit, Random(1))
        run(m, 0.5f, Mood.NEUTRAL, LipFrame(0.9f, Viseme.AA), speaking = true)
        assertTrue(m.weight(Shape.JAW_OPEN) > 0.5f)
        run(m, 0.5f, Mood.NEUTRAL, LipFrame(0.9f, Viseme.U), speaking = true)
        assertTrue(m.weight(Shape.MOUTH_PUCKER) > 0.5f)
        assertTrue(m.weight(Shape.JAW_OPEN) < 0.3f)
        run(m, 0.5f, Mood.NEUTRAL, LipFrame(0.9f, Viseme.AA), speaking = false)
        assertTrue(m.weight(Shape.JAW_OPEN) < 0.02f)
    }

    @Test fun visemeTargetsPreferredWhenPresent() {
        val m = ExpressionMixer(setOf(Shape.V_AA, Shape.V_O, Shape.JAW_OPEN, Shape.MOUTH_FUNNEL), Random(1))
        run(m, 0.4f, Mood.NEUTRAL, LipFrame(1f, Viseme.O), speaking = true)
        assertTrue(m.weight(Shape.V_O) > 0.8f)
        assertTrue(m.weight(Shape.MOUTH_FUNNEL) < 0.01f) // not driven twice
    }

    @Test fun moodsTransitionSmoothly() {
        val m = ExpressionMixer(emptySet(), Random(2))
        run(m, 2f, Mood.NEUTRAL)
        m.update(1f / 60f, Mood.HAPPY, LipFrame.SILENT, false, false, false)
        val first = m.weight(Shape.SMILE_L)
        assertTrue("no jump", first < 0.25f)
        run(m, 2f, Mood.HAPPY)
        assertTrue(m.weight(Shape.SMILE_L) > 0.6f)
        run(m, 2f, Mood.SAD)
        assertTrue(m.weight(Shape.BROW_INNER_UP) > 0.5f)
        assertTrue(m.weight(Shape.SMILE_L) < 0.1f)
    }

    @Test fun blinksHappenNaturally() {
        val m = ExpressionMixer(emptySet(), Random(3))
        var blinks = 0
        var closed = false
        repeat(60 * 30) {
            m.update(1f / 60f, Mood.NEUTRAL, LipFrame.SILENT, false, false, false)
            val c = m.blink > 0.9f
            if (c && !closed) blinks++
            closed = c
        }
        assertTrue("blinks in 30 s: $blinks", blinks in 5..16)
    }
}
