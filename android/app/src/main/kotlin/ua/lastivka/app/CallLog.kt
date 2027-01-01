package ua.lastivka.app

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import ua.lastivka.core.Event
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Завдання 12: журнал дзвінків переїхав із вкладки «Дзвінки» в «Налаштування» (вкладку зайняла «Вітальня»).
 * Вміст той самий: дзвінки, «Очистити», попередження про дозволи для дзвінків. Дзвонити можна з чату.
 */
class CallLogActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        setContentView(callsView())
        m.addListener(listener)
    }

    override fun onDestroy() { super.onDestroy(); if (app.messengerReady) m.removeListener(listener) }

    fun pickFriend(title: String, onPick: (ua.lastivka.core.model.Contact) -> Unit) {
        val friends = m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }
        if (friends.isEmpty()) { info(title, getString(R.string.no_friends_yet)); return }
        choose(title, friends.map { it.name }) { onPick(friends[it]) }
    }


    private var callsList: LinearLayout? = null
    private val listener: (Event) -> Unit = { e -> runOnUiThread { if (e is Event.CallsChanged) callsList?.let { fillCalls(it) } } }

    /** Журнал: вхідні, вихідні, пропущені. Один дотик — передзвонити тим самим видом дзвінка. */
    private fun callsView(): View {
        val col = ui.vertical(16)
        col.addView(ui.title(getString(R.string.call_log_title)))
        // Без Firebase дзвінок доходить лише тоді, коли програма на зв'язку (2.7): кажемо про це чесно.
        if (!m.settingBool("always_connected", false) && !Push.working(this))
            col.addView(ui.text(getString(R.string.calls_need_always), 16, p.text2))
        col.addView(ui.button(getString(R.string.calls_new), quiet = true) {
            pickFriend(getString(R.string.calls_new)) { f -> choose(f.name, listOf(getString(R.string.voice_call), getString(R.string.video_call))) { CallActivity.start(this, f.id, it == 1) } }
        })
        val list = ui.vertical().also { callsList = it }
        col.addView(list)
        fillCalls(list)
        return ui.scroll(col)
    }

    private fun callTime(ts: Long): String = if (DateUtils.isToday(ts)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
        else Lang.date(this, "dMMMMHHmm", ts)

    private fun fillCalls(list: LinearLayout) {
        list.removeAllViews()
        val log = m.callLog()
        if (log.isEmpty()) { list.addView(ui.text(getString(R.string.calls_empty), 17, p.text2)); return }
        for (c in log) {
            val name = m.chatTitle(c.peer)
            val kind = getString(if (c.video) R.string.video_call else R.string.voice_call)
            val res = when (c.result) {
                "answered" -> getString(if (c.outgoing) R.string.call_log_out else R.string.call_log_in) + (if (c.duration > 0) ", " + CallActivity.formatDuration(c.duration) else "")
                "missed" -> getString(R.string.call_log_missed)
                "rejected" -> getString(if (c.outgoing) R.string.call_log_declined_by else R.string.call_log_declined)
                "no_answer" -> getString(R.string.call_log_no_answer)
                "busy" -> getString(R.string.call_log_busy)
                "not_allowed" -> getString(R.string.call_log_not_allowed)
                "cancelled" -> getString(R.string.call_log_cancelled)
                else -> getString(R.string.call_log_failed)
            }
            val missed = c.result == "missed"
            val row = ui.horizontal().apply {
                setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10)); minimumHeight = ui.dp(64); background = ui.ripple(null); isClickable = true; isFocusable = true
                contentDescription = "$name, $res, $kind, ${callTime(c.ts)}. " + getString(R.string.call_back_hint)
                setOnClickListener { CallActivity.start(this@CallLogActivity, c.peer, c.video) }
                setOnLongClickListener {
                    choose(name, listOf(getString(R.string.voice_call), getString(R.string.video_call), getString(R.string.write_message))) { i ->
                        when (i) { 0 -> CallActivity.start(this@CallLogActivity, c.peer, false); 1 -> CallActivity.start(this@CallLogActivity, c.peer, true)
                            else -> startActivity(Intent(this@CallLogActivity, ChatActivity::class.java).putExtra("chat", c.peer)) }
                    }; true
                }
            }
            row.addView(ui.avatar(name, c.peer, photo = m.avatarFile(c.peer)))
            val mid = ui.vertical().apply { setPadding(ui.dp(14), 0, ui.dp(8), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            mid.addView(TextView(this).apply { text = name; textSize = 18f; setTextColor(if (missed) p.danger else p.text); setTypeface(null, Typeface.BOLD) })
            // Зб. 11, пункт 9: стрілка — вихідний, вхідний, пропущений (червоним). Для диктора рядок той самий.
            val arrow = when { missed -> R.drawable.ic_call_missed; c.outgoing -> R.drawable.ic_call_made; else -> R.drawable.ic_call_received }
            val line = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(android.widget.ImageView(this).apply { setImageResource(arrow); imageTintList = android.content.res.ColorStateList.valueOf(if (missed) p.danger else p.text2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)).apply { marginEnd = ui.dp(6) })
            line.addView(TextView(this).apply { text = "$res · $kind · ${callTime(c.ts)}"; textSize = 15f; setTextColor(if (missed) p.danger else p.text2) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            mid.addView(line)
            row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(android.widget.ImageView(this).apply { setImageResource(if (c.video) R.drawable.ic_videocam else R.drawable.ic_call); imageTintList = android.content.res.ColorStateList.valueOf(p.blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)))
            list.addView(row)
        }
        list.addView(ui.button(getString(R.string.calls_clear), quiet = true) { confirm(getString(R.string.calls_clear), getString(R.string.calls_clear_q), getString(R.string.delete)) { m.clearCallLog() } })
    }
}
