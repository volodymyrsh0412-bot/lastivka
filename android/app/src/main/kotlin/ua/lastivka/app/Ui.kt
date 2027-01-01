package ua.lastivka.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** Кольори поточної теми (світла або темна). */
/** Колір теми (В6). Кожен варіант має контраст не менше 4,5:1 і на світлому, і на темному тлі. */
object Accents {
    // назва → (світла тема: основний, темна шапка, моя бульбашка) і (темна тема: основний, моя бульбашка)
    val all = linkedMapOf(
        "blue" to longArrayOf(0xFF1A4FA0, 0xFF123A78, 0xFFD7E6FF, 0xFF8DB8FF, 0xFF1F3A66),
        "green" to longArrayOf(0xFF1E6B34, 0xFF154D25, 0xFFD6F0DC, 0xFF86D39A, 0xFF1E4A2A),
        "purple" to longArrayOf(0xFF5B2D91, 0xFF42206B, 0xFFE8DCF7, 0xFFC9A8F2, 0xFF3D2A5C),
        "teal" to longArrayOf(0xFF00695C, 0xFF004D43, 0xFFD0EFEA, 0xFF7ED8CB, 0xFF17443E),
        "red" to longArrayOf(0xFFA3261E, 0xFF7A1C16, 0xFFF8DCD9, 0xFFFFA89E, 0xFF5A2320),
    )
}

/** scene — українська тема (11.7, ua.lastivka.core.Scenes); порожньо — звичайний вигляд з кольором теми. */
class Palette(val dark: Boolean, accent: String = "blue", val scene: String = "") {
    private val sc = ua.lastivka.core.Scenes.colors(scene, dark)
    private val a = Accents.all[accent] ?: Accents.all["blue"]!!
    val blue = sc?.main ?: if (dark) a[3].toInt() else a[0].toInt()
    val onBlue = if (dark) 0xFF0E1622.toInt() else 0xFFFFFFFF.toInt()
    val blueDark = sc?.head ?: if (dark) 0xFF0B1320.toInt() else a[1].toInt()
    val yellow = sc?.second ?: 0xFFF5C400.toInt()
    val onYellow = sc?.onSecond ?: 0xFF10233F.toInt()
    val bg = sc?.bg ?: if (dark) 0xFF0E1622.toInt() else 0xFFFFFFFF.toInt()
    val surface = sc?.surface ?: if (dark) 0xFF172233.toInt() else 0xFFF2F6FC.toInt()
    val text = if (dark) 0xFFE8F0FB.toInt() else 0xFF10233F.toInt()
    val text2 = if (dark) 0xFFB4C2D6.toInt() else 0xFF44546A.toInt()
    val divider = sc?.divider ?: if (dark) 0xFF2A3A52.toInt() else 0xFFD5DEEA.toInt()
    val bubbleMe = sc?.me ?: if (dark) a[4].toInt() else a[2].toInt()
    val bubbleThem = sc?.them ?: if (dark) 0xFF3A3216.toInt() else 0xFFFFF6D6.toInt()
    val danger = if (dark) 0xFFFFB4AB.toInt() else 0xFFB3261E.toInt()
    val onDanger = if (dark) 0xFF690005.toInt() else 0xFFFFFFFF.toInt()
    val pattern = if (dark) 0x14FFFFFF else 0x121A4FA0
    val pattern2 = if (dark) 0x14F5C400 else 0x18C62828
}

/** Ззовні Activity: розміри в dp, тексти з ресурсів, прості елементи. */
open class Ui(val ctx: Context, val p: Palette) {
    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()
    fun s(id: Int, vararg args: Any): String = ctx.getString(id, *args)

