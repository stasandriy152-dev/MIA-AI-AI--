package com.mia.ai

import com.mia.ai.courier.CourierControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CourierTest {
    @Test fun actionsByName() {
        assertEquals(CourierControl.Action.ACCEPT, CourierControl.Action.of("accept"))
        assertEquals(CourierControl.Action.DELIVERED, CourierControl.Action.of("DELIVERED"))
        assertEquals(CourierControl.Action.ARRIVED, CourierControl.Action.of("я на місці"))
        assertEquals(null, CourierControl.Action.of("fly"))
    }

    @Test fun normalisesButtonLabels() {
        assertEquals(CourierControl.norm("Прийняти"), CourierControl.norm("  ПРИЙНЯТИ! "))
        assertEquals(CourierControl.norm("Я на місці"), CourierControl.norm("я на місці"))
    }

    @Test fun readsAnOfferAloud() {
        val s = CourierControl.describeOffer("Glovo Couriers", listOf(
            "Нове замовлення", "85,50 ₴", "3,2 км", "Забрати:", "McDonald's, вул. Хрещатик 19", "Доставити:", "вул. Саксаганського 41, кв. 7",
        ))
        assertTrue(s, s.startsWith("Нове замовлення в Glovo."))
        assertTrue(s, "85,50 гривень" in s)
        assertTrue(s, "3,2 кілометра" in s)
        assertTrue(s, "Звідки: McDonald's, вул. Хрещатик 19" in s)
        assertTrue(s, "Куди: вул. Саксаганського 41, кв. 7" in s)
        assertTrue(s, s.endsWith("Скажи «Соню, бери», щоб прийняти."))
    }

    @Test fun offerWithoutLabelsUsesTheTwoAddresses() {
        val s = CourierControl.describeOffer("Bolt Courier", listOf("120 грн", "ул. Ленина 5", "просп. Перемоги 10", "900 м"))
        assertTrue(s, "Нове замовлення в Bolt." in s)
        assertTrue(s, "120 гривень" in s)
        assertTrue(s, "900 метрів" in s)
        assertTrue(s, "Звідки: ул. Ленина 5" in s)
        assertTrue(s, "Куди: просп. Перемоги 10" in s)
    }

    private val accept = CourierControl.Action.ACCEPT.words
    private fun score(label: String, a: CourierControl.Action) = CourierControl.labelScore(label, a.words)

    @Test fun findsTheAcceptButton() {
        assertEquals(100, CourierControl.labelScore("Прийняти", accept))
        assertEquals(100, CourierControl.labelScore("ПРИЙНЯТИ 0:15", accept))
        assertEquals(100, CourierControl.labelScore("Accept", accept))
        assertEquals(100, CourierControl.labelScore("Принять заказ", accept))
        assertTrue(CourierControl.labelScore("Прийняти замовлення (12 с)", accept) >= 70)
        assertTrue(CourierControl.labelScore("Swipe to accept", accept) >= 50)
    }

    @Test fun doesNotTakeOtherButtonsForAccept() {
        assertEquals(0, CourierControl.labelScore("Взяти перерву", accept))
        assertEquals(0, CourierControl.labelScore("Відхилити", accept))
        assertEquals(0, CourierControl.labelScore("Замовлення прийнято. Їдьте до закладу і заберіть замовлення якомога швидше", accept))
        assertEquals(0, score("Start navigation", CourierControl.Action.ONLINE))
        assertEquals(0, score("Так, вийти з акаунта", CourierControl.Action.CONFIRM))
    }

    @Test fun otherCourierButtons() {
        assertEquals(100, score("Я на місці", CourierControl.Action.ARRIVED))
        assertEquals(100, score("I'm here", CourierControl.Action.ARRIVED))
        assertEquals(100, score("Доставлено", CourierControl.Action.DELIVERED))
        assertTrue(score("Complete delivery", CourierControl.Action.DELIVERED) >= 70)
        assertEquals(100, score("Почати навігацію", CourierControl.Action.NAVIGATE))
        assertEquals(100, score("Зателефонувати", CourierControl.Action.CALL))
        assertEquals(CourierControl.key("Прийняти 0:15"), CourierControl.key("Прийняти 0:09"))
    }

    @Test fun boltShiftButtons() {
        assertEquals(100, score("Вийти онлайн", CourierControl.Action.ONLINE))
        assertEquals(100, score("Вийти з сесії", CourierControl.Action.OFFLINE))
        assertEquals(100, score("Підтвердити", CourierControl.Action.CONFIRM))
        assertEquals(100, score("OK", CourierControl.Action.CONFIRM))
        assertEquals(0, score("Вийти з сесії", CourierControl.Action.ONLINE))
        assertEquals(0, score("Вийти онлайн", CourierControl.Action.OFFLINE))
    }
}
