package ua.lastivka.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.format.DateUtils
import android.text.util.Linkify
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.Event
import ua.lastivka.core.Messenger
import ua.lastivka.core.Rooms
import ua.lastivka.core.net.ApiException

/** Слова про людей і оголошення кімнати. */
fun RoomText.personLine(a: BaseActivity, r: Rooms.Room, mem: Rooms.Member, withState: Boolean): String {
    val mm = a.roomMessenger()
    val parts = ArrayList<String>()
    // Адміністратор бачить обидва імені: «Сонечко, у Ластівці Олена, @olena». Інші — лише псевдонім.
    parts.add(if (r.admin && mem.name.isNotEmpty() && mem.id != mm.userId) a.getString(R.string.room_person_both, mem.nick, mem.name, mem.handle) else mem.nick)
    if (mem.id == mm.userId) parts.add(a.getString(R.string.room_you))
    if (mem.isOwner) parts.add(a.getString(R.string.room_admin))
    if (withState) {
        val p = RoomVoice.peers[mem.id]
        val inside = RoomVoice.roomId == r.id
        when {
            mem.id == mm.userId && inside -> parts.add(a.getString(when { RoomVoice.away -> R.string.room_away; RoomVoice.micOpen -> R.string.room_talking; else -> R.string.room_mic_is_off }))
            p != null && inside -> parts.add(when {
                !p.connected -> a.getString(R.string.room_no_link_state)
                p.away -> a.getString(R.string.room_away)
                p.mic -> a.getString(R.string.room_talking)
                else -> a.getString(R.string.room_mic_is_off)
            })
            !mem.here -> parts.add(a.getString(R.string.room_not_here))
        }
    }
    return parts.joinToString(", ")
}

fun RoomText.boardLine(a: BaseActivity, e: Rooms.BoardEntry): String =
    DateUtils.formatDateTime(a, e.ts, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME) + ". " + e.text

/** Акаунт, якому належить кімната з екрана (кілька акаунтів — у кожного свої кімнати). */
fun BaseActivity.roomMessenger(): Messenger {
    val slot = intent.getIntExtra("slot", -1)
    return if (slot >= 0 && slot != app.current) try { app.messengerFor(slot) } catch (e: Exception) { m } else m
}

/**
 * Екран кімнати, згори донизу: назва, скільки людей і що грає, «Налаштування кімнати»; дошка оголошень (якщо не порожня);
 * рядок «Грає радіо/музика»; люди; чат кімнати; внизу справа наліво: «Говорити», «Трансляція», «Гучність мікрофона», «Гучність звуку».
 * «Назад» — вийти в коридор. Кнопка «Додому» або згаслий екран з кімнати не виводять.
 */
class RoomActivity : BaseActivity() {
    private lateinit var mm: Messenger
    private lateinit var id: String
    private lateinit var title: TextView
    private lateinit var summary: TextView
    private lateinit var boardBox: LinearLayout
    private lateinit var playRow: TextView
    private lateinit var requestsBox: LinearLayout
    private lateinit var peopleBox: LinearLayout
    private lateinit var hint: TextView
    private lateinit var chatBox: LinearLayout
    private lateinit var talk: Button
    private lateinit var bcast: Button
    private lateinit var enterBtn: Button
    private val personRows = HashMap<String, TextView>()
    private val voice: () -> Unit = { runOnUiThread { update() } }
    private val events: (Event) -> Unit = { e -> runOnUiThread { onEvent(e) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        mm = roomMessenger()
        id = intent.getStringExtra("room") ?: run { finish(); return }
        if (mm.rooms.room(id) == null) { task({ mm.rooms.refreshList() }, { if (mm.rooms.room(id) == null) { RoomUi.gone(this, R.string.room_not_yours); finish() } else recreate() }); return }
        // Кнопки гучності телефона — гучність голосів кімнати.
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        build()
        if (intent.getBooleanExtra("enter", false) && savedInstanceState == null) enter()
        update()
    }

    private fun enter() {
        RoomVoice.enter(this, mm, id)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 12)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        val nid = i.getStringExtra("room") ?: return
        if (nid != id) { setIntent(i); recreate(); return }
        if (i.getBooleanExtra("enter", false) && RoomVoice.roomId != id) enter()
    }

    override fun onStart() {
        super.onStart()
        RoomVoice.addListener(voice); mm.addListener(events)
        bg { try { mm.rooms.refresh(id) } catch (e: Exception) { }; runOnUiThread { update() } }
    }