    fun vertical(pad: Int = 0): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad)) }
    fun horizontal(): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun scroll(child: View): ScrollView = ScrollView(ctx).apply { isFillViewport = true; addView(child) }

    fun title(text: String, size: Int = 24): TextView = TextView(ctx).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat()); setTypeface(typeface, Typeface.BOLD)
        setTextColor(p.text); setPadding(0, dp(8), 0, dp(8)); isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    fun text(text: String, size: Int = 17, color: Int = p.text): TextView = TextView(ctx).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat()); setTextColor(color); setPadding(0, dp(4), 0, dp(4))
        setLineSpacing(0f, 1.15f)
    }

    fun rounded(color: Int, radius: Int = 14, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }

    fun ripple(base: Drawable?, color: Int = p.blue): RippleDrawable = RippleDrawable(ColorStateList.valueOf((color and 0x00FFFFFF) or 0x33000000), base, base ?: rounded(0xFFFFFFFF.toInt()))

    /** Велика кнопка: не менше 48 dp, добрий контраст. */
    /**
     * danger — червона кнопка для дій, які видаляють або виходять.
     * quiet — спокійна кнопка з рамкою (наприклад, «Відхилити»).
     */
    fun button(text: String, primary: Boolean = true, danger: Boolean = false, quiet: Boolean = false, onClick: () -> Unit): Button = Button(ctx).apply {
        this.text = text; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTypeface(typeface, Typeface.BOLD)
        minHeight = dp(56); minimumHeight = dp(56)
        when {
            danger -> { setTextColor(p.onDanger); background = ripple(rounded(p.danger), p.onDanger) }
            quiet -> {
                setTextColor(p.text)
                val box = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(p.surface); setStroke(dp(2), p.text2) }
                background = ripple(box, p.text)
            }
            else -> {
                val bgc = if (primary) p.blue else p.yellow
                setTextColor(if (primary) p.onBlue else p.onYellow)
                background = ripple(rounded(bgc), if (primary) p.onBlue else p.onYellow)
            }
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    fun flatButton(text: String, color: Int = p.blue, onClick: () -> Unit): Button = Button(ctx).apply {
        this.text = text; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTextColor(color)
        minHeight = dp(48); minimumHeight = dp(48); background = ripple(null, color); stateListAnimator = null
        setOnClickListener { onClick() }
    }

    fun icon(res: Int, desc: String, tint: Int = p.text, onClick: (() -> Unit)? = null): ImageButton = ImageButton(ctx).apply {
        setImageResource(res); contentDescription = desc; imageTintList = ColorStateList.valueOf(tint)
        background = ripple(null, tint); minimumWidth = dp(48); minimumHeight = dp(48)
        scaleType = ImageView.ScaleType.CENTER
        if (onClick != null) setOnClickListener { onClick() } else { isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
    }

    fun input(hint: String, multiline: Boolean = false): EditText = EditText(ctx).apply {
        this.hint = hint; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(p.text); setHintTextColor(p.text2)
        background = rounded(p.surface, 12, p.divider); setPadding(dp(14), dp(12), dp(14), dp(12)); minHeight = dp(52)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    fun password(hint: String): EditText = input(hint).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        typeface = android.graphics.Typeface.DEFAULT // підказка звичайним шрифтом, а не моноширинним
    }

    fun check(text: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox = StateCheck(ctx).apply {
        this.text = text; isChecked = checked; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTextColor(p.text)
        minHeight = dp(52); buttonTintList = ColorStateList.valueOf(p.blue)
        setOnCheckedChangeListener { _, c -> onChange(c) }
    }

    /** Повзунок: гучність, швидкість, місце. Диктор читає назву і значення. */
    fun slider(label: String, max: Int, value: Int, format: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
        val box = vertical()
        val t = text("$label: ${format(value)}")
        t.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val sb = SeekBar(ctx).apply {
            this.max = max; progress = value; minimumHeight = dp(48)
            progressTintList = ColorStateList.valueOf(p.blue); thumbTintList = ColorStateList.valueOf(p.blue)
            contentDescription = label
            if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = format(value)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) {
                    t.text = "$label: ${format(v)}"
                    if (android.os.Build.VERSION.SDK_INT >= 30) s.stateDescription = format(v)
                    if (fromUser) onChange(v)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(t); box.addView(sb)
        return box
    }

    /** Рядок меню: назва і пояснення, натискання відкриває. */
    fun row(title: String, subtitle: String = "", iconRes: Int = 0, danger: Boolean = false, onClick: () -> Unit): LinearLayout = horizontal().apply {
        minimumHeight = dp(64); setPadding(dp(16), dp(10), dp(16), dp(10))
        background = ripple(null)
        if (iconRes != 0) addView(ImageView(ctx).apply {
            setImageResource(iconRes); imageTintList = ColorStateList.valueOf(p.blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(16) }
        })
        val col = vertical()
        col.addView(text(title, 18, if (danger) p.danger else p.text))
        if (subtitle.isNotEmpty()) col.addView(text(subtitle, 15, p.text2))
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = if (subtitle.isEmpty()) title else "$title, $subtitle"
        isFocusable = true; isClickable = true
        // Після повернення з іншого екрана фокус диктора повертається на цей самий рядок (BaseActivity.onPostResume).
        tag = "row:$title"
        setOnClickListener { (ctx as? BaseActivity)?.lastTapKey = title; onClick() }
    }

    fun divider(): View = View(ctx).apply { setBackgroundColor(p.divider); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)) }

    fun space(h: Int): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Кружечок з першою літерою імені. Диктор його пропускає: ім'я є поруч словами. */
    /** Кружечок з літерою. Колір постійний для кожної людини: залежить від її ідентифікатора. */
    fun avatar(name: String, key: String = name, sizeDp: Int = 48, photo: java.io.File? = null): TextView = TextView(ctx).apply {
        text = name.trim().take(1).uppercase().ifEmpty { "?" }
        gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeDp / 2.4f)
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(avatarColor(key)) }
        // Фото профілю (В6): кругле, поверх кольору. Якщо не вдалося прочитати — лишається літера.
        photo?.let { f ->
            try {
                val b = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                if (b != null) {
                    val out = android.graphics.Bitmap.createBitmap(b.width, b.height, android.graphics.Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(out)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    c.drawCircle(b.width / 2f, b.height / 2f, minOf(b.width, b.height) / 2f, paint)
                    paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
                    c.drawBitmap(b, 0f, 0f, paint)
                    background = android.graphics.drawable.BitmapDrawable(ctx.resources, out); text = ""
                }
            } catch (e: Exception) { }
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** Жовта позначка з кількістю нових: темний текст на жовтому. */
    fun badge(n: Int): TextView = TextView(ctx).apply {
        text = if (n > 99) "99+" else n.toString(); gravity = Gravity.CENTER; setTextColor(p.onYellow)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTypeface(typeface, Typeface.BOLD)
        background = rounded(p.yellow, 12); setPadding(dp(8), dp(2), dp(8), dp(2)); minWidth = dp(26)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/**
 * 11.7: малюнок української теми в тлі. Малюється один раз у зменшений знімок і далі лише показується, тож прокрутка не сповільнюється.
 * Висота — на весь екран: коли відкривається клавіатура, малюнок не стискається. soft — блідіший, для списку чатів. Диктор його не бачить.
 */
class SceneDrawable(private val p: Palette, private val density: Float, private val screenH: Int, private val soft: Boolean = false) : Drawable() {
    private var bmp: android.graphics.Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    override fun draw(c: Canvas) {
        val w = bounds.width(); val h = maxOf(screenH, bounds.height()); if (w <= 0 || h <= 0) return
        val k = if (density >= 2f) 2 else 1
        val b = bmp?.takeIf { it.width == w / k && it.height == h / k } ?: try {
            android.graphics.Bitmap.createBitmap(w / k, h / k, android.graphics.Bitmap.Config.ARGB_8888).also {
                ua.lastivka.core.Scenes.draw(p.scene, p.dark, it.width.toFloat(), it.height.toFloat(), density / k, CanvasPen(Canvas(it)))
                if (soft) Canvas(it).drawColor((p.bg and 0x00FFFFFF) or 0x73000000)
                bmp = it
            }
        } catch (e: Throwable) { return }
        c.drawBitmap(b, null, android.graphics.Rect(bounds.left, bounds.top, bounds.left + w, bounds.top + h), paint)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

private class CanvasPen(private val c: Canvas) : ua.lastivka.core.Pen {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private fun add(t: android.graphics.Path, p: FloatArray) { for (i in 0 until p.size / 2) if (i == 0) t.moveTo(p[0], p[1]) else t.lineTo(p[i * 2], p[i * 2 + 1]); t.close() }
    override fun gradient(w: Float, y0: Float, y1: Float, top: Int, bottom: Int) {
        fill.shader = android.graphics.LinearGradient(0f, y0, 0f, y1, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, y0, w, y1, fill); fill.shader = null
    }
    override fun poly(p: FloatArray, color: Int) { fill.color = color; c.drawPath(android.graphics.Path().also { add(it, p) }, fill) }
    override fun rings(r: List<FloatArray>, color: Int) { fill.color = color; c.drawPath(android.graphics.Path().also { t -> t.fillType = android.graphics.Path.FillType.EVEN_ODD; r.forEach { add(t, it) } }, fill) }
    override fun oval(cx: Float, cy: Float, rx: Float, ry: Float, deg: Float, color: Int) {
        fill.color = color; c.save(); c.rotate(deg, cx, cy); c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fill); c.restore()
    }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int) { stroke.color = color; stroke.strokeWidth = width; c.drawLine(x1, y1, x2, y2, stroke) }
}

/** Ледь помітний візерунок вишиванки в тлі чату. Диктор його не бачить. */
class EmbroideryDrawable(private val p: Palette, private val density: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.6f * density; strokeCap = Paint.Cap.ROUND }
    override fun draw(c: Canvas) {
        val cell = 7f * density
        val step = cell * 10
        var y = 0f
        var row = 0
        while (y < bounds.height() + step) {
            var x = if (row % 2 == 0) 0f else step / 2
            while (x < bounds.width() + step) {
                // ромб із хрестиків
                for ((dx, dy, alt) in listOf(Triple(0, -2, false), Triple(-1, -1, false), Triple(1, -1, false), Triple(-2, 0, true), Triple(2, 0, true), Triple(-1, 1, false), Triple(1, 1, false), Triple(0, 2, false))) {
                    paint.color = if (alt) p.pattern2 else p.pattern
                    val cx = x + dx * cell; val cy = y + dy * cell; val h = cell * 0.35f
                    c.drawLine(cx - h, cy - h, cx + h, cy + h, paint); c.drawLine(cx + h, cy - h, cx - h, cy + h, paint)
                }
                x += step
            }
            y += step / 2; row++
        }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Дія з повідомленням у меню дій екранного диктора (custom accessibility action). */
/** Прапорець каже «увімкнено» чи «вимкнено» мовою програми. Без цього слово бере телефон, і бувало англійське «checked». */
class StateCheck(c: Context) : CheckBox(c) {
    override fun setChecked(v: Boolean) { super.setChecked(v); stateDescriptionCompat(context.getString(if (v) R.string.state_on else R.string.state_off)) }
    init { isChecked = false }
}
/** Один варіант зі списку: «вибрано» або «не вибрано». */
class StateRadio(c: Context) : android.widget.RadioButton(c) {
    override fun setChecked(v: Boolean) { super.setChecked(v); stateDescriptionCompat(context.getString(if (v) R.string.selected else R.string.not_selected)) }
    init { isChecked = false }
}

fun View.accessibilityActions(actions: List<Pair<String, () -> Unit>>) {
    val ids = actions.indices.map { 0x7f0a0000 + it }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            for ((i, a) in actions.withIndex()) info.addAction(AccessibilityNodeInfo.AccessibilityAction(ids[i], a.first))
        }
        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            val i = ids.indexOf(action)
            if (i >= 0) { actions[i].second(); return true }
            return super.performAccessibilityAction(host, action, args)
        }
    }
}

fun Activity.choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> onPick(i) }.setNegativeButton(R.string.cancel, null).show()
}

