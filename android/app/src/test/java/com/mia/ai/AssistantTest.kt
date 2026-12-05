package com.mia.ai

import com.mia.ai.assistant.WakeWordService
import com.mia.ai.phone.ContactMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTest {
    @Test fun wakeWordVariants() {
        assertTrue(WakeWordService.isWakeWord("""{"partial" : "софіє"}"""))
        assertTrue(WakeWordService.isWakeWord("""{"text" : "привіт софія як справи"}"""))
        assertTrue(WakeWordService.isWakeWord("""{"partial" : "софійко"}"""))
        assertFalse(WakeWordService.isWakeWord("""{"partial" : "сів на софу"}"""))
        assertFalse(WakeWordService.isWakeWord("""{"partial" : ""}"""))
        assertTrue(WakeWordService.isWakeWord("""{"partial" : "соня"}"""))
        assertTrue(WakeWordService.isWakeWord("""{"text" : "соню відкрий ютуб"}"""))
        assertFalse(WakeWordService.isWakeWord("""{"partial" : "яке сонце"}"""))
        assertFalse(WakeWordService.isWakeWord("""{"text" : "[unk]"}"""))
    }

    @Test fun quickCommandsAfterTheName() {
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"partial" : "соню закрий"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "софіє вийди"}"""))
        assertEquals(WakeWordService.QuickCommand.BACK, WakeWordService.quickCommand("""{"text" : "соня назад"}"""))
        assertEquals(null, WakeWordService.quickCommand("""{"partial" : "соню"}"""))
        assertEquals(null, WakeWordService.quickCommand("""{"text" : "соню відкрий ютуб"}"""))
    }

    @Test fun wakeGrammarUsesOnlyKnownWords() {
        assertEquals(null, WakeWordService.buildGrammar(null))
        assertEquals(null, WakeWordService.buildGrammar(setOf("привіт")))
        assertEquals("[\"софія\",\"соня\",\"[unk]\"]", WakeWordService.buildGrammar(setOf("софія", "соня", "кіт")))
        assertEquals("[\"соню\",\"закрий\",\"назад\",\"[unk]\"]", WakeWordService.buildGrammar(setOf("соню", "закрий", "назад")))
    }

    @Test fun contactNamesWithUkrainianEndings() {
        assertTrue(ContactMatcher.score("мамі", "Мама") >= 70)
        assertTrue(ContactMatcher.score("Олегу", "Олег Петренко") >= 70)
        assertTrue(ContactMatcher.score("Олег", "Олег Петренко") >= 90)
        assertTrue(ContactMatcher.score("Ірині", "Ірина") >= 70)
        assertFalse(ContactMatcher.score("тато", "Мама") >= 50)
    }
}
