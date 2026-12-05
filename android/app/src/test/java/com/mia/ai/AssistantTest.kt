package com.mia.ai

import com.mia.ai.assistant.WakeWordService
import com.mia.ai.phone.ContactMatcher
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
    }

    @Test fun contactNamesWithUkrainianEndings() {
        assertTrue(ContactMatcher.score("мамі", "Мама") >= 70)
        assertTrue(ContactMatcher.score("Олегу", "Олег Петренко") >= 70)
        assertTrue(ContactMatcher.score("Олег", "Олег Петренко") >= 90)
        assertTrue(ContactMatcher.score("Ірині", "Ірина") >= 70)
        assertFalse(ContactMatcher.score("тато", "Мама") >= 50)
    }
}
