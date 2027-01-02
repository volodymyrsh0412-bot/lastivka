package ua.lastivka.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 13: нові мови. Мова є у виборі; ядро бере її слова; форми чисел у написах правильні для 0, 1, 2, 5, 11, 21, 22, 101.
 * Це перевірка без телефона (Robolectric), не на справжньому телефоні.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguagesTest {
    private fun app() = RuntimeEnvironment.getApplication() as LastivkaApp
    private val nums = listOf(0, 1, 2, 5, 11, 21, 22, 101)

    /** Мова → як має звучати «%d день» для кожного з nums. */
    private val days = linkedMapOf(
        "be" to listOf("0 дзён", "1 дзень", "2 дні", "5 дзён", "11 дзён", "21 дзень", "22 дні", "101 дзень"),
        "lt" to listOf("0 dienų", "1 diena", "2 dienos", "5 dienos", "11 dienų", "21 diena", "22 dienos", "101 diena"),
        "lv" to listOf("0 dienas", "1 diena", "2 dienas", "5 dienas", "11 dienas", "21 diena", "22 dienas", "101 diena"),
        "et" to listOf("0 päeva", "1 päev", "2 päeva", "5 päeva", "11 päeva", "21 päeva", "22 päeva", "101 päeva"),
        "cs" to listOf("0 dní", "1 den", "2 dny", "5 dní", "11 dní", "21 dní", "22 dní", "101 dní"),
        "sk" to listOf("0 dní", "1 deň", "2 dni", "5 dní", "11 dní", "21 dní", "22 dní", "101 dní"),
        "sl" to listOf("0 dni", "1 dan", "2 dneva", "5 dni", "11 dni", "21 dni", "22 dni", "101 dan"),
        "hr" to listOf("0 dana", "1 dan", "2 dana", "5 dana", "11 dana", "21 dan", "22 dana", "101 dan"),
        "mk" to listOf("0 дена", "1 ден", "2 дена", "5 дена", "11 дена", "21 ден", "22 дена", "101 ден"),
    )

    @After fun back() { Lang.set(app(), Lang.UK) }

    @Test fun orderOfLanguagesInTheList() {
        val codes = Lang.CHOICES.map { it.first }
        val all = listOf("uk", "ru", "en", "pl", "de", "be", "lt", "lv", "et", "cs", "sk", "sl", "hr", "mk")
        assertEquals(all.take(codes.size), codes)
        for (l in days.keys) assertTrue("$l у виборі", l in codes)
    }

    @Test fun pluralFormsInEveryNewLanguage() {
        for ((l, exp) in days) {
            Lang.set(app(), l)
            val res = Lang.wrap(app()).resources
            assertEquals("мова $l", exp, nums.map { res.getQuantityString(R.plurals.days_n, it, it) })
            assertEquals(l, ua.lastivka.core.Words.lang)
        }
    }

    @Test fun phoneLanguageIsTakenWhenWeHaveIt() {
        // «Як у телефоні»: мова телефона, якщо вона в нас є; інакше — як і раніше (українська для ядра).
        for (l in days.keys) {
            RuntimeEnvironment.setQualifiers("$l")
            Lang.set(app(), Lang.SYSTEM)
            assertEquals(l, ua.lastivka.core.Words.lang)
        }
        RuntimeEnvironment.setQualifiers("fr")
        Lang.set(app(), Lang.SYSTEM)
        assertEquals("uk", ua.lastivka.core.Words.lang)
        RuntimeEnvironment.setQualifiers("uk")
    }
}
