package com.mia.ai

import com.mia.ai.wallpaper.PoseInfo
import com.mia.ai.wallpaper.SofiaPoseDirector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PoseDirectorTest {
    private val poses = listOf(
        PoseInfo("lean_1", "lean", true, true), PoseInfo("lean_2", "lean", true, true), PoseInfo("lean_3", "lean", true, true),
        PoseInfo("reach_1", "reach", false, true), PoseInfo("reach_2", "reach", true, true),
        PoseInfo("teddy", "teddy", true, true), PoseInfo("hoodie", "hoodie", true, true),
    )

    private fun director() = SofiaPoseDirector(poses, Random(7), startId = "lean_1")

    private fun SofiaPoseDirector.run(seconds: Float, step: Float = 1f / 30f) {
        var t = 0f
        while (t < seconds) { update(step); t += step }
    }

    @Test fun startsInTheRequestedPoseWithoutFading() {
        val d = director()
        assertEquals("lean_1", d.view.current)
        assertNull(d.view.next)
    }

    @Test fun tapElsewhereChangesPoseWithAShortFade() {
        val d = director()
        assertTrue(d.onTapElsewhere())
        val target = d.view.next
        assertNotEquals(null, target)
        d.run(SofiaPoseDirector.FADE_USER + 0.1f)
        assertEquals(target, d.view.current)
        assertNull(d.view.next)
    }

    @Test fun tapsTooCloseTogetherAreIgnored() {
        val d = director()
        assertTrue(d.onTapElsewhere())
        d.update(0.2f)
        assertFalse(d.onTapElsewhere())
    }

    @Test fun faceTapDoesNotChangePose() {
        val d = director()
        assertTrue(d.onTapFace())
        d.run(1f)
        assertEquals("lean_1", d.view.current)
    }

    @Test fun touchOffIgnoresTaps() {
        val d = director(); d.touchEnabled = false
        assertFalse(d.onTapElsewhere()); assertFalse(d.onTapFace()); assertFalse(d.onDoubleTap())
    }

    @Test fun doubleTapGreetsThenReturns() {
        val d = director()
        assertTrue(d.onDoubleTap())
        assertEquals("reach_1", d.view.next)
        d.run(SofiaPoseDirector.FADE_USER + 0.1f)
        assertEquals("reach_1", d.view.current)
        d.run(d.greetingHoldS + 2 * SofiaPoseDirector.FADE_USER + 0.5f)
        assertEquals("lean_1", d.view.current)
    }

    @Test fun neverTwoChangesAtOnceAndAUserRequestWaits() {
        val d = director()
        d.onTapElsewhere()
        d.update(1f / 30f)
        val first = d.view.next
        d.update(1f) // past the cooldown
        assertTrue(d.isFading || d.view.current == first)
        assertTrue(d.onTapElsewhere())
        // still showing exactly one transition at a time
        assertTrue(d.view.next == null || d.view.next != d.view.current)
    }

    @Test fun automaticChangesHappenAndRespectTheEnabledSet() {
        val d = director(); d.autoIntervalS = 10f
        d.setEnabled(setOf("teddy", "hoodie"))
        d.run(60f)
        assertTrue(d.view.current in setOf("teddy", "hoodie"))
        val seen = HashSet<String>()
        repeat(40) { d.run(5f); seen += d.view.current }
        assertTrue(seen.all { it in setOf("teddy", "hoodie") })
        assertEquals(2, seen.size)
    }

    @Test fun autoOffKeepsThePose() {
        val d = director(); d.autoEnabled = false; d.autoIntervalS = 5f
        d.run(120f)
        assertEquals("lean_1", d.view.current)
    }

    @Test fun sceneMovesStayInTheGroup() {
        val d = director(); d.autoIntervalS = 0f
        val seen = HashSet<String>()
        repeat(60) { d.run(3f); seen += d.view.current }
        assertTrue(seen.size > 1)
        assertTrue(seen.all { it.startsWith("lean") })
    }

    private val talkPoses = listOf(
        PoseInfo("lean_1", "lean", true, true, canTalk = true), PoseInfo("lean_2", "lean", true, true, canTalk = true),
        PoseInfo("shy", "shy", true, false, canTalk = false), PoseInfo("teddy", "teddy", true, true, canTalk = true),
    )

    @Test fun conversationKeepsThePoseAndIgnoresTaps() {
        val d = SofiaPoseDirector(talkPoses, Random(3), startId = "lean_1")
        d.setConversation(true)
        assertTrue(d.inConversation)
        assertNull(d.view.next)
        d.run(1f)
        assertTrue(d.onTapElsewhere())
        assertNull(d.view.next)
        assertFalse(d.onDoubleTap())
        d.run(300f)
        assertEquals("lean_1", d.view.current)
        assertNull(d.view.next)
    }

    @Test fun conversationMovesAwayFromAPoseThatCannotTalk() {
        val d = SofiaPoseDirector(talkPoses, Random(3), startId = "shy")
        d.setConversation(true)
        assertNotEquals(null, d.view.next)
        d.run(3f)
        assertNotEquals("shy", d.view.current)
        assertNull(d.view.next)
        d.run(120f)
        assertNotEquals("shy", d.view.current)
    }

    @Test fun automaticChangesResumeAfterTheConversation() {
        val d = SofiaPoseDirector(talkPoses, Random(3), startId = "lean_1")
        d.autoIntervalS = 20f
        d.setConversation(true); d.run(100f)
        assertEquals("lean_1", d.view.current)
        d.setConversation(false)
        var changed = false
        repeat(30 * 60) { d.update(1f / 30f); if (d.view.current != "lean_1" || d.view.next != null) changed = true }
        assertTrue(changed)
    }

    @Test fun conversationPrefersRealTalkingPhotos() {
        val ps = talkPoses + PoseInfo("reach_talk", "reach", false, true, canTalk = true, realMouth = true)
        val d = SofiaPoseDirector(ps, Random(5), startId = "lean_1")
        d.setConversation(true); d.run(3f)
        assertEquals("reach_talk", d.view.current)
        // switched off in settings: she stays in a pose that can talk
        val d2 = SofiaPoseDirector(ps, Random(5), startId = "lean_1")
        d2.setEnabled(setOf("lean_1", "lean_2", "teddy"))
        d2.setConversation(true); d2.run(3f)
        assertEquals("lean_1", d2.view.current)
    }
}
