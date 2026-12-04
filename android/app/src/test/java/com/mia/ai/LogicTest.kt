package com.mia.ai

import com.mia.ai.ai.Mood
import com.mia.ai.ai.MoodParser
import com.mia.ai.data.settings.ApiMode
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.voice.TextForSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodParserTest {
    @Test fun parsesLeadingTag() {
        val p = MoodParser.parse("[mood:flirty] Привіт, сонечко!")
        assertEquals(Mood.FLIRTY, p.mood)
        assertEquals("Привіт, сонечко!", p.text)
        assertFalse(p.pending)
    }

    @Test fun hidesPartialTagWhileStreaming() {
        assertTrue(MoodParser.parse("[mo").pending)
        assertTrue(MoodParser.parse("[mood:hap").pending)
        assertEquals("", MoodParser.parse("[mood:hap").text)
    }

    @Test fun textWithoutTagPassesThrough() {
        val p = MoodParser.parse("Просто текст")
        assertNull(p.mood)
        assertEquals("Просто текст", p.text)
    }

    @Test fun unknownMoodFallsBackToNeutral() {
        assertEquals(Mood.NEUTRAL, MoodParser.parse("[mood:angry] hm").mood)
    }

    @Test fun strayTagIsRemoved() {
        assertEquals("Hi there", MoodParser.parse("Hi [mood:happy] there").text)
    }
}

class TextForSpeechTest {
    @Test fun removesEmojiMarkdownAndUrls() {
        assertEquals("Привіт! Як ти?", TextForSpeech.clean("**Привіт!** 😊 Як ти? https://x.com/a"))
    }

    @Test fun chunksLongText() {
        val text = (1..50).joinToString(" ") { "Речення номер $it." }
        val parts = TextForSpeech.chunks(text, 100)
        assertTrue(parts.all { it.length <= 100 })
        assertEquals(text.replace(" ", ""), parts.joinToString("").replace(" ", ""))
    }
}

class AppSettingsTest {
    @Test fun backendUrlGetsV1Suffix() {
        assertEquals("https://mia.example.com/v1", AppSettings(baseUrl = "https://mia.example.com/").apiBase)
        assertEquals("https://mia.example.com/v1", AppSettings(baseUrl = "https://mia.example.com/v1").apiBase)
        assertEquals("http://h:1234/api", AppSettings(apiMode = ApiMode.DIRECT, baseUrl = "http://h:1234/api/").apiBase)
    }

    @Test fun configuredRequiresTokenInBackendMode() {
        assertFalse(AppSettings(baseUrl = "https://x").isConfigured)
        assertTrue(AppSettings(baseUrl = "https://x", hasAccessToken = true).isConfigured)
        assertTrue(AppSettings(apiMode = ApiMode.DIRECT, baseUrl = "http://x").isConfigured)
    }

    @Test fun quietHoursAcrossMidnight() {
        val s = AppSettings(quietStartMinutes = 23 * 60, quietEndMinutes = 8 * 60)
        assertTrue(s.isQuietTime(23 * 60 + 30))
        assertTrue(s.isQuietTime(3 * 60))
        assertFalse(s.isQuietTime(12 * 60))
        assertFalse(s.isQuietTime(8 * 60))
    }
}
