package ua.lastivka.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import ua.lastivka.core.Messenger
import ua.lastivka.core.Rooms
import ua.lastivka.core.net.ApiException

/**
 * Завдання 12: вкладка «Вітальня» (замість «Дзвінків»). Своя кімната зверху, далі кімнати, куди прийняли.
 * Диктор читає кожну кімнату одним реченням. Кількість людей оновлюється тихо, фокус не стрибає.
 * Подвійний дотик — зайти. Подвійний дотик з утриманням — розгорнути список псевдонімів усередині.
 */
class LoungeView(private val a: BaseActivity) {
    private val m: Messenger get() = a.m
    private val main = Handler(Looper.getMainLooper())
    private val col = a.ui.vertical(16)
    private val createBtn = a.ui.button(a.getString(R.string.room_create)) { RoomFlows.create(a) }
    private val list = a.ui.vertical()
    private val empty = a.ui.text(a.getString(R.string.lounge_empty), 17, a.p.text2).apply { setPadding(0, a.ui.dp(24), 0, a.ui.dp(8)) }
    private val rows = HashMap<String, Row>()
    private val expanded = HashSet<String>()
    val view: View

    private class Row(val box: LinearLayout, val line: TextView, val sub: TextView, val names: TextView)

    init {
        col.addView(a.ui.title(a.getString(R.string.tab_lounge)))
        col.addView(createBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, a.ui.dp(8), 0, a.ui.dp(8)) })
        col.addView(empty)
        col.addView(list)
        view = a.ui.scroll(col)
        update()
    }

    private val tick = object : Runnable { override fun run() { refresh(); main.postDelayed(this, 30_000) } }
    fun start() { main.removeCallbacks(tick); main.post(tick) }
    fun stop() { main.removeCallbacks(tick) }

    private fun refresh() { a.bg { try { m.rooms.refreshList() } catch (e: Exception) { }; a.runOnUiThread { update() } } }

    /** Перебудувати список, не чіпаючи рядків, що лишилися: фокус диктора не зсувається. */
    fun update() {
        val rooms = m.rooms.list()
        createBtn.visibility = if (rooms.any { it.owner == m.userId }) View.GONE else View.VISIBLE
        empty.visibility = if (rooms.isEmpty()) View.VISIBLE else View.GONE
        val ids = rooms.map { it.id }
        for (id in rows.keys.toList()) if (id !in ids) { list.removeView(rows[id]!!.box); rows.remove(id) }
        for ((i, r) in rooms.withIndex()) {
            val row = rows[r.id] ?: makeRow(r).also { rows[r.id] = it }
            if (list.indexOfChild(row.box) != i) { list.removeView(row.box); list.addView(row.box, i) }
            fill(row, r)
        }
    }

    private fun makeRow(r: Rooms.Room): Row {
        val line = a.ui.text("", 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val sub = a.ui.text("", 15, a.p.text2).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val names = a.ui.text("", 16).apply { visibility = View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setPadding(a.ui.dp(12), a.ui.dp(4), 0, 0) }
        val box = a.ui.vertical().apply {
            setPadding(a.ui.dp(12), a.ui.dp(12), a.ui.dp(12), a.ui.dp(12)); minimumHeight = a.ui.dp(64)
            isClickable = true; isFocusable = true; isLongClickable = true; background = a.ui.ripple(null, a.p.text)
            addView(line); addView(sub); addView(names)
        }
        val id = r.id
        box.setOnClickListener { RoomFlows.open(a, id) }
        box.setOnLongClickListener { toggle(id); true }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, a.ui.dp(8)) }
        box.layoutParams = lp
        box.background = a.ui.ripple(a.ui.rounded(a.p.surface, 14), a.p.text)
        return Row(box, line, sub, names)
    }

    private fun fill(row: Row, r: Rooms.Room) {
        val mine = r.owner == m.userId
        val sentence = RoomText.summary(a, r, withName = true)
        row.line.text = r.name
        row.sub.text = RoomText.summary(a, r, withName = false)
        val open = r.id in expanded
        val here = r.here().map { it.nick }
        row.names.text = if (here.isEmpty()) a.getString(R.string.room_nobody) else here.joinToString(", ")
        row.names.visibility = if (open) View.VISIBLE else View.GONE
        row.box.contentDescription = sentence + (if (open) ". " + row.names.text else "")
        row.box.stateDescriptionCompat(a.getString(if (open) R.string.expanded else R.string.collapsed))
        val acts = ArrayList<Pair<String, () -> Unit>>()
        acts.add(a.getString(R.string.room_who) to { RoomFlows.who(a, r.id) })
        if (mine) acts.add(a.getString(R.string.room_invite) to { RoomFlows.inviteMenu(a, r.id) })
        acts.add(a.getString(R.string.room_settings) to { a.startActivity(Intent(a, RoomSettingsActivity::class.java).putExtra("room", r.id)) })
        acts.add(a.getString(R.string.room_board) to { RoomFlows.board(a, r.id) })
        if (mine) acts.add(a.getString(R.string.room_delete) to { RoomFlows.delete(a, r.id) })
        else acts.add(a.getString(R.string.room_leave_forever) to { RoomFlows.leaveForever(a, r.id) })
        row.box.accessibilityActions(acts)
    }

    private fun toggle(id: String) {
        val open = id !in expanded
        if (open) expanded.add(id) else expanded.remove(id)
        update()
        a.say(a.getString(if (open) R.string.expanded else R.string.collapsed))
        if (open) a.bg { try { m.rooms.refresh(id) } catch (e: Exception) { }; a.runOnUiThread { update() } }
    }
}

