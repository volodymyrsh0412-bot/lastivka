package ua.lastivka.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import ua.lastivka.core.Messenger

/*
 * 12 (ніч), розділ 21. Емодзі: панель на місці клавіатури, назви з відкритих даних Unicode CLDR (docs/licenzii.md),
 * пошук п'ятьма мовами, колір шкіри дією доступності, «Гортати» (від початку вимкнено), рухомі емодзі (від початку вимкнено),
 * будь-який емодзі як реакція. Таблицю робить tools/make_emoji.py. З коду Ніки нічого не взято.
 */

class EmojiEntry(val e: String, val cat: Int, val tone: Boolean, val names: Array<String>, val words: Array<String>)

object EmojiData {
    private val LANGS = listOf("uk", "ru", "en", "pl", "de", "be", "lt", "lv", "et", "cs", "sk", "sl", "hr", "mk")
    val TONES = listOf("\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF")
    const val CATEGORIES = 10
    @Volatile private var all: List<EmojiEntry>? = null
    @Volatile private var byKey: Map<String, EmojiEntry> = emptyMap()
    /** Чи вміє шрифт телефона намалювати. У тестах можна підмінити. */
    internal var canDraw: (String) -> Boolean = { s -> try { Paint().hasGlyph(s) } catch (e: Exception) { true } }

    @Synchronized fun load(ctx: Context): List<EmojiEntry> {
        all?.let { return it }
        val out = ArrayList<EmojiEntry>(2000)
        ctx.assets.open("emoji/emoji.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (ln in lines) {
                val c = ln.split('\t'); if (c.size < 3 + 2 * LANGS.size) continue
                if (!canDraw(c[0])) continue
                out.add(EmojiEntry(c[0], c[1].toInt(), c[2] == "1", Array(LANGS.size) { c[3 + it * 2] }, Array(LANGS.size) { c[4 + it * 2] }))
            }
        }
        byKey = out.associateBy { key(it.e) }
        all = out
        return out
    }

    fun loaded() = all != null

    private fun key(e: String) = e.replace("\uFE0F", "").let { s -> TONES.fold(s) { a, t -> a.replace(t, "") } }

    fun lang(ctx: Context): Int = LANGS.indexOf(ctx.resources.configuration.locales[0].language).takeIf { it >= 0 } ?: 2

    fun entry(e: String): EmojiEntry? = byKey[key(e)]

    /** Назва мовою програми; з кольором шкіри — ще й колір. */
    fun name(ctx: Context, e: String): String? {
        val x = entry(e) ?: return null
        val n = x.names[lang(ctx)]
        val t = TONES.indexOfFirst { e.contains(it) }
        return if (t >= 0) n + ", " + ctx.getString(toneName(t + 1)) else n
    }

    fun toneName(t: Int) = listOf(R.string.emoji_tone_0, R.string.emoji_tone_1, R.string.emoji_tone_2, R.string.emoji_tone_3, R.string.emoji_tone_4, R.string.emoji_tone_5)[t]

    /** Емодзі з кольором шкіри: тон іде одразу після першого символу (для простих, з однією людиною). */
    fun withTone(x: EmojiEntry, tone: Int): String {
        if (!x.tone || tone !in 1..5) return x.e
        val base = x.e.replace("\uFE0F", "")
        val first = base.offsetByCodePoints(0, 1)
        return base.substring(0, first) + TONES[tone - 1] + base.substring(first)
    }

    private fun norm(s: String) = s.lowercase().replace('\'', '’').replace('ʼ', '’').replace('ё', 'е')

    /** Пошук словом будь-якою з мов програми (з 13 — чотирнадцяти). Спершу ті, чия назва мовою програми починається з цього слова. */
    fun search(ctx: Context, q: String): List<EmojiEntry> {
        val w = norm(q.trim()); if (w.isEmpty()) return emptyList()
        val l = lang(ctx)
        val list = all ?: return emptyList()
        val hits = list.filter { x -> x.names.indices.any { i -> norm(x.names[i]).contains(w) || norm(x.words[i]).split(' ').any { it.startsWith(w) } } }
        return hits.sortedWith(compareBy({ if (norm(it.names[l]).startsWith(w)) 0 else if (norm(it.names[l]).contains(w)) 1 else 2 }, { it.names[l].length }))
    }

    fun category(c: Int): List<EmojiEntry> = all?.filter { it.cat == c } ?: emptyList()

    // Недавні — для акаунта, до 30.
    fun recent(m: Messenger): List<String> = m.setting("emoji_recent", "").split(' ').filter { it.isNotEmpty() }
    fun addRecent(m: Messenger, e: String) { m.setSetting("emoji_recent", (listOf(e) + recent(m).filter { it != e }).take(30).joinToString(" ")) }
    fun tone(m: Messenger) = m.setting("emoji_tone", "0").toIntOrNull() ?: 0
}

