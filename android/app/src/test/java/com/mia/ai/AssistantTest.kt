package com.mia.ai

import com.mia.ai.assistant.Voiceprint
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

    @Test fun moreFormsOfHerName() {
        for (t in listOf("сонь вийди з телеграму", "привіт сонь", "сонечко", "софі відкрий ютуб", "сонька", "соні"))
            assertTrue(t, WakeWordService.isWakeWord("""{"text" : "$t"}"""))
        for (t in listOf("сон", "сонний ранок", "софа", "сонця нема"))
            assertFalse(t, WakeWordService.isWakeWord("""{"text" : "$t"}"""))
    }

    @Test fun musicCommandsOverPlayingMusic() {
        val q = WakeWordService.Companion
        assertEquals(WakeWordService.QuickCommand.PAUSE, q.quickCommand("""{"text" : "соню пауза"}"""))
        assertEquals(WakeWordService.QuickCommand.PAUSE, q.quickCommand("""{"text" : "соню стоп"}"""))
        assertEquals(WakeWordService.QuickCommand.NEXT, q.quickCommand("""{"text" : "соню далі"}"""))
        assertEquals(WakeWordService.QuickCommand.NEXT, q.quickCommand("""{"text" : "соню наступна"}"""))
        assertEquals(WakeWordService.QuickCommand.LOUDER, q.quickCommand("""{"text" : "соню гучніше"}"""))
        assertEquals(WakeWordService.QuickCommand.QUIETER, q.quickCommand("""{"text" : "соню тихіше"}"""))
        assertEquals(WakeWordService.QuickCommand.PLAY, q.quickCommand("""{"text" : "соню продовжи"}"""))
        assertTrue(q.commandRightAfterName("""{"text" : "соню пауза"}"""))
        assertFalse(q.commandRightAfterName("""{"text" : "пауза [unk] [unk] [unk] [unk] [unk] [unk] соню"}"""))
        assertEquals(null, q.quickCommand("""{"text" : "соню постав будильник"}"""))
    }

    @Test fun leavingAnAppInOtherWords() {
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "сонь вийди з телеграму"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "соня зайди на робочий стіл"}"""))
    }

    @Test fun wakeAudioRingKeepsTheLatestSpeech() {
        val ring = com.mia.ai.assistant.PcmRing(8)
        ring.write(byteArrayOf(1, 2, 3, 4, 5, 6), 6)
        ring.write(byteArrayOf(7, 8, 9, 10), 4)
        assertEquals(10L, ring.total)
        assertEquals(listOf<Byte>(3, 4, 5, 6, 7, 8, 9, 10), ring.read(0).toList())
        assertEquals(listOf<Byte>(7, 8, 9, 10), ring.read(6).toList())
    }

    @Test fun resamplesWakeAudioForTheCall() {
        val pcm = ByteArray(16_000 * 2) // 1 s at 16 kHz
        assertEquals(24_000 * 2, com.mia.ai.assistant.resamplePcm16(pcm, 16_000, 24_000).size)
        assertTrue(com.mia.ai.assistant.resamplePcm16(pcm, 16_000, 16_000) === pcm)
    }

    @Test fun quickCommandsAfterTheName() {
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"partial" : "соню закрий"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "софіє вийди"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "соню на головний екран"}"""))
        assertEquals(WakeWordService.QuickCommand.BACK, WakeWordService.quickCommand("""{"text" : "соня назад"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "соню закривай"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "соню сховай це"}"""))
        assertEquals(WakeWordService.QuickCommand.HOME, WakeWordService.quickCommand("""{"text" : "соня закрой"}"""))
        assertEquals(null, WakeWordService.quickCommand("""{"partial" : "соню"}"""))
        assertEquals(WakeWordService.QuickCommand.SLEEP, WakeWordService.quickCommand("""{"text" : "соню не слухай"}"""))
        assertEquals(WakeWordService.QuickCommand.SLEEP, WakeWordService.quickCommand("""{"text" : "соню спи"}"""))
        assertEquals(WakeWordService.QuickCommand.SLEEP, WakeWordService.quickCommand("""{"text" : "соню помовч"}"""))
        assertEquals(WakeWordService.QuickCommand.WAKE, WakeWordService.quickCommand("""{"text" : "соню прокинься"}"""))
        assertEquals(WakeWordService.QuickCommand.WAKE, WakeWordService.quickCommand("""{"text" : "соню слухай"}"""))
        assertEquals(null, WakeWordService.quickCommand("""{"text" : "соню відкрий ютуб"}"""))
    }

    @Test fun wakingUpFromSleep() {
        assertTrue(WakeWordService.wakesUp("""{"text" : "соня прокинься"}"""))
        assertTrue(WakeWordService.wakesUp("""{"text" : "соня прокинся"}"""))
        assertTrue(WakeWordService.wakesUp("""{"text" : "соню соню"}"""))
        assertTrue(WakeWordService.wakesUp("""{"text" : "соню слухай"}"""))
        assertFalse(WakeWordService.wakesUp("""{"text" : "соню"}"""))
        assertFalse(WakeWordService.wakesUp("""{"text" : "соню відкрий ютуб"}"""))
        assertEquals(52, Voiceprint.spkFrames("""{"spk" : [0.1], "spk_frames" : 52, "text" : "соню"}"""))
        assertEquals(0, Voiceprint.spkFrames("""{"text" : "соню"}"""))
    }

    @Test fun wakeGrammarUsesOnlyKnownWords() {
        assertEquals(null, WakeWordService.buildGrammar(null))
        assertEquals(null, WakeWordService.buildGrammar(setOf("привіт")))
        assertEquals("[\"софія\",\"соня\",\"[unk]\"]", WakeWordService.buildGrammar(setOf("софія", "соня", "кіт")))
        assertEquals("[\"соню\",\"закрий\",\"назад\",\"[unk]\"]", WakeWordService.buildGrammar(setOf("соню", "закрий", "назад")))
    }

    @Test fun voiceprintMatchesOnlyASimilarVoice() {
        val v = Voiceprint.parseSpk("""{"spk" : [ ${(1..32).joinToString(", ") { "0.$it" }} ], "spk_frames" : 40, "text" : "соню"}""")
        assertEquals(32, v?.size)
        assertEquals(null, Voiceprint.parseSpk("""{"text" : "соню"}"""))
        val me = listOf(floatArrayOf(1f, 0.1f, 0f), floatArrayOf(0.9f, 0f, 0.1f), floatArrayOf(1f, 0f, 0f))
        val print = Voiceprint.fromSamples(me)
        assertTrue(Voiceprint.matches(print, floatArrayOf(0.95f, 0.05f, 0.05f)))
        assertFalse(Voiceprint.matches(print, floatArrayOf(0f, 1f, 0f)))
        assertTrue(print.threshold in 0.2f..0.4f)
    }

    @Test fun contactNamesWithUkrainianEndings() {
        assertTrue(ContactMatcher.score("мамі", "Мама") >= 70)
        assertTrue(ContactMatcher.score("Олегу", "Олег Петренко") >= 70)
        assertTrue(ContactMatcher.score("Олег", "Олег Петренко") >= 90)
        assertTrue(ContactMatcher.score("Ірині", "Ірина") >= 70)
        assertFalse(ContactMatcher.score("тато", "Мама") >= 50)
    }

    @Test fun courierQuickCommands() {
        assertEquals(WakeWordService.QuickCommand.ACCEPT, WakeWordService.quickCommand("""{"text" : "соню бери"}"""))
        assertEquals(WakeWordService.QuickCommand.ACCEPT, WakeWordService.quickCommand("""{"text" : "соня прийми"}"""))
        assertEquals(WakeWordService.QuickCommand.DELIVERED, WakeWordService.quickCommand("""{"text" : "соню доставлено"}"""))
    }

    @Test fun phoneActionsOnlyRightAfterTheName() {
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "соню закрий"}"""))
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "сонь вийди з телеграму"}"""))
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "соню на головний екран"}"""))
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "соня зайди на робочий стіл"}"""))
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "соню бери"}"""))
        assertTrue(WakeWordService.commandRightAfterName("""{"text" : "[unk] соню закрий"}"""))
        // A stray word in a long phrase, or no name before it: a voice call, not "home".
        assertFalse(WakeWordService.commandRightAfterName("""{"text" : "закрий соню"}"""))
        assertFalse(WakeWordService.commandRightAfterName("""{"text" : "соню я тобі хотів сказати що там на екран"}"""))
        assertFalse(WakeWordService.commandRightAfterName("""{"text" : "екран стіл"}"""))
    }
}
