package ua.lastivka.app

import android.content.Intent
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 12 (ніч), розділ 21: таблиця емодзі, пошук п'ятьма мовами, колір шкіри, межі знаків, панель. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmojiTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun load() { EmojiData.canDraw = { true }; EmojiData.load(app) }

    @Test fun everyCategoryHasEmoji() {
        for (c in 1..9) assertTrue("розділ $c", EmojiData.category(c).size > 10)
        assertTrue(EmojiData.category(3).any { it.e.startsWith("❤") })
        assertTrue(EmojiData.category(9).any { it.e == "🇺🇦" })
    }

    @Test fun searchFiveLanguages() {
        assertTrue(EmojiData.search(app, "серце").take(10).any { it.e.startsWith("❤") })
        assertTrue(EmojiData.search(app, "торт").any { it.e == "🎂" })
        assertTrue(EmojiData.search(app, "сміх").any { it.e == "😂" })
        assertTrue(EmojiData.search(app, "heart").any { it.e.startsWith("❤") })
        assertTrue(EmojiData.search(app, "serce").any { it.e.startsWith("❤") })
        assertTrue(EmojiData.search(app, "herz").any { it.e.startsWith("❤") })
        assertTrue(EmojiData.search(app, "сердце").any { it.e.startsWith("❤") })
        assertTrue(EmojiData.search(app, "пам'ять").size >= 0)
    }

    @Test fun namesAreInAppLanguage() {
        assertEquals("великий палець угору", EmojiData.entry("👍")!!.names[0])
        assertEquals("thumbs up", EmojiData.entry("👍")!!.names[2])
    }

    @Test fun skinTone() {
        val x = EmojiData.entry("👍")!!
        assertTrue(x.tone)
        assertEquals("👍🏽", EmojiData.withTone(x, 3))
        assertEquals("👍", EmojiData.withTone(x, 0))
        val heart = EmojiData.entry("❤️")!!
        assertEquals(false, heart.tone)
        assertEquals("❤️", EmojiData.withTone(heart, 3))
    }

    @Test fun wholeEmojiIsOneSign() {
        val s = "ой👍🏽🇺🇦"
        assertEquals(s.length - "🇺🇦".length, EmojiText.previousGrapheme(s, s.length))
        val t = "👨‍👩‍👧"
        assertEquals(0, EmojiText.previousGrapheme(t, t.length))
        assertEquals("🎉", EmojiText.single(" 🎉 "))
        assertEquals(null, EmojiText.single("🎉 ура"))
    }

    @Test fun motionSetAboutThirty() { assertTrue(EmojiMotion.count in 25..40) }

    @Test fun panelInsertsAtCursorAndErases() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(app, SettingsActivity::class.java).putExtra("section", 3)).setup().get()
        val input = EditText(a).apply { setText("ab"); setSelection(1) }
        val panel = EmojiPanel(a, input)
        panel.show()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        // Перший у розділі «Обличчя» (недавніх ще немає): вставка на місце курсора.
        val grid = (panel.view.getChildAt(panel.view.childCount - 1) as android.widget.GridView)
        grid.measure(1000, 1000); grid.layout(0, 0, 1000, 1000)
        val first = grid.adapter.getView(0, null, grid)
        first.performClick()
        assertEquals("a😀b", input.text.toString())
        assertEquals(EmojiData.recent(a.m).first(), "😀")
        panel.eraseLast()
        assertEquals("ab", input.text.toString())
        assertTrue(panel.isShown)
    }
}
