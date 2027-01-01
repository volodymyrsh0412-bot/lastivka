package ua.lastivka.core

import java.util.Calendar
import kotlin.test.Test
import kotlin.test.assertEquals

/** Частина А3–А4: порядок частин сповіщення і рядка чату. Без сервера. */
class ReadOrderTest {
    private val now = Calendar.getInstance().apply { set(2027, 0, 1, 14, 25, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private val at1420 = Calendar.getInstance().apply { set(2027, 0, 1, 14, 20, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private val vals = mapOf("name" to "Володимир", "text" to "Привіт, як справи?", "title" to "Родина")

    @Test fun examplesFromTheTask() {
        val timeFirst = ReadOrder(listOf("time" to true, "name" to true, "text" to true, "date" to false, "title" to false))
        assertEquals("О 14:20. Від: Володимир: Привіт, як справи?", Phrase.compose(timeFirst, TimeStyle(fromWord = true), vals, at1420, now))
        val textFirst = ReadOrder(listOf("name" to true, "text" to true, "date" to true, "time" to true, "title" to false))
        assertEquals("Від: Володимир: Привіт, як справи? Сьогодні о 14:20", Phrase.compose(textFirst, TimeStyle(fromWord = true), vals, at1420, now))
    }

    @Test fun relativeTimeAndDates() {
        val o = ReadOrder(listOf("name" to true, "time" to true))
        assertEquals("Володимир. 5 хвилин тому", Phrase.compose(o, TimeStyle(relative = true), vals, at1420, now))
        val d = ReadOrder(listOf("date" to true))
        assertEquals("1 січня", Phrase.compose(d, TimeStyle(dateWords = false), vals, at1420, now))
        assertEquals("Вчора", Phrase.compose(d, TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("21 хвилину", "21 " + Phrase.plural(21, "хвилину", "хвилини", "хвилин"))
        assertEquals("хвилин", Phrase.plural(12, "хвилину", "хвилини", "хвилин"))
    }

    @Test fun moveToggleAndStore() {
        var o = ReadOrder.notifDefault("direct")
        o = o.move("text", -1).toggle("time", true)
        assertEquals(listOf("text", "name", "time"), o.enabled)
        val back = ReadOrder.decode(o.encode(), ReadOrder.NOTIF_PARTS, ReadOrder.notifDefault("direct"))
        assertEquals(o, back)
        assertEquals(o, o.move("text", -1)) // вище першого нікуди
        assertEquals(TimeStyle(false, true, true), TimeStyle.decode(TimeStyle(false, true, true).encode()))
    }
}
