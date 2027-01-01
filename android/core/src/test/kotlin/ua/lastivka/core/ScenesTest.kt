package ua.lastivka.core

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.pow

/** 11.7: теми оформлення — текст добре видно на бульбашках, кнопках і самому малюнку. */
class ScenesTest {
    private fun lum(c: Int): Double { fun f(v: Int): Double { val s = v / 255.0; return if (s <= .03928) s / 12.92 else ((s + .055) / 1.055).pow(2.4) }; return .2126 * f((c shr 16) and 255) + .7152 * f((c shr 8) and 255) + .0722 * f(c and 255) }
    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + .05) / (minOf(x, y) + .05) }

    @Test fun readable() {
        assertEquals(8, Scenes.ALL.size)
        for (s in Scenes.ALL) for (d in listOf(false, true)) {
            val dk = Scenes.dark(s, d); val p = Scenes.colors(s, d)!!
            val text = if (dk) 0xFFE8F0FB.toInt() else 0xFF10233F.toInt(); val second = if (dk) 0xFFB4C2D6.toInt() else 0xFF44546A.toInt()
            val onMain = if (dk) 0xFF0E1622.toInt() else -1
            for ((what, c) in listOf("моє" to contrast(text, p.me), "чуже" to contrast(text, p.them), "дрібне на моєму" to contrast(second, p.me), "дрібне на чужому" to contrast(second, p.them),
                "кнопка" to contrast(onMain, p.main), "шапка" to contrast(-1, p.head), "друга кнопка" to contrast(p.onSecond, p.second), "назва на тлі" to contrast(p.main, p.surface)))
                assertTrue("$s темна=$dk $what: $c", c >= 4.5)
            val used = HashSet<Int>()
            Scenes.draw(s, d, 360f, 720f, 1f, object : Pen {
                override fun gradient(w: Float, y0: Float, y1: Float, top: Int, bottom: Int) { used.add(top); used.add(bottom) }
                override fun poly(p: FloatArray, color: Int) { used.add(color) }
                override fun rings(r: List<FloatArray>, color: Int) { used.add(color) }
                override fun oval(cx: Float, cy: Float, rx: Float, ry: Float, deg: Float, color: Int) { if (s != "nich") used.add(color) } // зорі й місяць дрібні
                override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int) { used.add(color) }
            })
            for (c in used) assertTrue("$s темна=$dk малюнок", contrast(text, c) >= 4.5)
        }
    }
}
