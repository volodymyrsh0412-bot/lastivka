package ua.lastivka.app

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.app.AlertDialog
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Плеєр угорі екрана (11.5): на головному — під вкладками, у чаті — під назвою. Маленькі кнопки притиснуті праворуч:
 * «Швидкість», «Попереднє», «Пауза», «Наступне», «Закрити». Лишається й тоді, коли запис дограв, доки людина сама не закриє.
 * Сам нічого не озвучує: диктор читає кнопку, лише коли на неї наведуть.
 */
class PlayerStrip(private val a: BaseActivity, private val onChange: () -> Unit = {}) {
    private val ui = a.ui
    private val p = a.p
    private val title = ui.text("", 14, p.text2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setTypeface(null, Typeface.NORMAL) }
    private val speed = TextView(a)
    private val prev = small(R.drawable.ic_skip_previous, R.string.player_prev, p.text) { VoicePlayer.prev(a) }
    private val play = small(R.drawable.ic_pause, R.string.pause, p.blue) { VoicePlayer.pauseOrResume() }
    private val next = small(R.drawable.ic_skip_next, R.string.player_next, p.text) { VoicePlayer.next(a) }
    val view: LinearLayout = ui.horizontal()
    private val listener: () -> Unit = { refresh() }

    init {
        view.setBackgroundColor(p.surface); view.setPadding(ui.dp(12), 0, ui.dp(2), 0); view.visibility = View.GONE; view.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        view.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        speed.apply {
            textSize = 13f; setTextColor(p.blue); gravity = Gravity.CENTER; isClickable = true; isFocusable = true; background = ui.ripple(null)
            setOnClickListener { val s = VoicePlayer.nextSpeed(a); a.say(a.getString(R.string.player_speed, speedText(s))) }
            setOnLongClickListener { speedDialog(); true }
        }
        holdToSeek(prev, -1); holdToSeek(next, 1)
        // Значки малі (20 dp), а місце для дотику лишається 48 dp, щоб легко влучити.
        for (b in listOf(speed, prev, play, next, small(R.drawable.ic_close, R.string.player_close, p.text) { VoicePlayer.close() }))
            view.addView(b, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        val seek = listOf<Pair<String, () -> Unit>>(a.getString(R.string.player_back10) to { VoicePlayer.seekBy(-10_000) }, a.getString(R.string.player_fwd10) to { VoicePlayer.seekBy(10_000) })
        for (b in listOf(prev, play, next)) b.accessibilityActions(seek)
    }

    private fun small(icon: Int, desc: Int, tint: Int, go: () -> Unit): ImageButton =
        ui.icon(icon, a.getString(desc), tint) { go() }.apply { scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE; setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14)) }

    fun start() { VoicePlayer.addListener(listener); refresh() }
    fun stop() { VoicePlayer.removeListener(listener) }

    private fun speedText(p: Int): String = if (p % 100 == 0) "${p / 100}×" else "%.1f×".format(p / 100f).replace('.', ',')

    private fun refresh() {
        VoicePlayer.lastError?.let { VoicePlayer.lastError = null; ChatSounds.play(a, "error"); a.info(a.getString(R.string.voice_message), a.getString(R.string.player_error)) }
        val item = VoicePlayer.shown
        val v = if (item == null) View.GONE else View.VISIBLE
        if (view.visibility != v) view.visibility = v
        if (item != null) {
            if (title.text.toString() != item.title) title.text = item.title
            val playing = VoicePlayer.playing && VoicePlayer.currentId == item.msgId
            val d = a.getString(if (playing) R.string.pause else R.string.play)
            if (play.contentDescription?.toString() != d) { play.contentDescription = d; play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow) }
            val s = speedText(VoicePlayer.speedPercent(a))
            if (speed.text.toString() != s) { speed.text = s; speed.contentDescription = a.getString(R.string.player_speed, s) }
            prev.alpha = if (VoicePlayer.hasPrev() || VoicePlayer.position > 3000) 1f else 0.5f
            next.alpha = if (VoicePlayer.hasNext()) 1f else 0.5f
        }
        onChange()
    }

    /** «Попереднє» й «Наступне»: утримання перемотує, доки тримають; відпустили — грає далі з цього місця. */
    private fun holdToSeek(b: View, dir: Int) {
        var seeking = false
        val step = object : Runnable { override fun run() { if (!seeking) return; VoicePlayer.seekBy(dir * 3000); b.postDelayed(this, 300) } }
        b.setOnLongClickListener { seeking = true; a.say(a.getString(R.string.player_rewinding)); b.post(step); true }
        b.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) seeking = false; false }
    }

    private fun speedDialog() {
        val box = ui.vertical(20)
        box.addView(ui.slider(a.getString(R.string.player_speed_pick), 30, (VoicePlayer.speedPercent(a) - 50) / 5, { "${50 + it * 5} %" }) { VoicePlayer.setSpeed(a, 50 + it * 5) })
        AlertDialog.Builder(a).setTitle(R.string.player_speed_pick).setView(box).setPositiveButton(R.string.ok, null).show()
    }
}