/** Панель емодзі під полем повідомлення, на місці клавіатури. */
class EmojiPanel(private val a: BaseActivity, private val input: EditText, private val onPick: ((String) -> Unit)? = null) {
    private val m = a.m
    private val ui = a.ui
    val view: LinearLayout = ui.vertical().apply { setBackgroundColor(a.p.surface); visibility = View.GONE }
    private val grid = GridView(a)
    private val search = ui.input(a.getString(R.string.emoji_search))
    private val cats = ArrayList<TextView>()
    private var shown: List<EmojiEntry> = emptyList()
    private var recentMode = false
    private var category = 1
    private val main = Handler(Looper.getMainLooper())
    private var autoBtn: TextView? = null
    private var autoIndex = -1
    private var autoRunning = false
    private var expectFocus: View? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
            val x = shown[i]
            val t = (convert as? TextView) ?: TextView(a).apply {
                textSize = 28f; gravity = Gravity.CENTER; minHeight = ui.dp(52); minWidth = ui.dp(48)
                isClickable = true; isFocusable = true
            }
            val shownE = if (recentMode) x.e else EmojiData.withTone(x, EmojiData.tone(m))
            t.text = shownE
            t.contentDescription = x.names[EmojiData.lang(a)]
            t.setOnClickListener { stopAuto(); pick(shownE, x) }
            t.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                    if (x.tone) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.emoji_tone_action, a.getString(R.string.emoji_tone)))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (action == R.id.emoji_tone_action) { chooseTone(); return true }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
            return t
        }
    }

    init { build() }

    private fun build() {
        val top = ui.horizontal().apply { setPadding(ui.dp(4), ui.dp(4), ui.dp(4), 0) }
        top.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        search.contentDescription = a.getString(R.string.emoji_search)
        if (onPick == null) top.addView(ui.button(a.getString(R.string.emoji_erase), quiet = true) { eraseLast() })
        top.addView(ui.button(a.getString(R.string.emoji_close), quiet = true) { hide() })
        view.addView(top)
        if (m.settingBool("emoji_auto", false)) {
            autoBtn = ui.button(a.getString(R.string.emoji_auto), quiet = true) { if (autoRunning) stopAuto() else startAuto() }
            view.addView(autoBtn)
        }
        val row = ui.horizontal()
        for (c in 0 until EmojiData.CATEGORIES) {
            val b = ui.button(a.getString(catName(c)), quiet = true) { selectCategory(c, announce = true) }
            cats.add(b); row.addView(b)
        }
        view.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        grid.numColumns = GridView.AUTO_FIT; grid.columnWidth = ui.dp(52); grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.adapter = adapter
        applySpeed()
        // Будь-який рух пальцем зупиняє «Гортати».
        grid.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) stopAuto(); false }
        grid.setOnHoverListener { _, e -> if (autoRunning && e.actionMasked == MotionEvent.ACTION_HOVER_ENTER) stopAuto(); false }
        grid.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
                if (autoRunning && event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && child !== expectFocus) stopAuto()
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        view.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(240)))
        search.addTextChangedListener(object : TextWatcher {
            private val say = Runnable { a.say(if (shown.isEmpty()) a.getString(R.string.emoji_none) else a.getString(R.string.emoji_found, shown.size)) }
            override fun afterTextChanged(s: Editable) {
                stopAuto()
                val q = s.toString()
                if (q.isBlank()) { selectCategory(category, announce = false); return }
                recentMode = false; shown = EmojiData.search(a, q).take(300); adapter.notifyDataSetChanged()
                main.removeCallbacks(say); main.postDelayed(say, 900)
            }
            override fun beforeTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
        })
    }

    private fun catName(c: Int) = listOf(R.string.emoji_cat_0, R.string.emoji_cat_1, R.string.emoji_cat_2, R.string.emoji_cat_3, R.string.emoji_cat_4, R.string.emoji_cat_5, R.string.emoji_cat_6, R.string.emoji_cat_7, R.string.emoji_cat_8, R.string.emoji_cat_9)[c]

    /** Швидкість з повзунка: і для самостійного гортання, і для прокручування списку. */
    private fun speed() = (m.setting("emoji_speed", "5").toIntOrNull() ?: 5).coerceIn(1, 10)

    private fun applySpeed() {
        val s = speed()
        grid.setFriction(android.view.ViewConfiguration.getScrollFriction() * (11 - s) / 5f)
        grid.setVelocityScale(s / 5f)
    }

    val isShown get() = view.visibility == View.VISIBLE

    fun show() {
        a.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
        view.visibility = View.VISIBLE
        if (!EmojiData.loaded()) {
            shown = emptyList(); adapter.notifyDataSetChanged()
            a.task({ EmojiData.load(a) }, { first() })
        } else first()
    }

    private fun first() {
        val hasRecent = EmojiData.recent(m).isNotEmpty()
        selectCategory(if (hasRecent) 0 else 1, announce = false)
        cats[if (hasRecent) 0 else 1].let { b -> main.postDelayed({ b.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED); b.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 300) }
    }

    fun hide() { stopAuto(); view.visibility = View.GONE; input.requestFocus() }

    private fun selectCategory(c: Int, announce: Boolean) {
        stopAuto()
        category = c
        recentMode = c == 0
        shown = if (c == 0) EmojiData.recent(m).map { e -> EmojiData.entry(e)?.let { EmojiEntry(e, 0, false, it.names, it.words) } ?: EmojiEntry(e, 0, false, Array(5) { e }, Array(5) { "" }) }
                else EmojiData.category(c)
        adapter.notifyDataSetChanged(); grid.setSelection(0)
        for ((i, b) in cats.withIndex()) { b.isSelected = i == c; b.stateDescriptionCompat(if (i == c) a.getString(R.string.emoji_cat_state, shown.size) else "") }
        if (announce) a.say(if (c == 0 && shown.isEmpty()) a.getString(R.string.emoji_recent_empty) else a.getString(catName(c)) + ", " + a.getString(R.string.emoji_cat_state, shown.size))
    }

    private fun pick(e: String, x: EmojiEntry) {
        EmojiData.addRecent(m, e)
        val name = EmojiData.name(a, e) ?: x.names[EmojiData.lang(a)]
        if (onPick != null) { onPick.invoke(e); return }
        val st = maxOf(0, minOf(input.selectionStart, input.selectionEnd)); val en = maxOf(0, maxOf(input.selectionStart, input.selectionEnd))
        input.text.replace(st, en, e)
        input.setSelection(st + e.length)
        a.say(a.getString(R.string.emoji_added, name))
    }

    /** «Стерти останнє»: один знак (ціле емодзі) перед курсором. */
    fun eraseLast() {
        val text = input.text
        val end = maxOf(0, input.selectionStart)
        if (end == 0) { a.say(a.getString(R.string.emoji_nothing_erase)); return }
        val start = EmojiText.previousGrapheme(text.toString(), end)
        val gone = text.substring(start, end)
        text.delete(start, end); input.setSelection(start)
        a.say(a.getString(R.string.emoji_erased, EmojiData.name(a, gone) ?: gone))
    }

    private fun chooseTone() {
        val names = (0..5).map { a.getString(EmojiData.toneName(it)) }
        a.choose(a.getString(R.string.emoji_tone), names) { t ->
            m.setSetting("emoji_tone", t.toString()); adapter.notifyDataSetChanged()
            a.say(a.getString(R.string.emoji_tone_set, names[t]))
        }
    }

    // ---------- «Гортати»: від емодзі до емодзі, кожен називається; подвійний дотик вибирає названий

    private fun startAuto() {
        if (shown.isEmpty()) return
        autoRunning = true; autoIndex = grid.firstVisiblePosition.coerceAtLeast(0) - 1
        autoBtn?.text = a.getString(R.string.emoji_auto_stop)
        step()
    }

    private fun stopAuto() {
        if (!autoRunning) return
        autoRunning = false; main.removeCallbacks(stepper); expectFocus = null
        autoBtn?.text = a.getString(R.string.emoji_auto)
    }

    private val stepper = Runnable { step() }

    private fun step() {
        if (!autoRunning || view.visibility != View.VISIBLE) { stopAuto(); return }
        autoIndex++
        if (autoIndex >= shown.size) { stopAuto(); return }
        val s = speed()
        grid.smoothScrollToPositionFromTop(autoIndex, ui.dp(40), 900 - s * 80)
        val x = shown[autoIndex]
        main.postDelayed({
            if (!autoRunning) return@postDelayed
            val v = grid.getChildAt(autoIndex - grid.firstVisiblePosition)
            val reader = a.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            if (v != null && reader) { expectFocus = v; v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
            else a.say(x.names[EmojiData.lang(a)])
        }, 150)
        // Назва має встигнути прозвучати: пауза від повзунка плюс довжина назви.
        val pause = 2600L - s * 200 + x.names[EmojiData.lang(a)].length * 60L
        main.postDelayed(stepper, pause)
    }
}

