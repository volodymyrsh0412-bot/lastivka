package ua.lastivka.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import ua.lastivka.core.Messenger
import ua.lastivka.core.Rooms
import ua.lastivka.core.net.ApiException

/**
 * Вкладка «Вітальня». 14: коридори з кімнатами. Свій коридор зверху, далі ті, куди прийняли.
 *
 * Для кожного коридору: назва (заголовок: диктор ходить за заголовками); під нею запити на вхід (адміністратор),
 * останнє оголошення, кімнати і «Створити кімнату». Диктор читає кімнату одним реченням.
 * Кількість людей оновлюється тихо: рядки не пересоздаються, фокус не стрибає, диктор сам нічого не каже.
 */
class LoungeView(private val a: BaseActivity) {
    private val m: Messenger get() = a.m
    private val main = Handler(Looper.getMainLooper())
    private val col = a.ui.vertical(16)
    private val createBtn = a.ui.button(a.getString(R.string.room_add)) { RoomFlows.addRoom(a, null) }
    private val list = a.ui.vertical()
    private val empty = a.ui.text(a.getString(R.string.hall_lounge_empty), 17, a.p.text2).apply { setPadding(0, a.ui.dp(24), 0, a.ui.dp(8)) }
    /** 15: що не вдалося оновити і «Спробувати ще раз». Раніше помилка губилася мовчки. */
    private val trouble = a.ui.text("", 16, a.p.danger).apply { visibility = View.GONE; isFocusable = true; setPadding(0, a.ui.dp(8), 0, 0) }
    private val again = a.ui.button(a.getString(R.string.try_again), quiet = true) { refresh() }.apply { visibility = View.GONE }
    private val blocks = HashMap<String, HallBlock>()
    private val collapsed = HashSet<String>()
    private val expandedRooms = HashSet<String>()
    /** Після сповіщення «хоче зайти» чи «вас прийняли»: фокус на цей коридор (або запит у ньому). */
    var focusHall: String? = null
    val view: View

    private inner class HallBlock(val id: String) {
        val box = a.ui.vertical().apply { setPadding(0, a.ui.dp(8), 0, a.ui.dp(16)) }
        val head: TextView = a.ui.text("", 20).apply {
            setTypeface(null, android.graphics.Typeface.BOLD); accessibilityHeadingCompat()
            setPadding(a.ui.dp(8), a.ui.dp(12), a.ui.dp(8), a.ui.dp(12)); minHeight = a.ui.dp(56)
            isClickable = true; isFocusable = true; isLongClickable = true; background = a.ui.ripple(null, a.p.text)
        }
        val requests = a.ui.vertical()
        val board: TextView = a.ui.text("", 16).apply {
            setPadding(a.ui.dp(12), a.ui.dp(10), a.ui.dp(12), a.ui.dp(10)); minHeight = a.ui.dp(48)
            isClickable = true; isFocusable = true; background = a.ui.ripple(a.ui.rounded(a.p.surface, 12), a.p.text)
        }
        val boardWrite = a.ui.button(a.getString(R.string.hall_board_write), quiet = true) { RoomFlows.boardWrite(a, id, null) }
        val rooms = a.ui.vertical()
        val noRooms = a.ui.text(a.getString(R.string.hall_no_rooms), 16, a.p.text2).apply { setPadding(a.ui.dp(12), a.ui.dp(6), 0, a.ui.dp(6)) }
        val addRoom = a.ui.button(a.getString(R.string.room_add), quiet = true) { RoomFlows.addRoom(a, id) }
        val rows = HashMap<String, Row>()
        init {
            box.addView(head); box.addView(requests); box.addView(board, lp(4)); box.addView(boardWrite)
            box.addView(rooms); box.addView(noRooms); box.addView(addRoom)
            head.setOnClickListener { RoomFlows.hallMenu(a, id) }
            head.setOnLongClickListener { toggleHall(id); true }
            board.setOnClickListener { RoomFlows.boardAll(a, id) }
        }
    }

    private class Row(val box: LinearLayout, val line: TextView, val names: TextView)

    init {
        col.addView(a.ui.title(a.getString(R.string.tab_lounge)))
        col.addView(createBtn, lp(8))
        col.addView(trouble); col.addView(again)
        col.addView(empty)
        col.addView(list)
        view = a.ui.scroll(col)
        update()
    }