fun Activity.confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton(R.string.cancel, null).show()
}

fun Activity.info(title: String, message: String) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(R.string.ok, null).show()
}

fun isSystemDark(ctx: Context) = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

fun frame(ctx: Context): FrameLayout = FrameLayout(ctx)

/** Десять темних кольорів, на яких добре видно білу літеру. Однаковий ідентифікатор — завжди той самий колір. */
private val AVATAR_COLORS = intArrayOf(
    0xFF1A4FA0.toInt(), 0xFF2E7D32.toInt(), 0xFF8E3B12.toInt(), 0xFF6A1B9A.toInt(), 0xFF00695C.toInt(),
    0xFFAD1457.toInt(), 0xFF5D4037.toInt(), 0xFF283593.toInt(), 0xFFC62828.toInt(), 0xFF455A64.toInt())

fun avatarColor(key: String): Int {
    var h = 0x811C9DC5.toInt() // FNV-1a: рівномірно розкидає навіть схожі ідентифікатори
    for (ch in key) { h = h xor ch.code; h *= 0x01000193 }
    return AVATAR_COLORS[(h ushr 1) % AVATAR_COLORS.size]
}

/** Вибір кількох пунктів (прапорці). Диктор читає кожен пункт із станом «позначено». */
fun Activity.pickMany(title: String, items: List<String>, ok: String, onDone: (List<Int>) -> Unit) {
    val checked = BooleanArray(items.size)
    AlertDialog.Builder(this).setTitle(title)
        .setMultiChoiceItems(items.toTypedArray(), checked) { _, i, on -> checked[i] = on }
        .setPositiveButton(ok) { _, _ -> onDone(checked.indices.filter { checked[it] }) }
        .setNegativeButton(R.string.cancel, null).show()
}

