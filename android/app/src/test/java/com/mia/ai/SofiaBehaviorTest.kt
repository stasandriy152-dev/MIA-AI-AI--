package com.mia.ai

import com.mia.ai.ai.ConversationCues
import com.mia.ai.ai.Cue
import com.mia.ai.ai.Mood
import com.mia.ai.ui.avatar.BehaviorDecision
import com.mia.ai.ui.avatar.BehaviorInput
import com.mia.ai.ui.avatar.BonePose
import com.mia.ai.ui.avatar.GesturePriority
import com.mia.ai.ui.avatar.Mat4
import com.mia.ai.ui.avatar.Shape
import com.mia.ai.ui.avatar.SofiaBehaviorController
import com.mia.ai.ui.avatar.SofiaClip
import com.mia.ai.ui.avatar.SofiaLipSyncController
import com.mia.ai.ui.avatar.SpringMath
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.Viseme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class SofiaBehaviorTest {
    /** Clip names exactly as in the bundled sofia.glb. */
    private val glbClips = listOf(
        "Walking", "Gesture_Heart", "Gesture_HandOnHip", "Wave", "Walking_2", "Idle", "Idle_WeightShift", "Talking",
        "Listening", "Thinking", "Idle_HandsBehind", "Nod", "HeadTilt", "LookAround", "TurnLeft", "TurnRight", "Shy", "Laugh",
    )

    @Test fun clipsResolveByExactNameThenKeyword() {
        val map = SofiaClip.resolve(glbClips)
        assertEquals(5, map[SofiaClip.IDLE])
        assertEquals(6, map[SofiaClip.IDLE_WEIGHT_SHIFT])
        assertEquals(10, map[SofiaClip.IDLE_HANDS_BEHIND])
        assertEquals(3, map[SofiaClip.WAVE])
        assertEquals(0, map[SofiaClip.WALK])
        assertNull(map[SofiaClip.ARMS_CROSSED]) // not in this model
        assertNull(map[SofiaClip.SIT])
        assertEquals(SofiaClip.entries.size - 3, map.size)
        val other = SofiaClip.resolve(listOf("Armature|Idle_Breathing", "Talking_01", "mixamo.com"))
        assertEquals(0, other[SofiaClip.IDLE])
        assertEquals(1, other[SofiaClip.TALKING])
        assertNull(other[SofiaClip.WAVE])
    }

    private val all = SofiaClip.entries.toSet()
    private fun input(mood: Mood = Mood.NEUTRAL, speaking: Boolean = false, listening: Boolean = false, thinking: Boolean = false, level: Float = 0f) =
        BehaviorInput(mood, speaking, listening, thinking, level)

    private fun step(b: SofiaBehaviorController, seconds: Float, input: BehaviorInput, cues: List<Cue> = emptyList(), running: Int = -1): List<BehaviorDecision> {
        val out = ArrayList<BehaviorDecision>()
        var t = 0f
        var first = true
        while (t < seconds) { out += b.update(1f / 30f, input, if (first) cues else emptyList(), running); first = false; t += 1f / 30f }
        return out
    }

    @Test fun greetsOnStartAndOnHello() {
        val b = SofiaBehaviorController(all, Random(3))
        val start = step(b, 1f, input())
        assertTrue(start.any { it.gesture?.clip == SofiaClip.WAVE })
        assertEquals(Mood.HAPPY, start.last().faceMood)

        val b2 = SofiaBehaviorController(all, Random(3), greetOnStart = false)
        val d = step(b2, 0.2f, input(), listOf(Cue.UserMessage("Привіт, Софіє!")))
        assertEquals(SofiaClip.WAVE, d.first().gesture?.clip)
        assertEquals(GesturePriority.GREETING, d.first().gesture?.priority)
    }

    @Test fun greetingAndLaughDetection() {
        assertTrue(SofiaBehaviorController.isGreeting("привіт"))
        assertTrue(SofiaBehaviorController.isGreeting("Доброго ранку, сонечко"))
        assertTrue(SofiaBehaviorController.isGreeting("Hey there"))
        assertTrue(SofiaBehaviorController.isGreeting("Привет!"))
        assertFalse(SofiaBehaviorController.isGreeting("Яка сьогодні погода?"))
        assertFalse(SofiaBehaviorController.isGreeting("history of hiking"))
        assertTrue(SofiaBehaviorController.laughs("Хахаха, ти смішний"))
        assertFalse(SofiaBehaviorController.laughs("Добре, зроблю"))
    }

    @Test fun baseStateFollowsConversation() {
        val b = SofiaBehaviorController(all, Random(1), greetOnStart = false)
        assertEquals(SofiaClip.TALKING, step(b, 0.1f, input(speaking = true)).last().base)
        assertEquals(SofiaClip.LISTENING, step(b, 0.1f, input(listening = true)).last().base)
        // Thinking comes from the conversation cues too (home screen has no explicit thinking flag).
        val thinking = step(b, 0.1f, input(), listOf(Cue.ReplyStarted)).last()
        assertEquals(SofiaClip.THINKING, thinking.base)
        assertTrue(thinking.eyeContact < 0.5f)
        val done = step(b, 0.1f, input(), listOf(Cue.ReplyDone("Звісно!", Mood.NEUTRAL))).last()
        assertFalse(done.thinking)
        assertTrue(done.base in setOf(SofiaClip.IDLE, SofiaClip.IDLE_WEIGHT_SHIFT, SofiaClip.IDLE_HANDS_BEHIND))
    }

    @Test fun idleVariesOverTime() {
        val b = SofiaBehaviorController(all, Random(7), greetOnStart = false)
        val bases = step(b, 200f, input()).map { it.base }.toSet()
        assertTrue("idle variants used: $bases", bases.size >= 2)
    }

    @Test fun listeningProducesNodsWithoutOverlap() {
        val b = SofiaBehaviorController(all, Random(5), greetOnStart = false)
        val gestures = step(b, 20f, input(listening = true)).mapNotNull { it.gesture }
        assertTrue(gestures.any { it.clip == SofiaClip.NOD })
        // A running greeting is never interrupted by an ambient gesture.
        val busy = step(b, 20f, input(listening = true), running = GesturePriority.GREETING).mapNotNull { it.gesture }
        assertTrue(busy.isEmpty())
    }

    @Test fun reactionsMatchMood() {
        val b = SofiaBehaviorController(all, Random(2), greetOnStart = false)
        val pouty = step(b, 0.1f, input(), listOf(Cue.ReplyDone("Хм.", Mood.POUTY))).first().gesture
        assertNotNull(pouty)
        assertTrue(pouty!!.clip == SofiaClip.TURN_LEFT || pouty.clip == SofiaClip.TURN_RIGHT)
        val laugh = step(b, 0.1f, input(), listOf(Cue.ReplyDone("Ха-ха, класно!", Mood.HAPPY))).first().gesture
        assertEquals(SofiaClip.LAUGH, laugh?.clip)
    }

    @Test fun missingClipsAreNeverRequested() {
        val b = SofiaBehaviorController(setOf(SofiaClip.IDLE, SofiaClip.TALKING), Random(4))
        val d = step(b, 60f, input(listening = true), listOf(Cue.UserMessage("hello")))
        assertTrue(d.all { it.gesture == null })
        assertTrue(d.all { it.base == SofiaClip.IDLE })
    }

    @Test fun cuesAreSharedBetweenReaders() {
        val start = ConversationCues.latest()
        ConversationCues.emit(Cue.ReplyStarted)
        ConversationCues.emit(Cue.UserMessage("hi"))
        val a = ArrayList<Cue>(); val b = ArrayList<Cue>()
        val sa = ConversationCues.drain(start, a)
        ConversationCues.drain(start, b)
        assertEquals(listOf(Cue.ReplyStarted, Cue.UserMessage("hi")), a)
        assertEquals(a, b)
        val again = ArrayList<Cue>()
        ConversationCues.drain(sa, again)
        assertTrue(again.isEmpty())
    }

    @Test fun lipSyncModeHonestAboutModel() {
        assertEquals(SofiaLipSyncController.Mode.NONE, SofiaLipSyncController(emptySet()).mode)
        assertEquals(SofiaLipSyncController.Mode.JAW, SofiaLipSyncController(setOf(Shape.JAW_OPEN)).mode)
        assertEquals(SofiaLipSyncController.Mode.ARKIT, SofiaLipSyncController(setOf(Shape.JAW_OPEN, Shape.MOUTH_FUNNEL)).mode)
        assertEquals(SofiaLipSyncController.Mode.VISEMES, SofiaLipSyncController(setOf(Shape.V_AA, Shape.V_O)).mode)
        val c = SofiaLipSyncController(emptySet())
        repeat(30) { c.update(1f / 30f, LipFrame(0.8f, Viseme.AA), speaking = true) }
        assertTrue(c.voiceLevel > 0.6f)
        repeat(30) { c.update(1f / 30f, LipFrame(0.8f, Viseme.AA), speaking = false) }
        assertTrue(c.voiceLevel < 0.05f)
    }

    @Test fun bonePoseRoundTripsAndBlends() {
        val rot = Mat4.multiply(Mat4.translation(0.1f, 0.2f, 0.3f), Mat4.rotation(0.3f, 1f, 0.2f, 0.9f))
        val p = BonePose(2)
        p.setFromMatrix(0, rot)
        p.setFromMatrix(1, Mat4.identity())
        val back = FloatArray(16)
        p.toMatrix(0, back)
        for (i in 0 until 16) assertEquals(rot[i], back[i], 1e-4f)
        // Halfway blend of identity towards the rotation = half the angle.
        val q = BonePose(2).also { it.copyFrom(p) }
        val target = BonePose(2).also { it.setFromMatrix(0, Mat4.rotation(0f, 1f, 0f, 1.0f)); it.setFromMatrix(1, Mat4.rotation(0f, 1f, 0f, 1.0f)) }
        q.blendTowards(target, 0.5f, booleanArrayOf(false, true))
        q.toMatrix(1, back)
        val half = Mat4.rotation(0f, 1f, 0f, 0.5f)
        for (i in 0 until 16) assertEquals(half[i], back[i], 1e-3f)
        q.toMatrix(0, back) // masked out: unchanged
        for (i in 0 until 16) assertTrue(abs(rot[i] - back[i]) < 1e-4f)
    }

    @Test fun hairSpringStaysOutOfBodyAndKeepsLength() {
        val head = floatArrayOf(0f, 1.6f, 0f)
        val tail = floatArrayOf(0f, 1.55f, 0.01f) // inside the head sphere
        SpringMath.collide(tail, listOf(head to 0.1f))
        val d = Math.sqrt(((tail[0] - head[0]) * (tail[0] - head[0]) + (tail[1] - head[1]) * (tail[1] - head[1]) + (tail[2] - head[2]) * (tail[2] - head[2])).toDouble())
        assertEquals(0.1, d, 1e-4)
        val root = floatArrayOf(0f, 0f, 0f)
        val t = floatArrayOf(0f, -0.5f, 0f)
        SpringMath.keepLength(root, t, 0.2f)
        assertEquals(-0.2f, t[1], 1e-5f)
    }
}