    private fun lp(v: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, a.ui.dp(v), 0, a.ui.dp(v)) }

    // Хто просто дивиться на «Вітальню», не питає сервер часто: один раз, коли вкладку відкрили, далі — лише знаки від сервера
    // (хтось зайшов, вийшов, нова кімната). Запасне оновлення — раз на 5 хвилин (docs/navantazhennia.md).
    private val tick = object : Runnable { override fun run() { refresh(); main.postDelayed(this, 5 * 60_000) } }
    fun start() { showing = true; main.removeCallbacks(tick); main.post(tick) }
    fun stop() { showing = false; main.removeCallbacks(tick) }

    companion object {
        /** «Вітальня» зараз на екрані: запит на вхід видно тут, сповіщення не потрібне. */
        @Volatile var showing = false
        /** 15: щойно створена кімната: коли рядок з'явиться, фокус диктора стане на нього. */
        @Volatile var focusRoom: String? = null
    }

    private var spokenBoards = false
    private fun refresh() {
        a.bg {
            val bad: Exception? = try { m.rooms.refreshList(); null } catch (e: Exception) { e }
            a.runOnUiThread {
                trouble.text = if (bad == null) "" else a.getString(R.string.lounge_old_data, a.errorText(bad))
                trouble.visibility = if (bad == null) View.GONE else View.VISIBLE
                again.visibility = trouble.visibility
                update(); if (bad == null && !spokenBoards) { spokenBoards = true; sayNewBoards() }
            }
        }
    }

    /** Нове для цієї людини оголошення диктор каже один раз, коли вона відкриває «Вітальню». */
    private fun sayNewBoards() {
        for (h in m.rooms.halls()) {
            val last = h.board.maxByOrNull { it.ts } ?: continue
            val key = "hall_board_seen.${h.id}"
            if (m.setting(key, "") == last.id) continue
            m.setSetting(key, last.id)
            if (!h.admin) a.say(RoomText.boardHead(a, h.name, last))
        }
    }

    /** Перебудувати список, не чіпаючи рядків, що лишилися: фокус диктора не зсувається. */
    fun update() {
        val halls = m.rooms.halls()
        createBtn.visibility = if (halls.any { it.admin }) View.GONE else View.VISIBLE
        empty.visibility = if (halls.isEmpty()) View.VISIBLE else View.GONE
        val ids = halls.map { it.id }
        for (id in blocks.keys.toList()) if (id !in ids) { list.removeView(blocks[id]!!.box); blocks.remove(id) }
        for ((i, h) in halls.withIndex()) {
            val b = blocks[h.id] ?: HallBlock(h.id).also { blocks[h.id] = it }
            if (list.indexOfChild(b.box) != i) { list.removeView(b.box); list.addView(b.box, i) }
            fill(b, h)
        }
        focusRoom?.let { f -> blocks.values.firstNotNullOfOrNull { it.rows[f] }?.let { row -> focusRoom = null; main.postDelayed({ row.box.requestFocus(); row.box.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 700) } }
        focusHall?.let { f -> blocks[f]?.let { b -> focusHall = null; main.postDelayed({ (firstFocusable(b.requests) ?: b.head).let { v -> v.requestFocus(); v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) } }, 400) } }
    }

    /** Перший рядок запиту («Олена хоче зайти»), на який ставити фокус після сповіщення. */
    private fun firstFocusable(v: View): View? {
        if (v.isFocusable && v is TextView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstFocusable(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun fill(b: HallBlock, h: Rooms.Hall) {
        val open = h.id !in collapsed
        b.head.text = RoomText.hallTitle(a, h)
        b.head.stateDescriptionCompat(a.getString(if (open) R.string.expanded else R.string.collapsed))
        val acts = ArrayList<Pair<String, () -> Unit>>()
        acts.add(a.getString(if (open) R.string.hall_collapse else R.string.hall_expand) to { toggleHall(h.id) })
        acts.addAll(RoomFlows.hallActions(a, h))
        b.head.accessibilityActions(acts)
        // Запити на вхід — лише адміністратор; рядок одразу під назвою коридору.
        RoomFlows.fillRequests(a, b.requests, h)
        // Останнє оголошення.
        val last = h.board.maxByOrNull { it.ts }
        b.board.visibility = if (last != null && open) View.VISIBLE else View.GONE
        if (last != null) {
            b.board.text = RoomText.boardHead(a, null, last)
            val ba = ArrayList<Pair<String, () -> Unit>>()
            ba.add(a.getString(R.string.hall_board_all) to { RoomFlows.boardAll(a, h.id) })
            if (h.admin) {
                ba.add(a.getString(R.string.hall_board_write) to { RoomFlows.boardWrite(a, h.id, null) })
                ba.add(a.getString(R.string.hall_board_change) to { RoomFlows.boardWrite(a, h.id, last) })
                ba.add(a.getString(R.string.hall_board_remove) to { RoomFlows.boardRemove(a, h.id, last) })
            }
            b.board.accessibilityActions(ba)
        }
        b.boardWrite.visibility = if (h.admin && last == null && open) View.VISIBLE else View.GONE
        // Кімнати.
        b.rooms.visibility = if (open) View.VISIBLE else View.GONE
        val ids = h.rooms.map { it.id }
        for (id in b.rows.keys.toList()) if (id !in ids) { b.rooms.removeView(b.rows[id]!!.box); b.rows.remove(id) }
        for ((i, r) in h.rooms.withIndex()) {
            val row = b.rows[r.id] ?: makeRow(r.id).also { b.rows[r.id] = it }
            if (b.rooms.indexOfChild(row.box) != i) { b.rooms.removeView(row.box); b.rooms.addView(row.box, i) }
            fillRow(row, h, r)
        }
        b.noRooms.visibility = if (open && h.rooms.isEmpty()) View.VISIBLE else View.GONE
        b.addRoom.visibility = if (open && h.maker) View.VISIBLE else View.GONE
    }

    private fun makeRow(id: String): Row {
        val line = a.ui.text("", 18).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val names = a.ui.text("", 16).apply { visibility = View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setPadding(a.ui.dp(12), a.ui.dp(4), 0, 0) }
        val box = a.ui.vertical().apply {
            setPadding(a.ui.dp(12), a.ui.dp(12), a.ui.dp(12), a.ui.dp(12)); minimumHeight = a.ui.dp(56)
            isClickable = true; isFocusable = true; isLongClickable = true
            background = a.ui.ripple(a.ui.rounded(a.p.surface, 14), a.p.text)
            addView(line); addView(names)
        }
        box.setOnClickListener { RoomFlows.open(a, id) }
        box.setOnLongClickListener { toggleRoom(id); true }
        box.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(a.ui.dp(8), 0, 0, a.ui.dp(8)) }
        return Row(box, line, names)
    }

    private fun fillRow(row: Row, h: Rooms.Hall, r: Rooms.Room) {
        val sentence = RoomText.roomLine(a, r)
        row.line.text = sentence
        val open = r.id in expandedRooms
        val here = r.here().map { it.nick }
        row.names.text = if (here.isEmpty()) a.getString(R.string.room_nobody) else here.joinToString(", ")
        row.names.visibility = if (open) View.VISIBLE else View.GONE
        row.box.contentDescription = sentence + (if (open) ". " + row.names.text else "")
        row.box.stateDescriptionCompat(a.getString(if (open) R.string.expanded else R.string.collapsed))
        val acts = ArrayList<Pair<String, () -> Unit>>()
        acts.add(a.getString(R.string.room_enter) to { RoomFlows.open(a, r.id) })
        acts.add(a.getString(if (open) R.string.room_who_hide else R.string.room_who) to { toggleRoom(r.id) })
        acts.addAll(RoomFlows.roomActions(a, h, r))
        row.box.accessibilityActions(acts)
    }

    private fun toggleHall(id: String) {
        val open = id in collapsed
        if (open) collapsed.remove(id) else collapsed.add(id)
        update()
        a.say(a.getString(if (open) R.string.expanded else R.string.collapsed))
    }

    private fun toggleRoom(id: String) {
        val open = id !in expandedRooms
        if (open) expandedRooms.add(id) else expandedRooms.remove(id)
        update()
        val r = m.rooms.room(id)
        a.say(if (open) (r?.here()?.map { it.nick }?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: a.getString(R.string.room_nobody)) else a.getString(R.string.collapsed))
    }
}

fun View.accessibilityHeadingCompat() { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

/** Слова про кімнату, однакові у «Вітальні» й на екрані кімнати. */
object RoomText {
    /** 15: назва, яку «вітальня» отримує сама: «Вітальня: Олена». Її бачать запрошені. */
    fun autoHallName(a: BaseActivity): String = a.getString(R.string.hall_auto_name, a.m.myName).take(60)

    /** Своя — «Моя вітальня» (і назва, якщо людина дала свою), чужа — її назва. */
    fun hallTitle(a: BaseActivity, h: Rooms.Hall): String = when {
        !h.admin -> h.name
        h.name.isBlank() || h.name == autoHallName(a) -> a.getString(R.string.hall_yours)
        else -> a.getString(R.string.hall_yours) + ", " + h.name
    }

    fun people(a: android.content.Context, n: Int): String = if (n == 0) a.getString(R.string.room_nobody) else a.resources.getQuantityString(R.plurals.room_people, n, n)

    fun playing(a: android.content.Context, r: Rooms.Room): String = when (r.playing?.optString("type")) {
        "radio" -> a.getString(R.string.room_plays_radio)
        "music" -> a.getString(R.string.room_plays_music)
        else -> ""
    }

    /** «Розмови, 2 з 6, грає радіо», «Допомога, з паролем, нікого немає», «Музика, 6 з 6, місць немає». */
    fun roomLine(a: android.content.Context, r: Rooms.Room, withName: Boolean = true): String {
        val parts = ArrayList<String>()
        if (withName) parts.add(r.name)
        if (r.locked) parts.add(a.getString(R.string.room_locked))
        parts.add(if (r.hereCount == 0) a.getString(R.string.room_nobody) else a.getString(R.string.room_count, r.hereCount, r.max))
        if (r.full) parts.add(a.getString(R.string.room_no_places))
        playing(a, r).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.joinToString(", ")
    }

    /** Для екрана кімнати. */
    fun summary(a: BaseActivity, r: Rooms.Room, withName: Boolean): String = roomLine(a, r, withName)

    /** «сьогодні о 14:20», «вчора о 9:05», «3 січня о 18:00». */
    fun whenText(a: android.content.Context, ts: Long): String {
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
        return when {
            DateUtils.isToday(ts) -> a.getString(R.string.hall_today_at, time)
            DateUtils.isToday(ts + DateUtils.DAY_IN_MILLIS) -> a.getString(R.string.hall_yesterday_at, time)
            else -> Lang.date(a, "dMMMMHHmm", ts)
        }
    }

    /** «Оголошення, сьогодні о 14:20: Увечері о восьмій слухаємо книжку». З назвою коридору — для диктора. */
    fun boardHead(a: android.content.Context, hall: String?, e: Rooms.BoardEntry): String =
        (if (hall != null) "$hall. " else "") + a.getString(R.string.hall_board_line, whenText(a, e.ts), e.text)
}

/** Дії «Вітальні»: коридор, кімнати, запрошення, пароль, оголошення, запити. */
object RoomFlows {

    // ------------------------------------------------------------ зайти в кімнату

    /**
     * Зайти в кімнату (з коридору чи з іншої кімнати). Місць немає чи пароль не підійшов — людина лишається, де була.
     * Пароль питається один раз; запам'ятаний лежить у захищеному сховищі телефона (RoomPasswords).
     */
    fun open(a: BaseActivity, roomId: String, typed: String? = null, fromRoom: Boolean = false) {
        val mm = a.roomMessengerOrDefault()
        val r = mm.rooms.room(roomId) ?: return
        if (RoomVoice.roomId == roomId) { a.startActivity(Intent(a, RoomActivity::class.java).putExtra("room", roomId)); return }
        if (r.full) { a.info(r.name, fullText(a, r.max)); return }
        val derived = when {
            typed != null -> Rooms.derive(roomId, typed)
            r.locked && !r.access -> RoomPasswords.get(a, roomId) ?: run { askPassword(a, r, fromRoom); return }
            else -> null
        }
        a.task({ mm.rooms.enter(roomId, derived) }, { res ->
            when (res.result) {
                "ok" -> {
                    if (typed != null && RoomPasswords.remember(a)) RoomPasswords.put(a, roomId, derived!!)
                    a.startActivity(Intent(a, RoomActivity::class.java).putExtra("room", roomId).putExtra("enter", true).putExtra("switched", fromRoom))
                }
                "full" -> a.info(r.name, fullText(a, r.max))
                "need_password" -> { RoomPasswords.forget(a, roomId); askPassword(a, r, fromRoom) }
                "bad_password" -> {
                    // Запам'ятаний пароль перестав підходити (його змінили) — питаємо новий.
                    if (typed == null) { RoomPasswords.forget(a, roomId); askPassword(a, r, fromRoom) }
                    else { a.say(a.getString(R.string.room_password_bad)); askPassword(a, r, fromRoom, bad = true) }
                }
                "wait" -> a.info(r.name, a.getString(R.string.room_password_wait))
                else -> {}
            }
        })
    }

    fun fullText(a: android.content.Context, n: Int) = a.resources.getQuantityString(R.plurals.room_full_n, n, n)

    private fun askPassword(a: BaseActivity, r: Rooms.Room, fromRoom: Boolean, bad: Boolean = false) {
        val box = a.ui.vertical(16)
        box.addView(a.ui.text(a.getString(if (bad) R.string.room_password_bad_again else R.string.room_password_ask, r.name), 16))
        val field = passwordField(a, a.getString(R.string.room_password))
        box.addView(field.first); box.addView(field.second)
        val remember = CheckBox(a).apply { text = a.getString(R.string.room_password_remember); isChecked = RoomPasswords.remember(a); textSize = 16f; minHeight = a.ui.dp(48) }
        box.addView(remember)
        android.app.AlertDialog.Builder(a).setTitle(r.name).setView(box)
            .setPositiveButton(R.string.room_enter) { _, _ ->
                RoomPasswords.setRemember(a, remember.isChecked)
                val t = field.first.text.toString()
                if (t.isEmpty()) return@setPositiveButton
                open(a, r.id, typed = t, fromRoom = fromRoom)
            }.setNegativeButton(R.string.cancel, null).show()
        field.first.requestFocus()
    }

    /** Поле пароля з прапорцем «Показати пароль». Диктор читає символи так, як налаштовано на телефоні. */
    fun passwordField(a: BaseActivity, hint: String): Pair<EditText, CheckBox> {
        val f = a.ui.input(hint).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(100))
        }
        val show = CheckBox(a).apply {
            text = a.getString(R.string.room_password_show); textSize = 16f; minHeight = a.ui.dp(48)
            setOnCheckedChangeListener { _, on ->
                val sel = f.selectionEnd
                f.inputType = InputType.TYPE_CLASS_TEXT or (if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
                f.setSelection(sel.coerceAtMost(f.text.length))
            }
        }
        return f to show
    }

    // ------------------------------------------------------------ коридор

    /** Меню коридору (звичайний подвійний дотик на назві). Ті самі пункти — дії доступності. */
    fun hallActions(a: BaseActivity, h: Rooms.Hall): List<Pair<String, () -> Unit>> {
        val acts = ArrayList<Pair<String, () -> Unit>>()
        if (h.admin) acts.add(a.getString(R.string.room_invite) to { inviteMenu(a, h.id) })
        acts.add(a.getString(R.string.hall_board_all) to { boardAll(a, h.id) })
        if (h.admin) acts.add(a.getString(R.string.hall_board_write) to { boardWrite(a, h.id, null) })
        acts.add(a.getString(R.string.hall_settings) to { a.startActivity(Intent(a, RoomSettingsActivity::class.java).putExtra("hall", h.id)) })
        if (h.admin) acts.add(a.getString(R.string.hall_delete) to { deleteHall(a, h.id) })
        else acts.add(a.getString(R.string.room_leave_forever) to { leaveForever(a, h.id) })
        return acts
    }

    fun hallMenu(a: BaseActivity, hallId: String) {
        val h = a.m.rooms.hall(hallId) ?: return
        val items = hallActions(a, h)
        a.choose(RoomText.hallTitle(a, h), items.map { it.first }) { items[it].second() }
    }

    /** Дії кімнати у «Вітальні»: налаштування, вище, нижче, видалити. */
    fun roomActions(a: BaseActivity, h: Rooms.Hall, r: Rooms.Room): List<Pair<String, () -> Unit>> {
        val acts = ArrayList<Pair<String, () -> Unit>>()
        acts.add(a.getString(R.string.room_settings) to { a.startActivity(Intent(a, RoomSettingsActivity::class.java).putExtra("room", r.id)) })
        if (h.admin && h.rooms.size > 1) {
            if (h.rooms.first().id != r.id) acts.add(a.getString(R.string.room_up) to { a.task({ a.m.rooms.moveUp(r.id) }, { a.say(a.getString(R.string.room_up)) }) })
            if (h.rooms.last().id != r.id) acts.add(a.getString(R.string.room_down) to { a.task({ a.m.rooms.moveDown(r.id) }, { a.say(a.getString(R.string.room_down)) }) })
        }
        if (r.manage) acts.add(a.getString(R.string.room_delete_room) to { deleteRoom(a, r.id) })
        return acts
    }

    /**
     * «Створити кімнату». hallId == null — це перша кімната: «вітальню» сервер створює сам, людині про це не кажемо.
     * 15: вікно не закривається, доки кімната справді не створена; що не так — написано в самому вікні.
     */
    fun addRoom(a: BaseActivity, hallId: String?) {
        val h = (hallId?.let { a.m.rooms.hall(it) } ?: a.m.rooms.ownHall())
        if (hallId != null && h == null) { a.info(a.getString(R.string.room_add), a.getString(R.string.room_invite_gone)); return }
        // Коли кімнат уже 10, кажемо словами, а не ховаємо кнопку мовчки.
        if (h != null && h.rooms.size >= h.maxRooms) { a.info(a.getString(R.string.room_add), a.getString(R.string.room_add_limit, h.maxRooms)); return }
        val caps = h?.caps ?: listOf(2, 3, 4, 5, 6)
        val box = a.ui.vertical(16)
        val name = a.ui.input(a.getString(R.string.room_name_hint)).apply { filters = arrayOf(InputFilter.LengthFilter(60)); setSingleLine() }
        box.addView(a.ui.text(a.getString(R.string.room_name_hint), 15, a.p.text2)); box.addView(name)
        val problem = a.ui.text("", 16, a.p.danger).apply { visibility = View.GONE; setPadding(0, a.ui.dp(8), 0, a.ui.dp(8)); isFocusable = true }
        box.addView(problem)
        var cap = caps.maxOrNull() ?: 6
        val capRow = a.ui.row(a.getString(R.string.room_cap), a.getString(R.string.room_cap_n, cap)) {}
        capRow.setOnClickListener { a.choose(a.getString(R.string.room_cap), caps.map { a.getString(R.string.room_cap_n, it) }) { i -> cap = caps[i]; setRowSub(capRow, a.getString(R.string.room_cap_n, cap)) } }
        box.addView(capRow)
        box.addView(a.ui.text(a.getString(R.string.room_password_opt), 15, a.p.text2))
        val pw = passwordField(a, a.getString(R.string.room_password_opt))
        box.addView(pw.first); box.addView(pw.second)
        val d = android.app.AlertDialog.Builder(a).setTitle(R.string.room_add).setView(a.ui.scroll(box))
            .setPositiveButton(R.string.room_create_ok, null).setNegativeButton(R.string.cancel, null).create()
        d.show()
        val ok = d.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        fun wrong(text: String, field: View?) {
            problem.text = text; problem.visibility = View.VISIBLE
            a.say(text)
            (field ?: problem).requestFocus()
        }
        ok.setOnClickListener {
            val n = name.text.toString().trim()
            val p = pw.first.text.toString()
            if (n.isEmpty()) { wrong(a.getString(R.string.room_name_empty), name); return@setOnClickListener }
            if (p.isNotEmpty() && p.length < 4) { wrong(a.getString(R.string.room_password_short), pw.first); return@setOnClickListener }
            problem.visibility = View.GONE; ok.isEnabled = false
            val rooms = a.m.rooms
            a.task({ rooms.create(h?.id, RoomText.autoHallName(a), a.m.myName, n, cap, p.ifEmpty { null }) }, { id ->
                if (p.isNotEmpty()) RoomPasswords.put(a, id, Rooms.derive(id, p))
                try { d.dismiss() } catch (e: Exception) { }
                fun toRow() { LoungeView.focusRoom = id; rooms.announce() }
                if (h == null) android.app.AlertDialog.Builder(a).setTitle(n).setMessage(R.string.hall_created_invite_q)
                    .setPositiveButton(R.string.room_invite_people) { _, _ -> inviteMenu(a, rooms.hallOf(id)) }
                    .setNegativeButton(R.string.later) { _, _ -> toRow() }.show()
                else { a.say(a.getString(R.string.room_created, n)); toRow() }
            }, { e ->
                ok.isEnabled = true
                wrong(if ((e as? ApiException)?.code == "rooms_full") a.getString(R.string.room_add_limit, h?.maxRooms ?: 10) else a.errorText(e), null)
            })
        }
    }

    /** Підпис під назвою рядка налаштування (ui.row: другий TextView). */
    fun setRowSub(row: LinearLayout, text: String) {
        fun walk(v: View): List<TextView> = if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { walk(v.getChildAt(it)) } else emptyList()
        walk(row).getOrNull(1)?.text = text
        row.contentDescription = null
    }

    fun deleteRoom(a: BaseActivity, roomId: String, after: () -> Unit = {}) {
        val r = a.m.rooms.room(roomId) ?: return
        a.confirm(a.getString(R.string.room_delete_room), a.getString(R.string.room_delete_room_q, r.name), a.getString(R.string.delete)) {
            a.task({ a.m.rooms.deleteRoom(roomId) }, { RoomPasswords.forget(a, roomId); a.toast(a.getString(R.string.room_deleted, r.name)); after() })
        }
    }

    fun deleteHall(a: BaseActivity, hallId: String, after: () -> Unit = {}) {
        val h = a.m.rooms.hall(hallId) ?: return
        a.confirm(a.getString(R.string.hall_delete), a.getString(R.string.hall_delete_q, h.name, h.rooms.size), a.getString(R.string.delete)) {
            if (RoomVoice.roomId != null && a.m.rooms.hallOf(RoomVoice.roomId!!) == hallId) RoomVoice.leave(a)
            a.task({ a.m.rooms.deleteHall(hallId) }, { a.toast(a.getString(R.string.hall_deleted)); after() })
        }
    }

    fun leaveForever(a: BaseActivity, hallId: String, after: () -> Unit = {}) {
        val name = a.m.rooms.hall(hallId)?.name ?: ""
        a.confirm(a.getString(R.string.room_leave_forever), a.getString(R.string.hall_leave_q, name), a.getString(R.string.room_leave_forever)) {
            if (RoomVoice.roomId != null && a.m.rooms.hallOf(RoomVoice.roomId!!) == hallId) RoomVoice.leave(a)
            a.task({ a.m.rooms.leaveForever(hallId) }, { a.toast(a.getString(R.string.room_left, name)); after() })
        }
    }

    // ------------------------------------------------------------ запити на вхід (14, розділ 9)

    /** Рядок «Олена хоче зайти» з «Дозволити» і «Відхилити» (кнопки й дії доступності). Кілька — «Хочуть зайти: 2», далі кожен. */
    fun fillRequests(a: BaseActivity, box: LinearLayout, h: Rooms.Hall) {
        val want = if (h.admin) h.requests else emptyList()
        val sig = want.joinToString(",") { it.id }
        if (box.tag == sig) return
        box.tag = sig
        box.removeAllViews()
        if (want.isEmpty()) return
        if (want.size > 1) box.addView(a.ui.text(a.getString(R.string.hall_requests_count, want.size), 17).apply { setTypeface(null, android.graphics.Typeface.BOLD); setPadding(a.ui.dp(8), a.ui.dp(6), 0, a.ui.dp(2)) })
        for (q in want) {
            val who = if (q.name.isNotEmpty() && q.name != q.nick) a.getString(R.string.room_request_who, q.nick, q.name) else q.nick
            val row = a.ui.vertical().apply { setPadding(a.ui.dp(8), a.ui.dp(6), a.ui.dp(8), a.ui.dp(6)) }
            val line = a.ui.text(a.getString(R.string.room_request_line, who), 17).apply { isFocusable = true }
            line.accessibilityActions(listOf(a.getString(R.string.room_allow) to { answer(a, h.id, q.id, true) }, a.getString(R.string.room_decline) to { answer(a, h.id, q.id, false) }))
            row.addView(line)
            val b = a.ui.horizontal()
            b.addView(a.ui.button(a.getString(R.string.room_allow)) { answer(a, h.id, q.id, true) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            b.addView(a.ui.button(a.getString(R.string.room_decline), quiet = true) { answer(a, h.id, q.id, false) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(b)
            box.addView(row)
        }
    }

    fun answer(a: BaseActivity, hallId: String, user: String, ok: Boolean) {
        val mm = a.roomMessengerOrDefault()
        a.task({ mm.rooms.answer(hallId, user, ok) }, { h ->
            a.getSystemService(android.app.NotificationManager::class.java)?.cancel(RoomNotify.requestId(hallId, user))
            if (ok && h.members.none { it.id == user }) a.info(a.getString(R.string.room_allow), a.resources.getQuantityString(R.plurals.hall_full_n, h.maxPeople, h.maxPeople))
            else a.say(a.getString(if (ok) R.string.room_allowed else R.string.room_declined))
        })
    }

    // ------------------------------------------------------------ запрошення

    /** Запрошення в коридор: надіслати в чат, поділитися, скопіювати, нове посилання, скасувати. */
    fun inviteMenu(a: BaseActivity, hallId: String) {
        val has = a.m.rooms.hasInvite(hallId)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(a.getString(R.string.room_invite_chat) to { withLink(a, hallId, false) { t -> sendToChat(a, t) } })
        items.add(a.getString(R.string.share_link) to { withLink(a, hallId, false) { t -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), a.getString(R.string.share_link))) } })
        items.add(a.getString(R.string.room_invite_copy) to { withLink(a, hallId, false) { t -> copy(a, t) } })
        if (has) {
            items.add(a.getString(R.string.new_link) to { withLink(a, hallId, true) { t -> copy(a, t) } })
            items.add(a.getString(R.string.cancel_link) to { a.task({ a.m.rooms.cancelInvite(hallId) }, { a.toast(a.getString(R.string.link_cancelled)) }) })
        }
        a.choose(a.getString(R.string.room_invite), items.map { it.first }) { items[it].second() }
    }

    private fun withLink(a: BaseActivity, hallId: String, renew: Boolean, then: (String) -> Unit) {
        a.task({ a.m.rooms.inviteLink(hallId, renew) }, { link ->
            val name = a.m.rooms.hall(hallId)?.name ?: ""
            then(a.getString(R.string.hall_invite_text, a.m.myName) + "\n" + link)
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

    // ------------------------------------------------------------ люди й оголошення

    fun who(a: BaseActivity, roomId: String) {
        a.task({ a.m.rooms.refresh(roomId) ?: a.m.rooms.room(roomId) }, { r ->
            if (r == null) return@task
            val here = r.here()
            a.info(r.name, if (here.isEmpty()) a.getString(R.string.room_nobody) else here.joinToString("\n") { RoomText.personLine(a, r, it, withState = false) })
        })
    }

    /** Усі оголошення коридору, новіші спершу. */
    fun boardAll(a: BaseActivity, hallId: String) {
        val mm = a.roomMessengerOrDefault()
        a.task({ mm.rooms.refreshHall(hallId) ?: mm.rooms.hall(hallId) }, { h ->
            if (h == null) return@task
            if (h.board.isEmpty()) { a.info(a.getString(R.string.hall_board_all), a.getString(R.string.room_board_empty)); return@task }
            val sorted = h.board.sortedByDescending { it.ts }
            if (!h.admin) { a.info(a.getString(R.string.hall_board_all), sorted.joinToString("\n\n") { RoomText.boardHead(a, null, it) }); return@task }
            a.choose(a.getString(R.string.hall_board_all), sorted.map { RoomText.boardHead(a, null, it) }) { i ->
                val e = sorted[i]
                val items = listOf(a.getString(R.string.hall_board_change) to { boardWrite(a, hallId, e) }, a.getString(R.string.hall_board_remove) to { boardRemove(a, hallId, e) })
                a.choose(a.getString(R.string.room_board), items.map { it.first }) { items[it].second() }
            }
        })
    }

    /** «Написати оголошення» (e == null) або «Змінити». Лише адміністратор; сервер перевіряє. */
    fun boardWrite(a: BaseActivity, hallId: String, e: Rooms.BoardEntry?) {
        val mm = a.roomMessengerOrDefault()
        a.askLine(a.getString(if (e == null) R.string.hall_board_write else R.string.hall_board_change), "", a.getString(R.string.save), e?.text ?: "") { t ->
            if (t.isBlank()) return@askLine
            a.task({ if (e == null) mm.rooms.boardAdd(hallId, t.trim().take(500)) else mm.rooms.boardEdit(hallId, e.id, t.trim().take(500)) }, {
                a.say(a.getString(R.string.hall_board_saved))
            }, { x -> if ((x as? ApiException)?.code == "board_full") a.info(a.getString(R.string.room_board), a.getString(R.string.room_board_full)) else a.showError(x) })
        }
    }

    fun boardRemove(a: BaseActivity, hallId: String, e: Rooms.BoardEntry) {
        val mm = a.roomMessengerOrDefault()
        a.confirm(a.getString(R.string.hall_board_remove), a.getString(R.string.room_board_delete_q), a.getString(R.string.hall_board_remove)) {
            a.task({ mm.rooms.boardDelete(hallId, e.id) }, { a.say(a.getString(R.string.hall_board_removed)) })
        }
    }

    /** Відкрили посилання-запрошення в коридор. */
    fun join(a: BaseActivity, code: String, info: org.json.JSONObject) {
        a.startActivity(Intent(a, JoinRoomActivity::class.java).putExtra("code", code).putExtra("name", info.optString("name")).putExtra("inviter", info.optString("inviter_name")))
    }
}

/** Акаунт для екранів «Вітальні»: якщо екран відкрито для іншого акаунта (slot), то його. */
fun BaseActivity.roomMessengerOrDefault(): Messenger = try { roomMessenger() } catch (e: Exception) { m }

/** Екран «Приєднатися»: назва коридору, хто запрошує, псевдонім у цьому коридорі. */
class JoinRoomActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        val code = intent.getStringExtra("code") ?: run { finish(); return }
        val name = intent.getStringExtra("name") ?: ""
        val inviter = intent.getStringExtra("inviter") ?: ""
        val col = ui.vertical(16)
        col.addView(ui.title(name))
        col.addView(ui.text(getString(R.string.hall_join_who, inviter), 17))
        col.addView(ui.space(12))
        col.addView(ui.text(getString(R.string.hall_nick_here), 15, p.text2))
        val nick = ui.input(getString(R.string.hall_nick_here)).apply { setText(m.myName); filters = arrayOf(InputFilter.LengthFilter(40)) }
        col.addView(nick)
        col.addView(ui.text(getString(R.string.hall_join_note), 15, p.text2).apply { setPadding(0, ui.dp(8), 0, ui.dp(12)) })
        col.addView(ui.button(getString(R.string.room_join)) {
            val k = nick.text.toString().trim().ifEmpty { m.myName }
            task({ m.rooms.join(code, k) }, { r ->
                Invites.clear(this)
                if (r.optString("state") == "member") {
                    startActivity(Intent(this, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", r.optString("room")).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish()
                } else { info(getString(R.string.room_join), getString(R.string.hall_request_sent)); say(getString(R.string.hall_request_sent)) }
            }, { e ->
                when ((e as? ApiException)?.code) {
                    "banned" -> { Invites.clear(this); info(getString(R.string.room_join), getString(R.string.room_banned)) }
                    "room_full" -> info(getString(R.string.room_join), getString(R.string.hall_full_join))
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