    override fun onStop() {
        super.onStop()
        // Екран згас або відкрили іншу програму: «Говорити» відпускається, з кімнати не виходимо.
        RoomVoice.holdEnd()
        RoomVoice.removeListener(voice); mm.removeListener(events)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (RoomVoice.roomId == id) { RoomVoice.leave(this); say(getString(R.string.room_left_corridor)) }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun onEvent(e: Event) {
        when (e) {
            is Event.RoomChanged -> if (e.room == id) update()
            is Event.RoomsChanged -> update()
            is Event.RoomRemoved -> if (e.room == id) finish()
            is Event.RoomDeleted -> if (e.room == id) { if (RoomVoice.roomId != id) RoomUi.gone(this, R.string.room_was_deleted); finish() }
            is Event.MessagesChanged, is Event.Incoming -> fillChat()
            else -> {}
        }
    }

    // ------------------------------------------------------------ побудова екрана

    private fun build() {
        val root = ui.vertical()
        val col = ui.vertical(16)
        title = ui.title("").apply { accessibilityHeading() }
        summary = ui.text("", 16, p.text2).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }
        col.addView(title); col.addView(summary)
        col.addView(ui.button(getString(R.string.room_settings), quiet = true) { startActivity(Intent(this, RoomSettingsActivity::class.java).putExtra("room", id).putExtra("slot", intent.getIntExtra("slot", -1))) })
        enterBtn = ui.button(getString(R.string.room_enter)) { enter() }
        col.addView(enterBtn)
        hint = ui.text("", 15, p.text2).apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
        col.addView(hint)
        boardBox = ui.vertical()
        col.addView(boardBox)
        playRow = ui.text("", 17).apply {
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12)); minHeight = ui.dp(48); isClickable = true; isFocusable = true; isLongClickable = true
            background = ui.ripple(ui.rounded(p.surface, 12), p.text)
            setOnClickListener { playMenu() }
            setOnLongClickListener { musicVolume(); true }
        }
        col.addView(playRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, ui.dp(8), 0, ui.dp(8)) })
        requestsBox = ui.vertical()
        col.addView(requestsBox)
        col.addView(ui.text(getString(R.string.room_people_title), 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); accessibilityHeading(); setPadding(0, ui.dp(8), 0, ui.dp(4)) })
        peopleBox = ui.vertical()
        col.addView(peopleBox)
        col.addView(ui.text(getString(R.string.room_chat_title), 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); accessibilityHeading(); setPadding(0, ui.dp(12), 0, ui.dp(4)) })
        chatBox = ui.vertical()
        col.addView(chatBox)
        val input = ui.input(getString(R.string.room_chat_hint)).apply { contentDescription = getString(R.string.room_chat_hint) }
        col.addView(input)
        val chatBtns = ui.horizontal()
        chatBtns.addView(ui.button(getString(R.string.send)) {
            val t = input.text.toString().trim(); if (t.isEmpty()) return@button
            input.setText("")
            task({ mm.sendText(id, t) }, { fillChat() })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        chatBtns.addView(ui.button(getString(R.string.room_chat_all), quiet = true) { startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", id)) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(chatBtns)
        root.addView(ui.scroll(col), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomBar())
        setContentView(root)
    }

    /** Нижній ряд. Справа наліво і в такому ж порядку для диктора: «Говорити», «Трансляція», «Гучність мікрофона», «Гучність звуку». */
    @SuppressLint("ClickableViewAccessibility")
    private fun bottomBar(): View {
        val bar = ui.horizontal().apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(p.surface); setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6))
        }
        talk = Button(this).apply {
            text = getString(R.string.room_talk); isAllCaps = false; textSize = 17f; minHeight = ui.dp(64); fitOneLine(this)
            setTextColor(p.onYellow); background = ui.ripple(ui.rounded(p.yellow, 14), p.onYellow)
            contentDescription = getString(R.string.room_talk)
            // Утримування: палець торкнувся — мікрофон відкривається; відпустили, зісковзнув чи скасовано — закривається.
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { if (needMic()) RoomVoice.holdStart() }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> RoomVoice.holdEnd()
                    MotionEvent.ACTION_MOVE -> if (e.x < 0 || e.y < 0 || e.x > v.width || e.y > v.height) RoomVoice.holdEnd()
                }
                false
            }
            setOnClickListener { if (!RoomVoice.broadcast) say(getString(R.string.room_hold_to_talk)) }
        }
        bcast = Button(this).apply {
            text = getString(R.string.room_broadcast); isAllCaps = false; textSize = 16f; minHeight = ui.dp(64); fitOneLine(this)
            setTextColor(p.text); background = ui.ripple(ui.rounded(p.bg, 14, p.divider), p.text)
            setOnClickListener { if (needMic()) RoomVoice.toggleBroadcast() }
        }
        val micVol = slider(getString(R.string.room_mic_volume), R.drawable.ic_mic, 200, RoomPrefs.micGain(mm, id)) { RoomPrefs.set(mm, id, "mic", it); RoomVoice.volumesChanged() }
        val soundVol = slider(getString(R.string.room_sound_volume), R.drawable.ic_volume_up, 100, RoomPrefs.soundVolume(mm, id)) { RoomPrefs.set(mm, id, "sound", it); RoomVoice.volumesChanged() }
        val lp = { w: Float -> LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w).apply { setMargins(ui.dp(2), 0, ui.dp(2), 0) } }
        bar.addView(talk, lp(1.3f)); bar.addView(bcast, lp(1.3f)); bar.addView(micVol, lp(0.7f)); bar.addView(soundVol, lp(0.7f))
        return bar
    }

    /** Кнопка внизу: напис в один рядок; з дуже великим шрифтом телефона сам трохи зменшується, щоб слово влізло. */
    private fun fitOneLine(b: Button) {
        b.maxLines = 1; b.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6))
        val max = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, b.textSize / resources.displayMetrics.scaledDensity, resources.displayMetrics).toInt()
        b.setAutoSizeTextTypeUniformWithConfiguration(ui.dp(9), maxOf(max, ui.dp(10)), 1, android.util.TypedValue.COMPLEX_UNIT_PX)
    }

    /** Повзунок у відсотках: на екрані значок (мікрофон або динамік), диктор читає назву і «100 відсотків». */
    private fun slider(label: String, icon: Int, max: Int, value: Int, onChange: (Int) -> Unit): View {
        // Ряд іде справа наліво, а сам повзунок — як звичайно: більше праворуч.
        val box = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        val cap = android.widget.ImageView(this).apply {
            setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(p.text2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(ui.dp(22), ui.dp(22))
        }
        val sb = SeekBar(this).apply {
            this.max = max; progress = value; contentDescription = label; minimumHeight = ui.dp(48)
            stateDescriptionCompat(getString(R.string.percent, value))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { s.stateDescriptionCompat(getString(R.string.percent, v)); if (fromUser) onChange(v) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(cap); box.addView(sb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)))
        return box
    }

    private fun needMic(): Boolean {
        if (RoomVoice.roomId != id) { enter(); return false }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 12)
        return false
    }

    // ------------------------------------------------------------ оновлення

    private fun update() {
        val r = mm.rooms.room(id) ?: return
        val inside = RoomVoice.roomId == id
        title.text = r.name
        val sum = RoomText.summary(this, r, withName = false).let { s -> RoomMusic.title().takeIf { inside && it.isNotEmpty() }?.let { "$s: $it" } ?: s }
        if (summary.text.toString() != sum) summary.text = sum
        enterBtn.visibility = if (inside) View.GONE else View.VISIBLE
        hint.text = if (inside) RoomVoice.hint else ""
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
        fillBoard(r)
        fillPlaying(r)
        fillRequests(r)
        fillPeople(r)
        talk.isEnabled = inside && !RoomVoice.interrupted
        talk.alpha = if (talk.isEnabled) 1f else 0.5f
        bcast.isEnabled = inside && !RoomVoice.interrupted
        bcast.stateDescriptionCompat(getString(if (RoomVoice.broadcast) R.string.room_on else R.string.room_off))
        bcast.contentDescription = getString(R.string.room_broadcast)
        bcast.background = if (RoomVoice.broadcast) ui.ripple(ui.rounded(p.blue, 14), p.onBlue) else ui.ripple(ui.rounded(p.bg, 14, p.divider), p.text)
        bcast.setTextColor(if (RoomVoice.broadcast) p.onBlue else p.text)
        RoomService.refresh(this)
    }

    private fun fillBoard(r: Rooms.Room) {
        boardBox.removeAllViews()
        if (r.board.isEmpty()) return
        boardBox.addView(ui.text(getString(R.string.room_board), 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); accessibilityHeading(); setPadding(0, ui.dp(8), 0, ui.dp(4)) })
        for (e in r.board.sortedByDescending { it.ts }) {
            boardBox.addView(ui.text(RoomText.boardLine(this, e), 16).apply {
                setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)); autoLinkMask = Linkify.WEB_URLS
                if (r.admin) { isClickable = true; isFocusable = true; setOnClickListener { boardEntryMenu(e) }; background = ui.ripple(null, p.text) }
            })
        }
    }

    private fun fillPlaying(r: Rooms.Room) {
        val type = r.playing?.optString("type")
        val t = r.playing?.optString("title") ?: ""
        val text = when (type) {
            "radio" -> getString(R.string.room_plays_radio_t, t.ifEmpty { r.playing?.optString("url") ?: "" })
            "music" -> getString(R.string.room_plays_music_t, t)
            else -> if (r.admin) getString(R.string.room_nothing_plays_admin) else getString(R.string.room_nothing_plays)
        }
        playRow.text = text
        playRow.visibility = if (type == null && !r.admin) View.GONE else View.VISIBLE
        playRow.accessibilityActions(listOf(getString(R.string.room_music_volume) to { musicVolume() }))
    }

    private fun fillRequests(r: Rooms.Room) {
        requestsBox.removeAllViews()
        if (!r.admin) return
        for (q in r.requests) {
            val who = if (q.name.isNotEmpty() && q.name != q.nick) getString(R.string.room_request_who, q.nick, q.name) else q.nick
            val row = ui.vertical().apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
            row.addView(ui.text(getString(R.string.room_request_line, who), 17))
            val b = ui.horizontal()
            b.addView(ui.button(getString(R.string.room_allow)) { answer(q.id, true) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            b.addView(ui.button(getString(R.string.room_decline), quiet = true) { answer(q.id, false) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(b)
            requestsBox.addView(row)
        }
    }

    private fun answer(user: String, ok: Boolean) {
        task({ mm.rooms.answer(id, user, ok) }, { r ->
            getSystemService(android.app.NotificationManager::class.java)?.cancel(RoomNotify.requestId(id, user))
            if (ok && r.members.none { it.id == user }) info(getString(R.string.room_allow), getString(R.string.room_full)) else update()
        })
    }

    /** Люди: рядки не пересоздаються, лише оновлюються — фокус диктора лишається на місці, «говорить» не оголошується. */
    private fun fillPeople(r: Rooms.Room) {
        val inside = RoomVoice.roomId == id
        val list = r.members.sortedWith(compareBy({ !it.isOwner }, { it.nick.lowercase() }))
        val ids = list.map { it.id }
        for (uid in personRows.keys.toList()) if (uid !in ids) { peopleBox.removeView(personRows[uid]); personRows.remove(uid) }
        for ((i, mem) in list.withIndex()) {
            val row = personRows[mem.id] ?: ui.text("", 17).apply {
                setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)); minHeight = ui.dp(48)
                isClickable = true; isFocusable = true; isLongClickable = true; background = ui.ripple(null, p.text)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }.also { personRows[mem.id] = it }
            if (peopleBox.indexOfChild(row) != i) { peopleBox.removeView(row); peopleBox.addView(row, i) }
            val line = RoomText.personLine(this, r, mem, withState = true)
            if (row.text.toString() != line) row.text = line
            row.alpha = if (mem.here || (inside && mem.id == mm.userId)) 1f else 0.6f
            val uid = mem.id
            row.setOnClickListener { personMenu(uid) }
            row.setOnLongClickListener { personVolume(uid); true }
            row.accessibilityActions(if (uid != mm.userId) listOf(getString(R.string.room_volume) to { personVolume(uid) }) else emptyList())
        }
    }

    private fun fillChat() {
        if (!::chatBox.isInitialized) return
        chatBox.removeAllViews()
        val r = mm.rooms.room(id) ?: return
        val msgs = try { mm.messages(id).takeLast(30) } catch (e: Exception) { emptyList() }
        if (msgs.isEmpty()) { chatBox.addView(ui.text(getString(R.string.room_chat_empty), 15, p.text2)); return }
        for (msg in msgs) {
            val who = if (msg.outgoing || msg.sender == mm.userId) getString(R.string.room_you) else r.nickOf(msg.sender).ifEmpty { getString(R.string.room_someone) }
            val body = msg.text.ifEmpty { mm.previewText(msg).ifEmpty { getString(R.string.room_file) } }
            chatBox.addView(ui.text("$who: $body", 16).apply {
                setPadding(0, ui.dp(4), 0, ui.dp(4)); autoLinkMask = Linkify.WEB_URLS
                isClickable = true; isFocusable = true; isLongClickable = true
                setOnClickListener { startActivity(Intent(this@RoomActivity, ChatActivity::class.java).putExtra("chat", id)) }
                if (r.admin || msg.outgoing) setOnLongClickListener {
                    confirm(getString(R.string.delete), getString(R.string.room_delete_msg_q), getString(R.string.delete)) { task({ mm.deleteForBoth(msg) }, { fillChat() }) }; true
                }
            })
        }
    }

    // ------------------------------------------------------------ люди

    private fun personMenu(uid: String) {
        val r = mm.rooms.room(id) ?: return
        val mem = r.member(uid) ?: return
        if (uid == mm.userId) {
            val items = listOf(getString(if (RoomVoice.away) R.string.room_back_here else R.string.room_go_away) to { RoomVoice.setAway(!RoomVoice.away) })
            choose(mem.nick, items.map { it.first }) { items[it].second(); update() }
            return
        }
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(getString(R.string.room_send_message) to { directMessage(uid) })
        items.add(getString(R.string.room_volume) to { personVolume(uid) })
        items.add(getString(R.string.block) to { confirm(getString(R.string.block), getString(R.string.room_block_q, mem.nick), getString(R.string.block)) { task({ mm.block(uid, true) }, { toast(getString(R.string.room_blocked, mem.nick)) }) } })
        if (r.admin) {
            items.add(getString(R.string.room_mute_person) to { RoomVoice.muteOther(uid); toast(getString(R.string.room_muted_person, mem.nick)) })
            items.add(getString(R.string.room_remove_person) to {
                confirm(getString(R.string.room_remove_person), getString(R.string.room_remove_q, mem.nick), getString(R.string.room_remove_person)) { task({ mm.rooms.remove(id, uid) }, { update() }) }
            })
        }
        choose(mem.nick, items.map { it.first }) { items[it].second() }
    }

    /** Повідомлення людині з кімнати: вперше — попередження, що вона побачить ім'я в Ластівці. */
    private fun directMessage(uid: String) {
        val open = { task({ mm.rooms.startDirect(id, uid) }, { c -> startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", c.id)) }) }
        if (mm.settingBool("room_dm_warned.$uid", false) || mm.store.contact(uid)?.state == "friend") { open(); return }
        confirm(getString(R.string.room_send_message), getString(R.string.room_dm_warn), getString(R.string.room_dm_go)) { mm.setSetting("room_dm_warned.$uid", true); open() }
    }

    private fun volumeDialog(title: String, max: Int, value: Int, onChange: (Int) -> Unit) {
        val box = ui.vertical(16)
        box.addView(ui.slider(title, max, value, { getString(R.string.percent, it) }, onChange))
        android.app.AlertDialog.Builder(this).setTitle(title).setView(box).setPositiveButton(R.string.done, null).show()
    }

    private fun personVolume(uid: String) {
        val nick = mm.rooms.room(id)?.nickOf(uid) ?: return
        volumeDialog(getString(R.string.room_volume_of, nick), 200, RoomPrefs.personVolume(mm, id, uid)) { RoomPrefs.set(mm, id, "vol.$uid", it); RoomVoice.volumesChanged() }
    }

    private fun musicVolume() {
        volumeDialog(getString(R.string.room_music_volume), 100, RoomPrefs.musicVolume(mm, id)) { RoomPrefs.set(mm, id, "music", it); RoomMusic.volumeChanged() }
    }

    // ------------------------------------------------------------ радіо й музика (лише адміністратор)

    private fun playMenu() {
        val r = mm.rooms.room(id) ?: return
        if (!r.admin) { say(playRow.text.toString()); return }
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(getString(R.string.room_radio_url) to { askRadio() })
        items.add(getString(R.string.room_my_stations) to { stations() })
        items.add(getString(R.string.room_music_files) to { pickMusic(false) })
        items.add(getString(R.string.room_music_folder) to { pickMusic(true) })
        if (RoomMusic.isAdminPlaying()) {
            items.add(getString(if (RoomMusic.paused) R.string.room_music_resume else R.string.room_music_pause) to { RoomMusic.adminPause(!RoomMusic.paused); update() })
            items.add(getString(R.string.room_music_next) to { RoomMusic.adminNext(mm, id) })
            items.add(getString(R.string.room_music_prev) to { RoomMusic.adminPrev(mm, id) })
            items.add(getString(if (RoomMusic.repeat) R.string.room_music_repeat_off else R.string.room_music_repeat_on) to { RoomMusic.repeat = !RoomMusic.repeat })
            items.add(getString(if (RoomMusic.shuffle) R.string.room_music_shuffle_off else R.string.room_music_shuffle_on) to { RoomMusic.shuffle = !RoomMusic.shuffle })
            items.add(getString(R.string.room_music_which) to { say(RoomMusic.currentTitle()) })
        }
        if (r.playing != null) items.add(getString(R.string.room_stop_playing) to {
            if (RoomMusic.isAdminPlaying()) RoomMusic.adminStop()
            task({ mm.rooms.setPlaying(id, null) }, { update() })
        })
        choose(getString(R.string.room_music_menu), items.map { it.first }) { items[it].second() }
    }

    private fun askRadio(initial: String = "") {
        askLine(getString(R.string.room_radio_url), "https://", getString(R.string.room_radio_play), initial) { url ->
            val u = url.trim()
            if (!(u.startsWith("http://") || u.startsWith("https://"))) { info(getString(R.string.room_radio_url), getString(R.string.room_radio_bad)); return@askLine }
            playRadio(u, u.substringAfter("://").substringBefore('/'))
        }
    }

    private fun playRadio(url: String, name: String) {
        if (RoomMusic.isAdminPlaying()) RoomMusic.adminStop()
        task({ mm.rooms.setPlaying(id, "radio", name, url) }, { update() })
    }

    /** «Мої станції»: збережені адреси з назвами. */
    private fun stations() {
        val arr = try { JSONArray(mm.setting("room_stations", "[]")) } catch (e: Exception) { JSONArray() }
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (s in list) items.add(s.optString("name") to { stationMenu(s) })
        items.add(getString(R.string.room_station_add) to {
            askLine(getString(R.string.room_station_add), "https://", getString(R.string.next)) { url ->
                val u = url.trim()
                if (!(u.startsWith("http://") || u.startsWith("https://"))) { info(getString(R.string.room_radio_url), getString(R.string.room_radio_bad)); return@askLine }
                askLine(getString(R.string.room_station_name), getString(R.string.room_station_name), getString(R.string.save), u.substringAfter("://").substringBefore('/')) { n ->
                    arr.put(JSONObject().put("name", n.trim().ifEmpty { u }).put("url", u)); mm.setSetting("room_stations", arr.toString()); toast(getString(R.string.room_station_saved))
                }
            }
        })
        choose(getString(R.string.room_my_stations), items.map { it.first }) { items[it].second() }
    }

    private fun stationMenu(s: JSONObject) {
        val items = listOf(getString(R.string.room_radio_play) to { playRadio(s.optString("url"), s.optString("name")) },
            getString(R.string.delete) to {
                val arr = try { JSONArray(mm.setting("room_stations", "[]")) } catch (e: Exception) { JSONArray() }
                val keep = JSONArray(); for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString("url") != s.optString("url")) keep.put(arr.getJSONObject(i))
                mm.setSetting("room_stations", keep.toString())
            })
        choose(s.optString("name"), items.map { it.first }) { items[it].second() }
    }

    private fun pickMusic(folder: Boolean) {
        val warn = {
            if (folder) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 41)
            else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 40)
        }
        // Музика йде іншим через інтернет: для трьох слухачів — близько 90 МБ на годину. Кажемо один раз.
        if (mm.settingBool("room_music_warned", false)) { warn(); return }
        confirm(getString(R.string.room_music_files), getString(R.string.room_music_data_warn), getString(R.string.next)) { mm.setSetting("room_music_warned", true); warn() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data == null) return
        val tracks = ArrayList<RoomMusic.Track>()
        if (req == 40) {
            val uris = ArrayList<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) } ?: data.data?.let { uris.add(it) }
            for (u in uris) tracks.add(RoomMusic.Track(u, displayName(u)))
        } else if (req == 41) {
            val tree = data.data ?: return
            bg {
                val found = ArrayList<RoomMusic.Track>()
                try {
                    val doc = android.provider.DocumentsContract.getTreeDocumentId(tree)
                    val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
                    contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME, android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            if (c.getString(2)?.startsWith("audio/") != true) continue
                            found.add(RoomMusic.Track(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), c.getString(1).substringBeforeLast('.')))
                        }
                    }
                } catch (e: Exception) { }
                runOnUiThread { startMusic(found.sortedBy { it.title.lowercase() }) }
            }
            return
        }
        startMusic(tracks)
    }

    private fun startMusic(tracks: List<RoomMusic.Track>) {
        if (tracks.isEmpty()) { info(getString(R.string.room_music_files), getString(R.string.room_music_none)); return }
        if (RoomVoice.roomId != id) enter()
        RoomMusic.adminPlay(this, mm, id, tracks)
    }

    private fun displayName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0).substringBeforeLast('.') else null }
    } catch (e: Exception) { null } ?: (u.lastPathSegment ?: "")

    // ------------------------------------------------------------ дошка (адміністратор)

    private fun boardEntryMenu(e: Rooms.BoardEntry) {
        val items = listOf(getString(R.string.edit) to {
            askLine(getString(R.string.room_board), "", getString(R.string.save), e.text) { t -> if (t.isNotBlank()) task({ mm.rooms.boardEdit(id, e.id, t.trim()) }, { update() }) }
        }, getString(R.string.delete) to { confirm(getString(R.string.delete), getString(R.string.room_board_delete_q), getString(R.string.delete)) { task({ mm.rooms.boardDelete(id, e.id) }, { update() }) } })
        choose(getString(R.string.room_board), items.map { it.first }) { items[it].second() }
    }
}

