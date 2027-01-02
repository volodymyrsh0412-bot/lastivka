package ua.lastivka.core

import java.util.Calendar
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 11.6: слова ядра з таблиць мов; нова мова — один файл; без речення — англійське. */
class WordsTest {
    private val now = Calendar.getInstance().apply { set(2027, 0, 1, 14, 25, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private val at1420 = Calendar.getInstance().apply { set(2027, 0, 1, 14, 20, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private val vals = mapOf("name" to "Anna", "text" to "Hej", "title" to "Rodzina")

    @AfterTest fun back() { Words.lang = "uk" }

    @Test fun allLanguagesHaveTheSameKeys() {
        val en = Words.table("en")!!.words.keys.map { it.substringBefore('.') }.toSet()
        for (l in listOf("uk", "ru", "pl", "de") + NEW.keys) {
            val t = Words.table(l)!!
            assertEquals(en, t.words.keys.map { it.substringBefore('.') }.toSet(), "мова $l")
            for (n in listOf(1, 2, 5, 12, 21, 22, 25, 101)) for (k in listOf("min_ago", "hour_ago", "ttl_days", "ttl_weeks")) {
                assertTrue(t.words.containsKey("$k.${t.plural(n)}") || t.words.containsKey("$k.other"), "$l $k $n")
            }
        }
        assertEquals(null, Words.table("xx"))
    }

    @Test fun polishAndGerman() {
        Words.lang = "pl"
        assertEquals("Anna. 5 minut temu", Phrase.compose(ReadOrder(listOf("name" to true, "time" to true)), TimeStyle(relative = true), vals, at1420, now))
        assertEquals("22 minuty temu", wn("min_ago", 22))
        assertEquals("1 minutę temu", wn("min_ago", 1))
        assertEquals("1 stycznia", Phrase.date(at1420, now, false))
        assertEquals("Wczoraj", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("O 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
        Words.lang = "de"
        assertEquals("vor 5 Minuten", Phrase.time(at1420, now, true))
        assertEquals("1. Januar", Phrase.date(at1420, now, false))
        assertEquals("Von: Anna: Hej", Phrase.compose(ReadOrder(listOf("name" to true, "text" to true)), TimeStyle(fromWord = true), vals, at1420, now))
    }

    /**
     * 13: нові мови. Для кожної — очікувана форма числа (CLDR) для 0, 1, 2, 5, 11, 21, 22, 101.
     * Мова потрапляє сюди, коли її переклад готовий.
     */
    private val NEW = linkedMapOf(
        "be" to listOf("many", "one", "few", "many", "many", "one", "few", "one"),
        "lt" to listOf("other", "one", "few", "few", "other", "one", "few", "one"),
        "lv" to listOf("zero", "one", "other", "other", "zero", "one", "other", "one"),
        "et" to listOf("other", "one", "other", "other", "other", "other", "other", "other"),
        "cs" to listOf("other", "one", "few", "other", "other", "other", "other", "other"),
        "sk" to listOf("other", "one", "few", "other", "other", "other", "other", "other"),
        "sl" to listOf("other", "one", "two", "other", "other", "other", "other", "one"),
        "hr" to listOf("other", "one", "few", "other", "other", "one", "few", "one"),
        "mk" to listOf("other", "one", "other", "other", "other", "one", "other", "one"),
    )
    private val nums = listOf(0, 1, 2, 5, 11, 21, 22, 101)

    @Test fun newLanguagesPluralForms() {
        for ((l, exp) in NEW) {
            val t = Words.table(l)!!
            assertEquals(exp, nums.map { t.plural(it) }, "мова $l")
            // Для кожної форми є речення (або загальне .other).
            for (n in nums) for (k in listOf("min_ago", "hour_ago", "ttl_days", "ttl_weeks", "ttl_hours", "ttl_min")) {
                assertTrue(t.words.containsKey("$k.${t.plural(n)}") || t.words.containsKey("$k.other"), "$l $k $n")
            }
        }
    }

    @Test fun belarusian() {
        Words.lang = "be"
        assertEquals("22 хвіліны таму", wn("min_ago", 22))
        assertEquals("1 хвіліну таму", wn("min_ago", 1))
        assertEquals("11 хвілін таму", wn("min_ago", 11))
        assertEquals("1 студзеня", Phrase.date(at1420, now, false))
        assertEquals("Учора", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("А 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun lithuanian() {
        Words.lang = "lt"
        assertEquals("prieš 22 minutes", wn("min_ago", 22))
        assertEquals("prieš 11 minučių", wn("min_ago", 11))
        assertEquals("prieš 21 minutę", wn("min_ago", 21))
        assertEquals("sausio 1", Phrase.date(at1420, now, false))
        assertEquals("Vakar", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun latvian() {
        Words.lang = "lv"
        assertEquals("pirms 22 minūtēm", wn("min_ago", 22))
        assertEquals("pirms 21 minūtes", wn("min_ago", 21))
        assertEquals("pirms 11 minūtēm", wn("min_ago", 11))
        assertEquals("1. janvāris", Phrase.date(at1420, now, false))
        assertEquals("Vakar", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("Pulksten 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun estonian() {
        Words.lang = "et"
        assertEquals("22 minutit tagasi", wn("min_ago", 22))
        assertEquals("1 minut tagasi", wn("min_ago", 1))
        assertEquals("21 minutit tagasi", wn("min_ago", 21))
        assertEquals("1. jaanuar", Phrase.date(at1420, now, false))
        assertEquals("Eile", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("Kell 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun czech() {
        Words.lang = "cs"
        assertEquals("před 22 minutami", wn("min_ago", 22))
        assertEquals("před 1 minutou", wn("min_ago", 1))
        assertEquals("3 týdny", wn("ttl_weeks", 3))
        assertEquals("5 týdnů", wn("ttl_weeks", 5))
        assertEquals("1. ledna", Phrase.date(at1420, now, false))
        assertEquals("Včera", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("V 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun slovak() {
        Words.lang = "sk"
        assertEquals("pred 22 minútami", wn("min_ago", 22))
        assertEquals("pred 1 minútou", wn("min_ago", 1))
        assertEquals("3 týždne", wn("ttl_weeks", 3))
        assertEquals("5 týždňov", wn("ttl_weeks", 5))
        assertEquals("1. januára", Phrase.date(at1420, now, false))
        assertEquals("Včera", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("O 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun slovenian() {
        Words.lang = "sl"
        assertEquals("pred 2 minutama", wn("min_ago", 2))
        assertEquals("pred 1 minuto", wn("min_ago", 1))
        assertEquals("pred 22 minutami", wn("min_ago", 22))
        assertEquals("3 tedni", wn("ttl_weeks", 3))
        assertEquals("102 tedna", wn("ttl_weeks", 102))
        assertEquals("1. januarja", Phrase.date(at1420, now, false))
        assertEquals("Včeraj", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("Ob 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun croatian() {
        Words.lang = "hr"
        assertEquals("prije 22 minute", wn("min_ago", 22))
        assertEquals("prije 21 minutu", wn("min_ago", 21))
        assertEquals("prije 11 minuta", wn("min_ago", 11))
        assertEquals("5 tjedana", wn("ttl_weeks", 5))
        assertEquals("1. siječnja", Phrase.date(at1420, now, false))
        assertEquals("Jučer", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("U 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun macedonian() {
        Words.lang = "mk"
        assertEquals("пред 21 минута", wn("min_ago", 21))
        assertEquals("пред 11 минути", wn("min_ago", 11))
        assertEquals("пред 22 минути", wn("min_ago", 22))
        assertEquals("1 јануари", Phrase.date(at1420, now, false))
        assertEquals("Вчера", Phrase.compose(ReadOrder(listOf("date" to true)), TimeStyle(), vals, at1420 - 24 * 3600_000L, now))
        assertEquals("Во 14:20", Phrase.compose(ReadOrder(listOf("time" to true)), TimeStyle(), vals, at1420, now))
    }

    @Test fun missingLanguageOrKeyFallsBackToEnglish() {
        Words.lang = "fr"
        assertEquals("yesterday", w("yesterday"))
        Words.lang = "uk"
        assertEquals("вчора", w("yesterday"))
        assertEquals("5 хвилин тому", wn("min_ago", 5))
        assertEquals("2 тижн.", wn("ttl_weeks", 2))
    }
}
