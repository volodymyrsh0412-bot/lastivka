package ua.lastivka.app

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import ua.lastivka.core.Event

/**
 * Окремий екран тем групи (3.3): у кожної теми — скільки нових. Дотик відкриває тему,
 * «Назад» з теми повертає сюди. Довгий дотик — дії з темою.
 */
class TopicsActivity : BaseActivity() {
    private lateinit var gid: String
    private lateinit var body: LinearLayout
    private val listener: (Event) -> Unit = { e -> if (e is Event.GroupChanged && e.group == gid || e is Event.MessagesChanged && e.chatId == gid) runOnUiThread { build() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gid = intent.getStringExtra("group") ?: run { finish(); return }
        body = screen(getString(R.string.topics_screen, m.chatTitle(gid))) {}
    }

    override fun onStart() { super.onStart(); m.addListener(listener); build() }
    override fun onStop() { super.onStop(); m.removeListener(listener) }

    private fun open(topic: String?) {
        startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", gid).apply { if (topic != null) putExtra("topic", topic) })
    }

    private fun build() {
        val g = m.store.group(gid) ?: return
        body.removeAllViews()
        val admin = g.isAdmin(m.userId)
        val total = m.topicsUnread(gid)
        body.addView(ui.row(getString(R.string.topic_all), if (total > 0) getString(R.string.new_count, total) else "") { open(null) })
        m.nextUnreadTopic(gid, null)?.let { nt ->
            body.addView(ui.row(getString(R.string.topic_next_unread, name(nt), m.topicUnread(gid, nt)), "") { open(nt) })
        }
        val keys = listOf("") + m.topics(gid).map { it.id }
        for (k in keys) {
            val t = m.topics(gid).firstOrNull { it.id == k }
            val n = m.topicUnread(gid, k)
            val marks = listOfNotNull(
                if (n > 0) getString(R.string.new_count, n) else null,
                if (t?.pinned == true) getString(R.string.topic_pinned) else null,
                if (t?.closed == true) getString(R.string.topic_closed) else null,
                if (m.topicMuted(gid, k)) getString(R.string.topic_muted) else null)
            val row = ui.row(name(k), marks.joinToString(", ")) { open(k) }
            row.setOnLongClickListener { actions(k, admin); true }
            // Для диктора — ті самі дії без довгого дотику.
            row.accessibilityActions(listOf(getString(R.string.topic_actions) to { actions(k, admin) }))
            body.addView(row)
        }
        if (m.canCreateTopic(gid)) body.addView(ui.button(getString(R.string.topic_new), quiet = true) {
            askLine(getString(R.string.topic_new), getString(R.string.topic_name), getString(R.string.save)) { n ->
                if (n.isNotEmpty()) task({ m.createTopic(gid, n) }, { build() })
            }
        })
        if (total > 0) body.addView(ui.button(getString(R.string.topics_mark_all_read), quiet = true) { bg { m.markTopicRead(gid, null) } })
    }

    private fun name(k: String): String = if (k.isEmpty()) getString(R.string.topic_general) else m.topics(gid).firstOrNull { it.id == k }?.title ?: getString(R.string.topic_general)

    private fun actions(k: String, admin: Boolean) {
        val t = m.topics(gid).firstOrNull { it.id == k }
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        acts.add(getString(R.string.topic_open) to { open(k) })
        if (m.topicUnread(gid, k) > 0) acts.add(getString(R.string.mark_read) to { bg { m.markTopicRead(gid, k) } })
        acts.add(getString(if (m.topicMuted(gid, k)) R.string.topic_unmute else R.string.topic_mute) to { m.setTopicMuted(gid, k, !m.topicMuted(gid, k)) })
        if (admin && t != null) {
            acts.add(getString(R.string.topic_rename) to {
                askLine(getString(R.string.topic_rename), getString(R.string.topic_name), getString(R.string.save), t.title) { n -> if (n.isNotEmpty()) task({ m.editTopic(gid, k, title = n) }, { build() }) }
            })
            acts.add(getString(if (t.closed) R.string.topic_reopen else R.string.topic_close) to { task({ m.editTopic(gid, k, closed = !t.closed) }, { build() }) })
            acts.add(getString(if (t.pinned) R.string.unpin else R.string.pin) to { task({ m.editTopic(gid, k, pinned = !t.pinned) }, { build() }) })
            acts.add(getString(R.string.topic_delete) to {
                confirm(getString(R.string.topic_delete), getString(R.string.topic_delete_q, t.title), getString(R.string.delete)) { task({ m.editTopic(gid, k, delete = true) }, { build() }) }
            })
        }
        choose(name(k), acts.map { it.first }) { acts[it].second() }
    }
}