/** Межі знаків: ціле емодзі (з кольором шкіри, прапор, родина) — один знак. */
object EmojiText {
    fun previousGrapheme(s: String, end: Int): Int {
        val it = android.icu.text.BreakIterator.getCharacterInstance()
        it.setText(s)
        val p = it.preceding(end.coerceAtMost(s.length))
        return if (p == android.icu.text.BreakIterator.DONE) 0 else p
    }

    /** Повідомлення — одне емодзі (без іншого тексту). */
    fun single(s: String): String? {
        val t = s.trim(); if (t.isEmpty() || t.length > 16) return null
        val it = android.icu.text.BreakIterator.getCharacterInstance(); it.setText(t)
        if (it.next() != t.length) return null
        return t.takeIf { EmojiData.entry(it) != null || EmojiMotion.kindOf(it) != null }
    }
}

/**
 * «Рухомі емодзі» (від початку вимкнено): близько 30 найуживаніших трохи рухаються, коли стоять у повідомленні самі.
 * Рух свій: масштаб, поворот, зсув і кілька цяток для салюту. Диктор нічого не чує: вигляд не змінюється для нього.
 * Не рухаються, якщо в телефоні вимкнено анімації або ввімкнено економію батареї. Три кола, коли повідомлення з'явилося на екрані, і стоп.
 */
