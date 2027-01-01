package ua.lastivka.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 11.7: українські теми оформлення. Кольори й малюнки — кодом, без чужих картинок.
 * Малюнок блідий: текст поверх нього має контраст не менше 4,5:1 (перевіряє ScenesTest).
 * Тут лише чиста геометрія, тому малюнок можна перевірити й на комп'ютері; на телефоні його малює SceneDrawable.
 */
interface Pen {
    fun gradient(w: Float, y0: Float, y1: Float, top: Int, bottom: Int)
    /** Многокутник: точки x,y підряд. */
    fun poly(p: FloatArray, color: Int)
    /** Кілька контурів разом, отвори — за правилом парності. */
    fun rings(r: List<FloatArray>, color: Int)
    fun oval(cx: Float, cy: Float, rx: Float, ry: Float, deg: Float, color: Int)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int)
}

/** main — кнопки й посилання; head — верхня смуга; second — жовта позначка нових і друга кнопка. */
class SceneColors(val main: Int, val head: Int, val bg: Int, val surface: Int, val me: Int, val them: Int, val second: Int, val onSecond: Int, val divider: Int)

object Scenes {
    val ALL = listOf("karpaty", "pole", "vysh_red", "vysh_blue", "sonyah", "kalyna", "tryzub", "nich")

    /** «Ніч над Карпатами» завжди темна. */
    fun dark(scene: String, dark: Boolean) = dark || scene == "nich"

