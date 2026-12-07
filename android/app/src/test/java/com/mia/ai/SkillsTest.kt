package com.mia.ai

import com.mia.ai.ai.Mood
import com.mia.ai.data.db.ReminderRepeat
import com.mia.ai.phone.PhoneActions
import com.mia.ai.skills.SofiaSkills
import com.mia.ai.skills.VoiceMood
import com.mia.ai.skills.Weather
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SkillsTest {
    @Test fun moodFromVoiceReply() {
        assertEquals(Mood.HAPPY, VoiceMood.detect("Ха-ха, це чудово!"))
        assertEquals(Mood.SAD, VoiceMood.detect("Ой, мені так шкода, тримайся"))
        assertEquals(Mood.SURPRISED, VoiceMood.detect("Ого! Серйозно?"))
        assertEquals(Mood.FLIRTY, VoiceMood.detect("Я теж скучила, коханий"))
        assertEquals(Mood.NEUTRAL, VoiceMood.detect("Відкриваю ютуб."))
        assertEquals(Mood.NEUTRAL, VoiceMood.detect(""))
    }

    @Test fun yearlyReminderMovesToNextYear() {
        val cal = Calendar.getInstance().apply { set(2020, Calendar.MARCH, 14, 9, 0, 0) }
        val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 6, 12, 0, 0) }.timeInMillis
        val next = Calendar.getInstance().apply { timeInMillis = ReminderRepeat.next(ReminderRepeat.YEARLY, cal.timeInMillis, now)!! }
        assertEquals(2027, next.get(Calendar.YEAR))
        assertEquals(Calendar.MARCH, next.get(Calendar.MONTH))
        assertEquals(14, next.get(Calendar.DAY_OF_MONTH))
        assertNull(ReminderRepeat.next(ReminderRepeat.NONE, cal.timeInMillis, now))
        val daily = ReminderRepeat.next("daily", now - 3_600_000, now)!!
        assertTrue(daily > now && daily - now <= 86_400_000)
        assertEquals(ReminderRepeat.NONE, ReminderRepeat.normalize("sometimes"))
    }

    @Test fun reminderTimesAndMatching() {
        assertNotNull(SofiaSkills.parseTime("2026-12-07T09:30"))
        assertNotNull(SofiaSkills.parseTime("2026-12-07 09:30"))
        assertNotNull(SofiaSkills.parseTime("2026-03-14"))
        assertNull(SofiaSkills.parseTime("завтра"))
        assertTrue(SofiaSkills.similarity("день народження мами", "Мамин день народження 14 березня") > 0.5)
        assertEquals(0.0, SofiaSkills.similarity("кіно", "Купити молоко"), 0.0)
    }

    @Test fun toolsAreOfferedOnce() {
        val names = PhoneActions.TOOLS.map { it.name }
        assertEquals(names.size, names.toSet().size)
        assertTrue(SofiaSkills.TOOL_BRIEFING in names && SofiaSkills.TOOL_CAMERA in names && PhoneActions.TOOL_OPEN_APP in names)
        assertEquals("clear sky", Weather.describe(0))
        assertEquals("snow", Weather.describe(73))
    }

    @Test fun musicAppsByName() {
        assertEquals("soundcloud", com.mia.ai.skills.MusicPlayer.byName("саундклауд")?.id)
        assertEquals("soundcloud", com.mia.ai.skills.MusicPlayer.byName("SoundCloud")?.id)
        assertEquals("youtube_music", com.mia.ai.skills.MusicPlayer.byName("ютуб музика")?.id)
        assertEquals("youtube", com.mia.ai.skills.MusicPlayer.byName("ютуб")?.id)
        assertEquals(null, com.mia.ai.skills.MusicPlayer.byName("Океан Ельзи"))
        assertTrue(com.mia.ai.skills.MusicPlayer.isLikes("мої лайки"))
    }
}
