package com.mia.ai

import com.mia.ai.phone.ContactMatcher
import com.mia.ai.phone.PhoneComms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessengerCallsTest {
    @Test fun messengerFromSpokenApp() {
        assertEquals(PhoneComms.Messenger.TELEGRAM, PhoneComms.Messenger.of("telegram"))
        assertEquals(PhoneComms.Messenger.TELEGRAM, PhoneComms.Messenger.of("в телеграмі"))
        assertEquals(PhoneComms.Messenger.TELEGRAM, PhoneComms.Messenger.of("Сашку в Телеграм"))
        assertEquals(PhoneComms.Messenger.VIBER, PhoneComms.Messenger.of("у вайбері"))
        assertEquals(PhoneComms.Messenger.WHATSAPP, PhoneComms.Messenger.of("ватсап"))
        assertEquals(PhoneComms.Messenger.WHATSAPP, PhoneComms.Messenger.of("WhatsApp"))
        assertNull(PhoneComms.Messenger.of("phone"))
        assertNull(PhoneComms.Messenger.of(""))
        assertNull(PhoneComms.Messenger.of("Stgeorge"))
    }

    @Test fun appWordsLeaveTheName() {
        assertEquals("Сашку", PhoneComms.stripAppWords("Сашку в телеграмі"))
        assertEquals("Олегу", PhoneComms.stripAppWords("Олегу у вайбер"))
        assertEquals("мамі", PhoneComms.stripAppWords("мамі по відео"))
        assertEquals("Тетяна", PhoneComms.stripAppWords("Тетяна"))
    }

    @Test fun rowKinds() {
        assertEquals(PhoneComms.RowKind.CALL, PhoneComms.kindOf("vnd.android.cursor.item/vnd.org.telegram.messenger.android.call"))
        assertEquals(PhoneComms.RowKind.VIDEO, PhoneComms.kindOf("vnd.android.cursor.item/vnd.org.telegram.messenger.android.call.video"))
        assertEquals(PhoneComms.RowKind.MESSAGE, PhoneComms.kindOf("vnd.android.cursor.item/vnd.org.telegram.messenger.android.profile"))
        assertEquals(PhoneComms.RowKind.CALL, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.whatsapp.voip.call"))
        assertEquals(PhoneComms.RowKind.VIDEO, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.whatsapp.video.call"))
        assertEquals(PhoneComms.RowKind.MESSAGE, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.whatsapp.profile"))
        assertEquals(PhoneComms.RowKind.CALL, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.viber.voip.viber_number_call"))
        assertEquals(PhoneComms.RowKind.MESSAGE, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.viber.voip.viber_number_message"))
        assertEquals(PhoneComms.RowKind.OTHER, PhoneComms.kindOf("vnd.android.cursor.item/vnd.com.viber.voip.viber_out_call_viber"))
    }

    @Test fun ukrainianNumbers() {
        assertEquals("380671234567", PhoneComms.internationalNumber("067 123-45-67"))
        assertEquals("380671234567", PhoneComms.internationalNumber("+380 (67) 123 45 67"))
        assertEquals("380671234567", PhoneComms.internationalNumber("80671234567"))
        assertEquals("48123456789", PhoneComms.internationalNumber("+48 123 456 789"))
        assertTrue(PhoneComms.looksLikeNumber("067 123 45 67"))
        assertFalse(PhoneComms.looksLikeNumber("Сашко"))
    }

    @Test fun declinedAndPetNames() {
        assertTrue(ContactMatcher.score("Сашку", "Саша") >= 50)
        assertTrue(ContactMatcher.score("Сашці", "Саша") >= 50)
        assertTrue(ContactMatcher.score("Сашку", "Сашко") >= 50)
        assertTrue(ContactMatcher.score("Сашку", "Sasha") >= 50)
        assertTrue(ContactMatcher.score("Вові", "Вова Коваль") >= 50)
        assertFalse(ContactMatcher.score("Олегу", "Ольга") >= 50)
        assertFalse(ContactMatcher.score("тато", "Мама") >= 50)
        assertFalse(ContactMatcher.score("Сашку", "Марина") >= 50)
    }
}