object EmojiMotion {
    private const val BEAT = 1; private const val SHAKE = 2; private const val BURST = 3; private const val WAVE = 4; private const val BOUNCE = 5; private const val SPIN = 6
    private val kinds: Map<String, Int> = mapOf(
        "❤" to BEAT, "🧡" to BEAT, "💛" to BEAT, "💚" to BEAT, "💙" to BEAT, "💜" to BEAT, "🖤" to BEAT, "🤍" to BEAT, "💖" to BEAT, "💕" to BEAT, "😍" to BEAT, "🥰" to BEAT, "😘" to BEAT,
        "😂" to SHAKE, "🤣" to SHAKE, "😆" to SHAKE, "😄" to SHAKE, "😡" to SHAKE, "😱" to SHAKE,
        "🎉" to BURST, "🎆" to BURST, "🎇" to BURST, "✨" to BURST, "🥳" to BURST,
        "👋" to WAVE, "👍" to BOUNCE, "👏" to BOUNCE, "🙏" to BOUNCE, "😊" to BOUNCE, "🔥" to BOUNCE, "😢" to BOUNCE, "😭" to BOUNCE,
        "⭐" to SPIN, "🌟" to SPIN,
    )
    val count get() = kinds.size

    fun kindOf(e: String): Int? = kinds[e.replace("\uFE0F", "").let { s -> EmojiData.TONES.fold(s) { a, t -> a.replace(t, "") } }]