/** Слова про кімнату, однакові у «Вітальні» й на екрані кімнати. */
object RoomText {
    fun people(a: android.content.Context, n: Int): String = if (n == 0) a.getString(R.string.room_nobody) else a.resources.getQuantityString(R.plurals.room_people, n, n)

    fun playing(a: android.content.Context, r: Rooms.Room): String = when (r.playing?.optString("type")) {
        "radio" -> a.getString(R.string.room_plays_radio)
        "music" -> a.getString(R.string.room_plays_music)
        else -> ""
    }

    /** «Вітальня з каміном, 2 люди, грає радіо, ваша кімната» або «Софт, нікого немає». */
    fun summary(a: BaseActivity, r: Rooms.Room, withName: Boolean): String {
        val parts = ArrayList<String>()
        if (withName) parts.add(r.name)
        parts.add(people(a, r.hereCount))
        playing(a, r).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        if (r.owner == a.m.userId) parts.add(a.getString(R.string.room_yours))
        if (r.owner == a.m.userId && r.requests.isNotEmpty()) parts.add(a.getString(R.string.room_requests_n, r.requests.size))
        return parts.joinToString(", ")
    }
}

/** Дії з кімнатою: створити, запросити, зайти, приєднатися за запрошенням, вийти, видалити. */
object RoomFlows {
    /** Зайти в кімнату (попередня, якщо була, покидається). */
    fun open(a: BaseActivity, id: String) {
        a.startActivity(Intent(a, RoomActivity::class.java).putExtra("room", id).putExtra("enter", true))
    }

    fun create(a: BaseActivity) {
        val box = a.ui.vertical(16)
        val name = a.ui.input(a.getString(R.string.room_name_hint)).apply { filters = arrayOf(InputFilter.LengthFilter(60)); contentDescription = a.getString(R.string.room_name_hint) }
        val nick = a.ui.input(a.getString(R.string.room_nick_field)).apply { setText(a.m.myName); filters = arrayOf(InputFilter.LengthFilter(40)); contentDescription = a.getString(R.string.room_nick_field) }
        box.addView(a.ui.text(a.getString(R.string.room_name_hint), 15, a.p.text2)); box.addView(name)
        box.addView(a.ui.text(a.getString(R.string.room_nick_field), 15, a.p.text2)); box.addView(nick)
        android.app.AlertDialog.Builder(a).setTitle(R.string.room_create).setView(box)
            .setPositiveButton(R.string.room_create_ok) { _, _ ->
                val n = name.text.toString().trim(); val k = nick.text.toString().trim().ifEmpty { a.m.myName }
                if (n.isEmpty()) { a.toast(a.getString(R.string.room_name_empty)); return@setPositiveButton }
                a.task({ a.m.rooms.create(n, k) }, { r ->
                    a.say(a.getString(R.string.room_created, r.name))
                    android.app.AlertDialog.Builder(a).setTitle(r.name).setMessage(R.string.room_created_invite_q)
                        .setPositiveButton(R.string.room_invite_people) { _, _ -> inviteMenu(a, r.id) }
                        .setNegativeButton(R.string.later, null).show()
                }, { e -> if ((e as? ApiException)?.code == "own_room_exists") a.info(a.getString(R.string.room_create), a.getString(R.string.room_one_own)) else a.showError(e) })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** Запрошення: надіслати в чат, поділитися, скопіювати, нове посилання, скасувати. */
    fun inviteMenu(a: BaseActivity, id: String) {
        val has = a.m.rooms.hasInvite(id)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(a.getString(R.string.room_invite_chat) to { withLink(a, id, false) { t -> sendToChat(a, t) } })
        items.add(a.getString(R.string.share_link) to { withLink(a, id, false) { t -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), a.getString(R.string.share_link))) } })
        items.add(a.getString(R.string.room_invite_copy) to { withLink(a, id, false) { t -> copy(a, t) } })
        if (has) {
            items.add(a.getString(R.string.new_link) to { withLink(a, id, true) { t -> copy(a, t) } })
            items.add(a.getString(R.string.cancel_link) to { a.task({ a.m.rooms.cancelInvite(id) }, { a.toast(a.getString(R.string.link_cancelled)) }) })
        }
        a.choose(a.getString(R.string.room_invite), items.map { it.first }) { items[it].second() }
    }

    private fun withLink(a: BaseActivity, id: String, renew: Boolean, then: (String) -> Unit) {
        a.task({ a.m.rooms.inviteLink(id, renew) }, { link ->
            val name = a.m.rooms.room(id)?.name ?: ""
            then(a.getString(R.string.room_invite_text, a.m.myName, name) + "\n" + link)
        })
    }

    private fun copy(a: BaseActivity, t: String) {
        a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Lastivka", t))
        a.toast(a.getString(R.string.room_invite_copied))
    }

    private fun sendToChat(a: BaseActivity, t: String) {
        val friends = a.m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }
        if (friends.isEmpty()) { a.info(a.getString(R.string.room_invite_chat), a.getString(R.string.no_friends_yet)); return }
        a.choose(a.getString(R.string.room_invite_chat), friends.map { it.name }) { i ->
            val f = friends[i]
            a.task({ a.m.sendText(f.id, t) }, { a.toast(a.getString(R.string.room_invite_sent, f.name)) })
        }
    }

    fun who(a: BaseActivity, id: String) {
        a.task({ a.m.rooms.refresh(id) ?: a.m.rooms.room(id) }, { r ->
            if (r == null) return@task
            val lines = r.members.map { RoomText.personLine(a, r, it, withState = false) }
            a.info(a.getString(R.string.room_who), lines.joinToString("\n"))
        })
    }

    fun board(a: BaseActivity, id: String) {
        a.task({ a.m.rooms.refresh(id) ?: a.m.rooms.room(id) }, { r ->
            if (r == null) return@task
            if (r.board.isEmpty()) { a.info(a.getString(R.string.room_board), a.getString(R.string.room_board_empty)); return@task }
            a.info(a.getString(R.string.room_board), r.board.sortedByDescending { it.ts }.joinToString("\n\n") { RoomText.boardLine(a, it) })
        })
    }

    fun leaveForever(a: BaseActivity, id: String, after: () -> Unit = {}) {
        val name = a.m.rooms.room(id)?.name ?: ""
        a.confirm(a.getString(R.string.room_leave_forever), a.getString(R.string.room_leave_forever_q, name), a.getString(R.string.room_leave_forever)) {
            if (RoomVoice.roomId == id) RoomVoice.leave(a)
            a.task({ a.m.rooms.leaveForever(id) }, { a.toast(a.getString(R.string.room_left, name)); after() })
        }
    }

    fun delete(a: BaseActivity, id: String, after: () -> Unit = {}) {
        val name = a.m.rooms.room(id)?.name ?: ""
        a.confirm(a.getString(R.string.room_delete), a.getString(R.string.room_delete_q, name), a.getString(R.string.delete)) {
            if (RoomVoice.roomId == id) RoomVoice.leave(a)
            a.task({ a.m.rooms.delete(id) }, { a.toast(a.getString(R.string.room_deleted, name)); after() })
        }
    }

    /** Відкрили посилання-запрошення в кімнату. */
    fun join(a: BaseActivity, code: String, info: org.json.JSONObject) {
        a.startActivity(Intent(a, JoinRoomActivity::class.java).putExtra("code", code).putExtra("name", info.optString("name")).putExtra("inviter", info.optString("inviter_name")))
    }
}