/** Один рядок тексту. Порожній рядок теж передається (наприклад, «без тексту»). */
fun Activity.askLine(title: String, hint: String, ok: String, initial: String = "", onText: (String) -> Unit) {
    val e = android.widget.EditText(this).apply { this.hint = hint; contentDescription = hint; setText(initial); setSingleLine(false); maxLines = 4 }
    val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; val d = (20 * resources.displayMetrics.density).toInt(); setPadding(d, d / 2, d, 0); addView(e) }
    AlertDialog.Builder(this).setTitle(title).setView(box)
        .setPositiveButton(ok) { _, _ -> onText(e.text.toString().trim()) }
        .setNegativeButton(R.string.cancel, null).show()
    e.requestFocus()
}

/** «Показати пароль» (В5): прапорець під полем пароля. Диктор читає введене, коли прапорець увімкнено. */
fun Ui.showPassword(vararg fields: android.widget.EditText): CheckBox = check(ctx.getString(R.string.show_password), false) { on ->
    for (e in fields) {
        val numeric = (e.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
        val sel = e.selectionEnd
        e.inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or (if (on) InputType.TYPE_NUMBER_VARIATION_NORMAL else InputType.TYPE_NUMBER_VARIATION_PASSWORD)
            else InputType.TYPE_CLASS_TEXT or (if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
        e.typeface = android.graphics.Typeface.DEFAULT
        e.setSelection(sel.coerceIn(0, e.text.length))
    }
}
