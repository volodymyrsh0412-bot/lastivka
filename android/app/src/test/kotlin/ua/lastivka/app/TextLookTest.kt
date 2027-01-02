package ua.lastivka.app

import android.text.Spanned
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 12 (ніч), розділ 22.7: оформлення з поля — у повідомлення, зсув через пробіли на початку, схований не видно. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TextLookTest {
    @Test fun fieldToMessage() {
        val e = EditText(RuntimeEnvironment.getApplication())
        e.setText("  Привіт, таємниця тут")
        e.setSelection(2, 8); assertTrue(TextLook.apply(e, "b", 0))
        e.setSelection(10, 18); assertTrue(TextLook.apply(e, "h", 0))
        val text = e.text.toString().trim()
        val f = TextLook.collect(e.text, 2, text.length)!!
        val parts = ua.lastivka.core.TextFormat.parts(f).sortedBy { it.first }
        assertEquals(Triple(0, 6, "b"), parts[0]); assertEquals(Triple(8, 16, "h"), parts[1])
        assertEquals("Привіт", text.substring(0, 6)); assertEquals("таємниця", text.substring(8, 16))
        assertEquals("Привіт, схований текст тут", ua.lastivka.core.TextFormat.readable(text, f, "схований текст"))
        val shown = TextLook.render(text, f, false, 7) as Spanned
        assertEquals(1, shown.getSpans(0, shown.length, TextLook.HiddenSpan::class.java).size)
        val open = TextLook.render(text, f, true, 7) as Spanned
        assertEquals(0, open.getSpans(0, open.length, TextLook.HiddenSpan::class.java).size)
        // «Звичайний» прибирає оформлення з виділеного.
        e.setSelection(0, e.text.length); TextLook.apply(e, "", 0)
        assertEquals(null, TextLook.collect(e.text, 2, text.length))
    }
}