/** Екран «Приєднатися»: назва кімнати, хто запрошує, псевдонім у цій кімнаті. */
class JoinRoomActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        val code = intent.getStringExtra("code") ?: run { finish(); return }
        val name = intent.getStringExtra("name") ?: ""
        val inviter = intent.getStringExtra("inviter") ?: ""
        val col = ui.vertical(16)
        col.addView(ui.title(name))
        col.addView(ui.text(getString(R.string.room_join_who, inviter, name), 17))
        col.addView(ui.space(12))
        col.addView(ui.text(getString(R.string.room_nick_here), 15, p.text2))
        val nick = ui.input(getString(R.string.room_nick_here)).apply { setText(m.myName); filters = arrayOf(InputFilter.LengthFilter(40)); contentDescription = getString(R.string.room_nick_here) }
        col.addView(nick)
        col.addView(ui.text(getString(R.string.room_join_note), 15, p.text2).apply { setPadding(0, ui.dp(8), 0, ui.dp(12)) })
        col.addView(ui.button(getString(R.string.room_join)) {
            val k = nick.text.toString().trim().ifEmpty { m.myName }
            task({ m.rooms.join(code, k) }, { r ->
                Invites.clear(this)
                if (r.optString("state") == "member") {
                    val id = r.optString("room")
                    startActivity(Intent(this, RoomActivity::class.java).putExtra("room", id).putExtra("enter", true)); finish()
                } else { info(getString(R.string.room_join), getString(R.string.room_request_sent, name)); say(getString(R.string.room_request_sent, name)) }
            }, { e ->
                when ((e as? ApiException)?.code) {
                    "banned" -> { Invites.clear(this); info(getString(R.string.room_join), getString(R.string.room_banned)) }
                    "room_full" -> info(getString(R.string.room_join), getString(R.string.room_full))
                    "nick_taken" -> info(getString(R.string.room_join), getString(R.string.room_nick_taken))
                    "invite_expired", "not_found" -> { Invites.clear(this); info(getString(R.string.room_join), getString(R.string.room_invite_gone)) }
                    else -> showError(e)
                }
            })
        })
        col.addView(ui.button(getString(R.string.cancel), quiet = true) { Invites.clear(this); finish() })
        setContentView(ui.scroll(col))
    }
}