    private fun c(vararg v: Long) = SceneColors(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3].toInt(), v[4].toInt(), v[5].toInt(), v[6].toInt(), v[7].toInt(), v[8].toInt())

    private val light = mapOf(
        "karpaty" to c(0xFF1F6350, 0xFF164A3D, 0xFFF3F9F7, 0xFFE6F1EE, 0xFFCDE8DC, 0xFFFFFFFF, 0xFFE9B949, 0xFF2A2005, 0xFFC5DAD3),
        "pole" to c(0xFF1B5FA8, 0xFF0F4A8A, 0xFFF8FBFF, 0xFFEAF3FC, 0xFFCFE4FA, 0xFFFFF3C4, 0xFFF5C400, 0xFF10233F, 0xFFCBDDEE),
        "vysh_red" to c(0xFFA8201A, 0xFF2A1414, 0xFFFFFCF8, 0xFFF8EFE8, 0xFFF9D9D5, 0xFFFFFFFF, 0xFFE2A33B, 0xFF2A1805, 0xFFE6D5CB),
        "vysh_blue" to c(0xFF1A4FA0, 0xFF0F3A7D, 0xFFFBFCFF, 0xFFEDF3FC, 0xFFD3E3FB, 0xFFFFF2BF, 0xFFF5C400, 0xFF10233F, 0xFFCFDBEC),
        "sonyah" to c(0xFF7A4B00, 0xFF5A3600, 0xFFFFFDF3, 0xFFFBF3D9, 0xFFFFE28A, 0xFFFFFFFF, 0xFFF2B705, 0xFF2E1C00, 0xFFE9DDB6),
        "kalyna" to c(0xFFA3182B, 0xFF7C1020, 0xFFFDFBF9, 0xFFF4F1EA, 0xFFF9D5D8, 0xFFE4F1DD, 0xFF6FA055, 0xFF0C1A06, 0xFFE0D8CC),
        "tryzub" to c(0xFF14459B, 0xFF0B2F73, 0xFFF7FAFF, 0xFFE8F0FC, 0xFFCFE0FB, 0xFFFFF1B8, 0xFFF2C230, 0xFF10233F, 0xFFC9D7EC),
    )
    private val night = mapOf(
        "karpaty" to c(0xFF8FD8BE, 0xFF0B1F1A, 0xFF0D1B18, 0xFF162A25, 0xFF1E4A3C, 0xFF26332F, 0xFFE9B949, 0xFF2A2005, 0xFF2A4239),
        "pole" to c(0xFF8FC1F7, 0xFF0A1830, 0xFF0D1726, 0xFF172438, 0xFF1D4069, 0xFF3A3216, 0xFFF5C400, 0xFF10233F, 0xFF2A3B55),
        "vysh_red" to c(0xFFFFA79E, 0xFF1B0B0B, 0xFF170F0F, 0xFF271A1A, 0xFF5A2320, 0xFF322726, 0xFFE2A33B, 0xFF2A1805, 0xFF43302E),
        "vysh_blue" to c(0xFF9CC2FF, 0xFF0A162C, 0xFF0D1524, 0xFF172236, 0xFF1F3D70, 0xFF3A3216, 0xFFF5C400, 0xFF10233F, 0xFF2A3A58),
        "sonyah" to c(0xFFFFD25A, 0xFF1C1403, 0xFF17130A, 0xFF282010, 0xFF5A4204, 0xFF312C20, 0xFFF2B705, 0xFF2E1C00, 0xFF463A1E),
        "kalyna" to c(0xFFFFA3AC, 0xFF1E0A0E, 0xFF161211, 0xFF26201E, 0xFF5E1F2A, 0xFF24331E, 0xFF8CC06F, 0xFF0C1A06, 0xFF40352F),
        "tryzub" to c(0xFFF2CE5B, 0xFF071533, 0xFF0A1732, 0xFF132448, 0xFF1F4390, 0xFF3A3318, 0xFFF2C230, 0xFF10233F, 0xFF263B66),
        "nich" to c(0xFFB9C8FF, 0xFF070B1E, 0xFF0B1028, 0xFF171E3D, 0xFF2C3A78, 0xFF26304A, 0xFFF3DC8A, 0xFF241C05, 0xFF2B3560),
    )
    fun colors(scene: String, dark: Boolean): SceneColors? = if (dark(scene, dark)) night[scene] else light[scene]

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) + ((((b shr s) and 255) - ((a shr s) and 255)) * t)).toInt().coerceIn(0, 255)
        return (255 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Малює тло чату розміром w×h; d — щільність (1 dp у пікселях малюнка). */
    fun draw(scene: String, dark: Boolean, w: Float, h: Float, d: Float, pen: Pen) {
        val dk = dark(scene, dark); val p = colors(scene, dk) ?: return
        pen.gradient(w, 0f, h, p.bg, p.bg)
        /** Блідий колір: тло, трохи зсунуте до потрібного. */
        fun f(col: Long, t: Float) = mix(p.bg, col.toInt(), if (dk) t * .62f else t)
        when (scene) {
            "karpaty" -> carpathians(w, h, d, pen, dk, ::f, p.bg, 11)
            "nich" -> nightSky(w, h, d, pen, p.bg)
            "pole" -> wheat(w, h, d, pen, dk, ::f, p.bg)
            "vysh_red" -> stitch(w, h, d, pen, f(0xFFC62828, .30f), f(if (dk) 0xFFFFFFFF else 0xFF202020, if (dk) .2f else .22f), ROSE)
            "vysh_blue" -> stitch(w, h, d, pen, f(0xFF2D6FD0, .32f), f(0xFFF5B800, .42f), STAR)
            "sonyah" -> sunflowers(w, h, d, pen, ::f)
            "kalyna" -> viburnum(w, h, d, pen, ::f)
            "tryzub" -> trident(w, h, d, pen, f(if (dk) 0xFFF2C230 else 0xFF2D63C4, if (dk) .26f else .15f), f(if (dk) 0xFFF2C230 else 0xFF2D63C4, if (dk) .14f else .08f))
        }
    }

    // ---------- гори

    private fun ridge(w: Float, base: Float, amp: Float, r: Random, step: Float): FloatArray {
        val a = r.nextFloat() * 6; val b = r.nextFloat() * 6; val c = r.nextFloat() * 6
        val out = ArrayList<Float>()
        var x = -step
        while (x <= w + step) {
            val u = x / w * 6.28f
            out.add(x); out.add(base - amp * (.55f * sin(u * .9f + a) + .3f * sin(u * 2.1f + b) + .15f * sin(u * 4.7f + c)))
            x += step
        }
        return out.toFloatArray()
    }
    private fun hill(pen: Pen, r: FloatArray, w: Float, h: Float, step: Float, col: Int) = pen.poly(floatArrayOf(-step, h) + r + floatArrayOf(w + step * 2, h), col)

    private fun fir(pen: Pen, x: Float, y: Float, s: Float, col: Int) {
        for (k in 0..3) {
            val top = y - s + k * s * .2f; val half = s * (.11f + .065f * k); val low = top + s * .36f
            pen.poly(floatArrayOf(x, top, x + half, low, x + half * .35f, low - s * .03f, x - half * .35f, low - s * .03f, x - half, low), col)
        }
        pen.poly(floatArrayOf(x - s * .025f, y - s * .1f, x + s * .025f, y - s * .1f, x + s * .025f, y + s * .05f, x - s * .025f, y + s * .05f), col)
    }

    private fun firs(pen: Pen, r: FloatArray, rnd: Random, from: Float, to: Float, d: Float, every: Float, col: Int) {
        var next = every * rnd.nextFloat()
        for (i in 0 until r.size / 2) {
            val x = r[i * 2]
            if (x < next) continue
            fir(pen, x, r[i * 2 + 1] + 4 * d, d * (from + (to - from) * rnd.nextFloat()), col)
            next = x + every * (.5f + rnd.nextFloat())
        }
    }

    private fun carpathians(w: Float, h: Float, d: Float, pen: Pen, dk: Boolean, f: (Long, Float) -> Int, bg: Int, seed: Int) {
        val r = Random(seed); val step = 4 * d
        pen.gradient(w, 0f, h * .55f, f(0xFF6FB5D6, .22f), bg)
        pen.oval(w * .72f, h * .17f, 34 * d, 34 * d, 0f, f(0xFFF3C64E, .30f))
        val tones = listOf(.10f to 0xFF5E93A8, .15f to 0xFF4D8A8F, .20f to 0xFF3F8068, .27f to 0xFF2F6E4C)
        for ((i, t) in tones.withIndex()) {
            val line = ridge(w, h * (.40f + .155f * i), h * (.075f - .008f * i), r, step)
            val col = f(t.second, t.first)
            hill(pen, line, w, h, step, col)
            if (i >= 2) firs(pen, line, r, 26f + 16 * (i - 2), 44f + 26 * (i - 2), d, (26 + 10f * (i - 2)) * d, f(t.second, t.first + .05f))
        }
    }

    private fun nightSky(w: Float, h: Float, d: Float, pen: Pen, bg: Int) {
        val r = Random(5); val step = 4 * d
        pen.gradient(w, 0f, h * .7f, 0xFF0B1028.toInt(), 0xFF17204A.toInt())
        pen.gradient(w, h * .7f, h, 0xFF17204A.toInt(), 0xFF17204A.toInt())
        val stars = (w * h / (d * d) / 2600).toInt()
        for (i in 0 until stars) {
            val s = (.5f + r.nextFloat() * .9f) * d
            pen.oval(r.nextFloat() * w, r.nextFloat() * h * .66f, s, s, 0f, mix(0xFF17204A.toInt(), 0xFFFFFFFF.toInt(), .2f + .2f * r.nextFloat()))
        }
        // Місяць серпиком.
        pen.oval(w * .76f, h * .14f, 26 * d, 26 * d, 0f, 0xFF3D4575.toInt())
        pen.oval(w * .76f - 11 * d, h * .14f - 6 * d, 23 * d, 23 * d, 0f, 0xFF0F1633.toInt())
        for ((i, col) in listOf(0xFF1B2552, 0xFF141C42, 0xFF0D1433, 0xFF080D24).withIndex()) {
            val line = ridge(w, h * (.56f + .115f * i), h * (.065f - .007f * i), r, step)
            hill(pen, line, w, h, step, col.toInt())
            if (i >= 2) firs(pen, line, r, 24f + 14 * (i - 2), 42f + 26 * (i - 2), d, (24 + 10f * (i - 2)) * d, col.toInt())
        }
    }

    // ---------- поле

    private fun ear(pen: Pen, x: Float, y: Float, len: Float, lean: Float, d: Float, stem: Int, grain: Int) {
        // Стебло — дуга, колос нахиляється в той самий бік.
        var px = x; var py = y; val n = 14
        for (i in 1..n) {
            val t = i / n.toFloat(); val qx = x + lean * t * t; val qy = y - len * t
            pen.line(px, py, qx, qy, 1.3f * d, stem); px = qx; py = qy
        }
        val dirX = 2 * lean / len; val k = 1 / kotlin.math.sqrt(1 + dirX * dirX); val ux = dirX * k; val uy = -k
        val deg = (kotlin.math.atan2(ux, -uy) * 180 / PI).toFloat()
        for (j in 0..6) {
            val s = j * 5.2f * d; val cx = px + ux * s; val cy = py + uy * s
            for (side in listOf(-1, 1)) {
                val a = deg + side * 24
                pen.oval(cx - uy * side * 2.9f * d, cy + ux * side * 2.9f * d, 1.9f * d, 4.4f * d, a, grain)
                val rad = (a * PI / 180).toFloat()
                pen.line(cx - uy * side * 3.4f * d, cy + ux * side * 3.4f * d, cx - uy * side * 3.4f * d + sin(rad) * 15 * d, cy + ux * side * 3.4f * d - cos(rad) * 15 * d, .6f * d, grain)
            }
        }
        pen.oval(px + ux * 38 * d, py + uy * 38 * d, 1.9f * d, 4.6f * d, deg, grain)
    }

    private fun wheat(w: Float, h: Float, d: Float, pen: Pen, dk: Boolean, f: (Long, Float) -> Int, bg: Int) {
        val r = Random(3)
        pen.gradient(w, 0f, h * .5f, f(0xFF3E97E8, .26f), f(0xFF3E97E8, .06f))
        for ((x, y, s) in listOf(Triple(.2f, .12f, 1f), Triple(.72f, .2f, 1.25f), Triple(.38f, .33f, .8f)))
            for ((dx, dy, rr) in listOf(Triple(-24f, 4f, 13f), Triple(-6f, -4f, 19f), Triple(15f, 1f, 15f), Triple(32f, 6f, 9f)))
                pen.oval(w * x + dx * s * d, h * y + dy * s * d, rr * s * d * 1.25f, rr * s * d * .75f, 0f, mix(bg, 0xFFFFFFFF.toInt(), if (dk) .06f else .9f))
        pen.gradient(w, h * .5f, h, f(0xFFF2C230, .20f), f(0xFFE0A100, .34f))
        for (i in 0..7) { val y = h * (.515f + .03f * i * (1 + i * .12f)); pen.line(0f, y, w, y + 3 * d, (1 + i * .3f) * d, f(0xFFD09A10, .26f)) }
        for (row in 0..2) {
            val t = .32f + row * .07f; var x = r.nextFloat() * 18 * d
            while (x < w + 10 * d) {
                ear(pen, x, h + 10 * d, (70f + 46 * (2 - row) + r.nextFloat() * 34) * d, (-14 + r.nextFloat() * 44) * d, d, f(0xFFB98A12, t), f(0xFFD79B0A, t + .05f))
                x += (20 + r.nextFloat() * 16) * d
            }
        }
    }

    // ---------- вишиванка хрестиком: # — перший колір, o — другий

    private val ROSE = listOf(
        "..........#..........", ".........###.........", "....oo..##.##..oo....", "...oooo.#.#.#.oooo...", "....ooo##.#.##ooo....", "..##.o#..###..#o.##..",
        ".####.#.##.##.#.####.", "##..###..###..###..##", "#.##..###.#.###..##.#", ".####..#.###.#..####.", "..##..###.#.###..##..",
        ".####..#.###.#..####.", "#.##..###.#.###..##.#", "##..###..###..###..##", ".####.#.##.##.#.####.", "..##.o#..###..#o.##..", "....ooo##.#.##ooo....",
        "...oooo.#.#.#.oooo...", "....oo..##.##..oo....", ".........###.........", "..........#..........")
    private val STAR = listOf(
        "#.........o.........#", ".#.......ooo.......#.", "..#.....oo.oo.....#..", "...#...oo.#.oo...#...", "....#...o.#.o...#....", ".....##.###.###.#....".take(21),
        ".....####.#.####.....", "..o...###.#.###...o..", ".oo.....#####.....oo.", "oo.####.##o##.####.oo", "o.#.###.#ooo#.###.#.o", "oo.####.##o##.####.oo", ".oo.....#####.....oo.",
        "..o...###.#.###...o..", ".....####.#.####.....", "....#.###.###.###....".take(21), "....#...o.#.o...#....", "...#...oo.#.oo...#...", "..#.....oo.oo.....#..", ".#.......ooo.......#.", "#.........o.........#")
    private val BORDER = listOf("#...#...#...", ".#.#.#.#.#.#", "..#.o.#.o.#.", ".#.#.#.#.#.#", "#...#...#...")

    private fun stitch(w: Float, h: Float, d: Float, pen: Pen, one: Int, two: Int, motif: List<String>) {
        val c = 4.6f * d
        fun cross(x: Float, y: Float, col: Int) { val k = c * .36f; pen.line(x - k, y - k, x + k, y + k, 1.25f * d, col); pen.line(x + k, y - k, x - k, y + k, 1.25f * d, col) }
        val cols = (w / c).toInt() + 2; val pitch = 26; val block = 34
        val shift = ((cols - (cols / pitch) * pitch) / 2)
        var top = 2
        while (top * c < h + block * c) {
            for ((j, s) in motif.withIndex()) for (x in 0 until cols) {
                val ch = s.getOrNull(((x - shift) % pitch + pitch) % pitch) ?: '.'
                if (ch != '.') cross(x * c, (top + j) * c, if (ch == '#') one else two)
            }
            for ((j, s) in BORDER.withIndex()) for (x in 0 until cols) { val ch = s[x % s.length]; if (ch != '.') cross(x * c, (top + motif.size + 4 + j) * c, if (ch == '#') two else one) }
            top += block
        }
    }

    // ---------- квіти і калина

    /** Місця для мотивів у шаховому порядку з невеликим зсувом. */
    private fun spots(w: Float, h: Float, gap: Float, r: Random, go: (Float, Float, Float, Float) -> Unit) {
        var y = gap * .35f; var row = 0
        while (y < h + gap * .5f) {
            var x = if (row % 2 == 0) gap * .3f else gap * .85f
            while (x < w + gap * .4f) { go(x + (r.nextFloat() - .5f) * gap * .22f, y + (r.nextFloat() - .5f) * gap * .22f, .8f + r.nextFloat() * .45f, r.nextFloat() * 360); x += gap * 1.1f }
            y += gap * .8f; row++
        }
    }
    private fun at(x: Float, y: Float, len: Float, deg: Float): Pair<Float, Float> { val a = deg * PI / 180; return (x + len * sin(a)).toFloat() to (y - len * cos(a)).toFloat() }

    private fun leaf(pen: Pen, x: Float, y: Float, len: Float, wide: Float, deg: Float, col: Int, vein: Int, d: Float) {
        val (cx, cy) = at(x, y, len / 2, deg)
        pen.oval(cx, cy, wide, len / 2, deg, col)
        val (ex, ey) = at(x, y, len * .9f, deg); pen.line(x, y, ex, ey, .8f * d, vein)
    }

    private fun sunflowers(w: Float, h: Float, d: Float, pen: Pen, f: (Long, Float) -> Int) {
        val r = Random(8)
        spots(w, h, 150 * d, r) { x, y, k, rot ->
            val s = k * d
            for (a in listOf(rot, rot + 130)) leaf(pen, x, y, 74 * s, 13 * s, a, f(0xFF6C9A3B, .24f), f(0xFF4E7A22, .34f), d)
            for (ring in 0..1) for (i in 0 until 16) {
                val a = rot + i * 22.5f + ring * 11.25f; val (cx, cy) = at(x, y, (if (ring == 0) 35 else 31) * s, a)
                pen.oval(cx, cy, 6.2f * s, 15 * s, a, if (ring == 0) f(0xFFE59A00, .36f) else f(0xFFFFC21A, .42f))
            }
            pen.oval(x, y, 20 * s, 20 * s, 0f, f(0xFF7A4A12, .28f))
            for (i in 1..60) { val (sx, sy) = at(x, y, 17.5f * s * kotlin.math.sqrt(i / 60f), i * 137.5f); pen.oval(sx, sy, 1.1f * s, 1.1f * s, 0f, f(0xFFFFC21A, .36f)) }
        }
    }

    private fun viburnum(w: Float, h: Float, d: Float, pen: Pen, f: (Long, Float) -> Int) {
        val r = Random(21)
        spots(w, h, 158 * d, r) { x, y, k, rot0 ->
            val s = k * d; val rot = (rot0 % 50) - 25
            // Листок калини: три лопаті.
            for (side in listOf(-1, 1)) for (lobe in listOf(-26, 0, 26)) leaf(pen, x, y, (if (lobe == 0) 60 else 47) * s, 12 * s, rot + side * 72 + lobe, f(0xFF5C8F45, .26f), f(0xFF3E6E2B, .36f), d)
            // Гілочка й кетяг.
            val berries = ArrayList<Pair<Float, Float>>()
            for (row in 0..4) for (i in 0..(5 - row)) {
                val bx = (i - (5 - row) / 2f) * 11.5f + (r.nextFloat() - .5f) * 3; val by = 20 + row * 10.5f + (r.nextFloat() - .5f) * 3
                val a = (rot * .5f + 0) * PI / 180
                berries.add((x + (bx * cos(a) - by * sin(a)) * s).toFloat() to (y + (bx * sin(a) + by * cos(a)) * s).toFloat())
            }
            for (b in berries) pen.line(x, y, b.first, b.second, .8f * d, f(0xFF6B4A2A, .28f))
            for (b in berries) { pen.oval(b.first, b.second, 6.3f * s, 6.6f * s, 0f, f(0xFFD3202F, .33f)); pen.oval(b.first - 1.8f * s, b.second - 2 * s, 1.5f * s, 1.5f * s, 0f, f(0xFFFFFFFF, .3f)) }
        }
    }

    // ---------- тризуб

    /** Обрис малого герба України (контури в системі 165×230): середина і ліве крило, праве — дзеркальне. */
    private const val MID = "6,78.8 5.9,83 6,87.2 6.3,91.4 6.7,95.5 7.3,99.6 8.1,103.8 9.1,107.8 10.1,111.9 11.4,115.8 12.8,119.8 14.4,123.6 16.1,127.5 18,131.2 20,134.8 22,138.5 23.6,142.2 25,146.1 26.1,150.1 26.9,154.2 27.3,158.3 27.5,162.4 27.4,166.5 26.9,170.6 26.1,174.6 25.1,178.6 23.7,182.5 22.1,186.3 20.2,189.9 18,193.4 15.5,196.7 12.9,199.9 9.9,202.8 6.8,205.5 4.2,207.4 1.9,209.8 0,212.5 -1.9,209.8 -4.2,207.4 -6.8,205.5 -9.9,202.8 -12.9,199.9 -15.5,196.7 -18,193.4 -20.2,189.9 -22.1,186.3 -23.7,182.5 -25.1,178.6 -26.1,174.6 -26.9,170.6 -27.4,166.5 -27.5,162.4 -27.3,158.3 -26.9,154.2 -26.1,150.1 -25,146.1 -23.6,142.2 -22,138.5 -20,134.8 -18,131.2 -16.1,127.5 -14.4,123.6 -12.8,119.8 -11.4,115.8 -10.1,111.9 -9.1,107.8 -8.1,103.8 -7.3,99.6 -6.7,95.5 -6.3,91.4 -6,87.2 -5.9,83 -6,78.8 -7.6,33.6 -7.4,29 -6.5,24.5 -5,20.2 -2.8,16.1 -0,12.5 2.8,16.1 5,20.2 6.5,24.5 7.4,29 7.6,33.6|5,193.6 7.7,190.5 10.2,187.1 12.3,183.6 14,179.8 15.5,175.9 16.5,171.9 17.2,167.8 17.5,163.7 17.4,159.5 16.9,155.4 16.1,151.4 14.9,147.4 13.3,143.5 11.4,139.9 9.3,136.2 7.4,132.4 5.7,128.6 4,124.7 2.5,120.8 1.2,116.8 0,112.7 -1.2,116.8 -2.5,120.8 -4,124.7 -5.7,128.6 -7.4,132.4 -9.3,136.2 -11.4,139.9 -13.3,143.5 -14.9,147.4 -16.1,151.4 -16.9,155.4 -17.4,159.5 -17.5,163.7 -17.2,167.8 -16.5,171.9 -15.5,175.9 -14,179.8 -12.3,183.6 -10.2,187.1 -7.7,190.5 -5,193.6 -5,162.5 5,162.5"
    private const val WING = "27.8,75.2 28.4,71 29.4,66.8 30.6,62.7 32.1,58.7 33.8,54.8 35.8,51 38.1,47.4 40.6,44 43.3,40.7 46.3,37.6 49.5,34.7 52.8,32.1 56.3,29.7 60,27.5 60,172.5 0,172.5 -5,162.5 -4.6,158.2 -3.3,154 -1.3,150.2 1.4,146.8 4.7,144 8.4,141.9 12.6,140.5 27.2,137.3 31.2,135.3 34,131.9 35,127.5 34,123.2 31.2,119.7 27.2,117.8 22.8,117.8|33.8,109.5 37.3,111.7 40.2,114.5 42.6,117.9 44.1,121.7 44.9,125.7 44.9,129.8 44,133.8 42.3,137.6 39.9,140.9 36.8,143.6 33.3,145.7 29.4,147 14.8,150.3 10.9,151.9 7.7,154.7 5.7,158.4 5,162.5 50,162.5 50,48.3 47.3,51.8 44.8,55.5 42.7,59.4 40.9,63.4 39.5,67.6 38.4,71.9 37.7,76.3|42,122.5 52,122.5 52,132.5 42,132.5"
    private fun contours(s: String, mirror: Boolean, x: Float, y: Float, k: Float) = s.split("|").map { ring ->
        ring.split(" ").flatMap { pt -> val (a, b) = pt.split(","); listOf(x + (if (mirror) -1 else 1) * a.toFloat() * k, y + (b.toFloat() - 112.5f) * k) }.toFloatArray()
    }
    private fun emblem(pen: Pen, x: Float, y: Float, height: Float, col: Int) {
        val k = height / 200f
        pen.rings(contours(MID, false, x, y, k), col)
        // Останній контур крила — маленький місток, він перекриває край крила, тому малюється окремо.
        for (m in listOf(false, true)) { val c = contours(WING, m, x, y, k); pen.rings(c.dropLast(1), col); pen.poly(c.last(), col) }
    }
    private fun trident(w: Float, h: Float, d: Float, pen: Pen, big: Int, small: Int) {
        // Дрібні рядами, великий посередині; навколо великого — вільне місце.
        val gap = 74 * d; var y = gap * .5f; var row = 0; val bigH = minOf(w * .95f, h * .5f)
        while (y < h + gap) {
            var x = if (row % 2 == 0) gap * .5f else gap
            while (x < w + gap * .5f) { if (kotlin.math.abs(x - w / 2) > bigH * .30f + 24 * d || kotlin.math.abs(y - h / 2) > bigH * .5f + 30 * d) emblem(pen, x, y, 34 * d, small); x += gap }
            y += gap * .9f; row++
        }
        emblem(pen, w / 2, h / 2, bigH, big)
    }
}