    fun allowed(ctx: Context, m: Messenger): Boolean {
        if (!m.settingBool("emoji_motion", false)) return false
        if (!ValueAnimator.areAnimatorsEnabled()) return false
        if (ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return false
        return true
    }

    /** Повісити рух на подання з самим емодзі. Почнеться, коли подання з'явиться на екрані; зникне — зупиниться. */
    fun attach(v: TextView, e: String) {
        val k = kindOf(e) ?: return
        v.textSize = v.textSize / v.resources.displayMetrics.scaledDensity * 2.2f
        var anim: ValueAnimator? = null
        var burst: Burst? = null
        fun stop() { anim?.cancel(); anim = null; v.scaleX = 1f; v.scaleY = 1f; v.rotation = 0f; v.translationX = 0f; v.translationY = 0f; burst?.let { v.overlay.remove(it) }; burst = null }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) {
                stop()
                if (k == BURST) { burst = Burst(v).also { v.overlay.add(it) } }
                anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = if (k == SHAKE) 700 else 1000; repeatCount = 2
                    addUpdateListener { va ->
                        if (!v.isShown) { cancel(); return@addUpdateListener }
                        val f = va.animatedValue as Float
                        val s = Math.sin(f * Math.PI * 2).toFloat()
                        when (k) {
                            BEAT -> { val b = 1f + 0.12f * Math.abs(Math.sin(f * Math.PI * 2)).toFloat(); v.scaleX = b; v.scaleY = b }
                            SHAKE -> { v.translationX = s * v.width * 0.05f; v.rotation = s * 6f }
                            WAVE -> v.rotation = s * 18f
                            BOUNCE -> v.translationY = -Math.abs(s) * v.height * 0.08f
                            SPIN -> v.rotation = f * 360f
                            BURST -> { burst?.progress = f; v.invalidate() }
                        }
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(x: android.animation.Animator) { stop() } })
                    start()
                }
            }
            override fun onViewDetachedFromWindow(x: View) { stop() }
        })
    }

    /** Цятки, що розлітаються від середини (салют). Лише малюнок, для диктора його немає. */
    private class Burst(val host: View) : Drawable() {
        var progress = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val colors = intArrayOf(0xFFE53935.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFFFB8C00.toInt())
        init { setBounds(0, 0, 10_000, 10_000) }
        override fun draw(c: Canvas) {
            val cx = host.width / 2f; val cy = host.height / 2f; val r = minOf(host.width, host.height) * 0.55f * progress
            paint.alpha = ((1f - progress) * 255).toInt()
            for (i in 0 until 12) {
                val ang = i * Math.PI / 6
                paint.color = colors[i % colors.size]; paint.alpha = ((1f - progress) * 255).toInt()
                c.drawCircle(cx + (Math.cos(ang) * r).toFloat(), cy + (Math.sin(ang) * r).toFloat(), host.height * 0.04f, paint)
            }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("old") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** Вибір будь-якого емодзі (реакція): та сама панель у вікні. */
object EmojiPicker {
    fun show(a: BaseActivity, done: (String) -> Unit) {
        val dummy = EditText(a)
        var dlg: android.app.AlertDialog? = null
        val panel = EmojiPanel(a, dummy) { e -> dlg?.dismiss(); done(e) }
        dlg = android.app.AlertDialog.Builder(a).setTitle(R.string.emoji_react_title).setView(panel.view).setNegativeButton(R.string.cancel, null).create()
        panel.view.visibility = View.VISIBLE
        dlg.setOnShowListener { panel.show() }
        dlg.show()
    }
}