private fun View.accessibilityHeading() { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

/**
 * «Налаштування кімнати». Для кожного: псевдонім, вхід і вихід людей, повідомлення, сповіщення, коли мене немає,
 * «Коли заходжу», приглушення, підказка про навушники, «Вийти назавжди». Для адміністратора ще: назва, запрошення,
 * «Люди», «Видалені люди», «Покликати всіх», дошка, «Видалити кімнату».
 */
class RoomSettingsActivity : BaseActivity() {
    private lateinit var mm: Messenger
    private lateinit var id: String
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        mm = roomMessenger()
        id = intent.getStringExtra("room") ?: run { finish(); return }
        body = ui.vertical(16)
        setContentView(ui.scroll(body))
        fill()
        bg { try { mm.rooms.refresh(id) } catch (e: Exception) { }; runOnUiThread { fill() } }
    }

    private fun section(t: String) = body.addView(ui.text(t, 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); accessibilityHeading(); setPadding(0, ui.dp(16), 0, ui.dp(6)) })

    private fun choice(title: String, key: String, def: String, opts: List<Pair<String, String>>) {
        val cur = RoomPrefs.get(mm, id, key, def)
        body.addView(ui.row(title, opts.firstOrNull { it.first == cur }?.second ?: "") {
            choose(title, opts.map { it.second }) { RoomPrefs.set(mm, id, key, opts[it].first); fill() }
        })
    }

    private fun check(title: String, key: String, def: Boolean, after: () -> Unit = {}) {
        body.addView(ui.check(title, RoomPrefs.bool(mm, id, key, def)) { RoomPrefs.set(mm, id, key, it); after() })
    }

    private fun fill() {
        val r = mm.rooms.room(id) ?: run { finish(); return }
        body.removeAllViews()
        body.addView(ui.title(getString(R.string.room_settings_of, r.name)))
        // Для кожного
        body.addView(ui.row(getString(R.string.room_nick_field), r.nick) {
            askLine(getString(R.string.room_nick_field), getString(R.string.room_nick_field), getString(R.string.save), r.nick) { t ->
                if (t.isBlank()) return@askLine
                task({ mm.rooms.setNick(id, t.trim().take(40)) }, { fill() }, { e -> if ((e as? ApiException)?.code == "nick_taken") info(getString(R.string.room_nick_field), getString(R.string.room_nick_taken)) else showError(e) })
            }
        })
        val how = listOf("voice" to getString(R.string.room_by_voice), "sound" to getString(R.string.room_by_sound), "none" to getString(R.string.room_by_nothing))
        choice(getString(R.string.room_enter_leave), "enter", "voice", how)
        choice(getString(R.string.room_messages_inside), "msgs", "voice", listOf("voice" to getString(R.string.room_read_aloud), "sound" to getString(R.string.room_by_sound), "none" to getString(R.string.room_by_nothing)))
        // 12 (ніч), розділ 19: яким голосом — спільне для всіх кімнат налаштування.
        body.addView(ui.row(getString(R.string.room_tts_title), getString(R.string.set_lounge_sub)) { startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", 10)) })
        section(getString(R.string.room_notify_absent))
        check(getString(R.string.room_n_call), "n_call", true)
        check(getString(R.string.room_n_enter), "n_enter", false)
        check(getString(R.string.room_n_msg), "n_msg", false)
        check(getString(R.string.room_n_board), "n_board", true)
        section(getString(R.string.room_sound_section))
        choice(getString(R.string.room_when_enter), "on_enter", "mic_off", listOf("mic_off" to getString(R.string.room_enter_mic_off), "broadcast" to getString(R.string.room_enter_broadcast)))
        body.addView(ui.row(getString(R.string.room_mic_from), getString(if (RoomAudio.micChoice(this) == RoomAudio.MIC_HEADSET) R.string.room_mic_headset else R.string.room_mic_phone)) { startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", 10)) })
        check(getString(R.string.room_duck), "duck", true) { RoomMusic.volumeChanged() }
        check(getString(R.string.room_hp_hint), "hp_hint", true) { if (!RoomPrefs.headphonesHint(mm, id)) RoomVoice.hideHint() }
        // «Мікрофон від голосу»: мікрофон вмикається сам, коли ви говорите. Від початку вимкнено.
        check(getString(R.string.room_voice_mic), "voice_mic", false) { if (RoomVoice.roomId == id) RoomVoice.voiceModeChanged(); fill() }
        if (RoomPrefs.voiceMic(mm, id)) {
            body.addView(ui.slider(getString(R.string.room_voice_sens), 100, RoomPrefs.voiceSens(mm, id), { getString(R.string.percent, it) }) { RoomPrefs.set(mm, id, "voice_sens", it); if (RoomVoice.roomId == id) RoomVoice.voiceModeChanged() })
            body.addView(ui.text(getString(R.string.room_voice_mic_note), 14, p.text2))
        }
        if (r.admin) admin(r)
        section("")
        if (r.admin) body.addView(ui.row(getString(R.string.room_delete), "", danger = true) { RoomFlows.delete(this, id) { finish() } })
        else body.addView(ui.row(getString(R.string.room_leave_forever), "", danger = true) { RoomFlows.leaveForever(this, id) { finish() } })
    }

    private fun admin(r: Rooms.Room) {
        section(getString(R.string.room_admin_section))
        body.addView(ui.row(getString(R.string.room_name_hint), r.name) {
            askLine(getString(R.string.room_name_hint), getString(R.string.room_name_hint), getString(R.string.save), r.name) { t -> if (t.isNotBlank()) task({ mm.rooms.rename(id, t.trim().take(60)) }, { fill() }) }
        })
        body.addView(ui.row(getString(R.string.room_invite), getString(if (mm.rooms.hasInvite(id)) R.string.room_invite_has else R.string.room_invite_none)) { RoomFlows.inviteMenu(this, id) })
        body.addView(ui.row(getString(R.string.room_call_all), getString(R.string.room_call_all_sub)) {
            task({ mm.rooms.callAll(id) }, { n -> toast(getString(R.string.room_called, n)) }, { e -> if ((e as? ApiException)?.code == "too_often") info(getString(R.string.room_call_all), getString(R.string.room_call_wait)) else showError(e) })
        })
        body.addView(ui.row(getString(R.string.room_board_add), getString(R.string.room_board_count, r.board.size, 20)) {
            askLine(getString(R.string.room_board_add), "", getString(R.string.save)) { t ->
                if (t.isNotBlank()) task({ mm.rooms.boardAdd(id, t.trim().take(1000)) }, { fill() }, { e -> if ((e as? ApiException)?.code == "board_full") info(getString(R.string.room_board), getString(R.string.room_board_full)) else showError(e) })
            }
        })
        section(getString(R.string.room_people_title))
        for (mem in r.members.filter { it.id != mm.userId }) {
            body.addView(ui.row(RoomText.personLine(this, r, mem, withState = false), "") {
                confirm(getString(R.string.room_remove_person), getString(R.string.room_remove_q, mem.nick), getString(R.string.room_remove_person)) { task({ mm.rooms.remove(id, mem.id) }, { fill() }) }
            })
        }
        if (r.members.size <= 1) body.addView(ui.text(getString(R.string.room_only_you), 15, p.text2))
        section(getString(R.string.room_removed_people))
        if (r.removed.isEmpty()) body.addView(ui.text(getString(R.string.room_removed_none), 15, p.text2))
        for (mem in r.removed) {
            val who = if (mem.name.isNotEmpty()) getString(R.string.room_person_both, mem.nick, mem.name, mem.handle) else mem.nick
            body.addView(ui.row(who, getString(R.string.room_allow_again)) {
                task({ mm.rooms.allowAgain(id, mem.id) }, { rr -> if (rr.members.none { it.id == mem.id }) info(getString(R.string.room_allow_again), getString(R.string.room_full)) else fill() })
            })
        }
    }
}
