package ua.lastivka.app

import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import org.json.JSONArray
import ua.lastivka.core.TextFormat

/** 12 (ніч), розділ 22.7: жирний, курсив, закреслений, схований — у полі повідомлення і в повідомленні. */
object TextLook {
    /** Схований текст: фон і літери одного кольору, поки не відкрили. */
    class HiddenSpan(var color: Int) : CharacterStyle() {
        override fun updateDrawState(tp: TextPaint) { tp.bgColor = color; tp.color = color }
    }

    private fun kindOf(span: Any): String? = when (span) {
        is StyleSpan -> when (span.style) { Typeface.BOLD -> "b"; Typeface.ITALIC -> "i"; else -> null }
        is StrikethroughSpan -> "s"
        is HiddenSpan -> "h"
        else -> null
    }

    private fun spanFor(k: String, hiddenColor: Int): Any = when (k) {
        "b" -> StyleSpan(Typeface.BOLD); "i" -> StyleSpan(Typeface.ITALIC); "s" -> StrikethroughSpan(); else -> HiddenSpan(hiddenColor)
    }

    fun names(a: BaseActivity) = listOf("b" to a.getString(R.string.fmt_bold), "i" to a.getString(R.string.fmt_italic), "s" to a.getString(R.string.fmt_strike), "h" to a.getString(R.string.fmt_hidden))

    /** Позначити виділене в полі. k == "" — прибрати оформлення з виділеного. */
    fun apply(input: EditText, k: String, hiddenColor: Int): Boolean {
        val st = minOf(input.selectionStart, input.selectionEnd); val en = maxOf(input.selectionStart, input.selectionEnd)
        if (st < 0 || st == en) return false
        val e = input.text
        if (k.isEmpty()) { for (sp in e.getSpans(st, en, Any::class.java)) if (kindOf(sp) != null) e.removeSpan(sp); return true }
        e.setSpan(spanFor(k, hiddenColor), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return true
    }

    /** Оформлення з поля для надсилання: з урахуванням пробілів, що обрізаються на початку. */
    fun collect(e: Editable, offset: Int, len: Int): JSONArray? {
        val out = JSONArray()
        for (sp in e.getSpans(0, e.length, Any::class.java)) {
            val k = kindOf(sp) ?: continue
            val st = (e.getSpanStart(sp) - offset).coerceIn(0, len); val en = (e.getSpanEnd(sp) - offset).coerceIn(0, len)
            if (st < en) out.put(JSONArray().put(st).put(en).put(k))
        }
        return TextFormat.clean(out, len)
    }

    fun render(text: String, fmt: JSONArray?, revealed: Boolean, hiddenColor: Int): CharSequence {
        val parts = TextFormat.parts(fmt); if (parts.isEmpty()) return text
        val s = SpannableString(text)
        for ((st, en, k) in parts) {
            if (en > text.length) continue
            if (k == "h" && revealed) continue
            s.setSpan(spanFor(k, hiddenColor), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    /** Меню над виділеним у полі і дія доступності «Оформити виділене». */
    fun choose(a: BaseActivity, input: EditText) {
        if (input.selectionStart == input.selectionEnd) { a.info(a.getString(R.string.fmt_action), a.getString(R.string.fmt_select_first)); return }
        val n = names(a) + ("" to a.getString(R.string.fmt_plain))
        a.choose(a.getString(R.string.fmt_action), n.map { it.second }) { i ->
            if (apply(input, n[i].first, a.p.text2)) a.say(a.getString(R.string.fmt_done, n[i].second, input.text.substring(minOf(input.selectionStart, input.selectionEnd), maxOf(input.selectionStart, input.selectionEnd)).take(60)))
        }
    }

    fun selectionMenu(a: BaseActivity, input: EditText): ActionMode.Callback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            names(a).forEachIndexed { i, (_, label) -> menu.add(Menu.NONE, 7001 + i, 100 + i, label) }
            return true
        }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val i = item.itemId - 7001
            if (i !in 0..3) return false
            apply(input, names(a)[i].first, a.p.text2); mode.finish(); return true
        }
        override fun onDestroyActionMode(mode: ActionMode) {}
    }
}
