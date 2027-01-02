package ua.lastivka.app

import android.content.Intent
import android.widget.EditText
import ua.lastivka.core.model.Message

/** 12 (ніч), розділ 22: список справ, нотатка про людину, хештеги — екранна частина. Логіка в ядрі (Messenger). */
object Night12 {

    // ---------- 22.2 Список справ

    fun newTodo(a: BaseActivity, chatId: String) {
        val t = EditText(a).apply { hint = a.getString(R.string.todo_title_field); contentDescription = hint }
        val items = EditText(a).apply { hint = a.getString(R.string.todo_items_field); contentDescription = hint; minLines = 3; setSingleLine(false) }
        val onlyMe = StateCheck(a).apply { text = a.getString(R.string.todo_only_me); textSize = 17f }
        val canAdd = StateCheck(a).apply { text = a.getString(R.string.todo_others_add); textSize = 17f; isChecked = true }
        val box = a.ui.vertical(20).apply { addView(t); addView(items); addView(onlyMe); addView(canAdd) }
        android.app.AlertDialog.Builder(a).setTitle(R.string.todo_attach).setView(box)
            .setPositiveButton(R.string.send) { _, _ ->
                val list = items.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (t.text.isBlank() || list.isEmpty()) { a.info(a.getString(R.string.todo_attach), a.getString(R.string.todo_need)); return@setPositiveButton }
                a.bg { a.m.sendTodo(chatId, t.text.toString(), list, if (onlyMe.isChecked) "author" else "all", canAdd.isChecked) }
                ChatSounds.play(a, "sent")
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun itemLabel(a: BaseActivity, msg: Message, it: ua.lastivka.core.TodoItem): String = when {
        !it.done -> a.getString(R.string.todo_item_off, it.text)
        it.by.isEmpty() -> a.getString(R.string.todo_item_on, it.text)
        else -> a.getString(R.string.todo_item_on_by, it.text, if (it.by == a.m.userId) a.getString(R.string.you) else a.m.senderName(msg.chatId, it.by))
    }

    /** Для диктора: назва, скільки позначено, і всі пункти. */
    fun todoText(a: BaseActivity, msg: Message): String {
        val items = a.m.todoItems(msg)
        return a.getString(R.string.todo_desc, msg.text, items.count { it.done }, items.size, items.joinToString("; ") { itemLabel(a, msg, it) })
    }

    /** На екрані: кожен пункт з нового рядка зі знаком. */
    fun todoLines(a: BaseActivity, msg: Message): String =
        msg.text + "\n" + a.m.todoItems(msg).joinToString("\n") { (if (it.done) "☑ " else "☐ ") + it.text }

    fun todoActions(a: BaseActivity, msg: Message, out: MutableList<Pair<String, () -> Unit>>) {
        out.add(a.getString(R.string.todo_mark_action) to { markDialog(a, msg) })
        if (a.m.todoMayAdd(msg)) out.add(a.getString(R.string.todo_add_action) to { addItem(a, msg) })
    }

    /** Вікно з пунктами: диктор читає «Молоко, не позначено», подвійний дотик позначає одразу. */
    private fun markDialog(a: BaseActivity, msg: Message) {
        if (!a.m.todoMayMark(msg)) { a.info(msg.text, a.getString(R.string.todo_only_author)); return }
        val box = a.ui.vertical(16)
        lateinit var fill: () -> Unit
        fill = {
            box.removeAllViews()
            for (it in a.m.todoItems(msg)) {
                val c = a.ui.check(it.text, it.done) { on -> a.bg { a.m.todoMark(msg, it.id, on) }; box.postDelayed({ fill() }, 150) }
                // Стан словами разом з назвою і тим, хто позначив.
                c.contentDescription = itemLabel(a, msg, it)
                box.add(c)
            }
        }
        fill()
        android.app.AlertDialog.Builder(a).setTitle(msg.text).setView(a.ui.scroll(box)).setPositiveButton(R.string.close, null).show()
    }

    private fun android.widget.LinearLayout.add(v: android.view.View) = addView(v)

    private fun addItem(a: BaseActivity, msg: Message) {
        a.askLine(a.getString(R.string.todo_add_action), a.getString(R.string.todo_add_action), a.getString(R.string.save), "") { x ->
            if (x.isBlank()) return@askLine
            a.task({ a.m.todoAdd(msg, x) }, { ok -> if (!ok) a.info(msg.text, a.getString(R.string.todo_full)) })
        }
    }

    // ---------- 22.6 Хештеги

    fun tagSearch(a: BaseActivity, tag: String, chatId: String) {
        a.choose(a.getString(R.string.tag_action, tag), listOf(a.getString(R.string.tag_here), a.getString(R.string.tag_everywhere))) { w ->
            a.task({ a.m.hashtagSearch(tag, if (w == 0) chatId else null) }, { found ->
                if (found.isEmpty()) { a.info(tag, a.getString(R.string.nothing_found)); return@task }
                val lines = found.reversed().map { m ->
                    val who = if (m.outgoing) a.getString(R.string.you) else a.m.senderName(m.chatId, m.sender)
                    val where = if (w == 1) a.m.store.chat(m.chatId)?.let { a.m.chatTitle(m.chatId) + ", " } ?: "" else ""
                    where + who + ", " + android.text.format.DateUtils.formatDateTime(a, m.ts, android.text.format.DateUtils.FORMAT_SHOW_DATE) + ": " + a.m.previewText(m).take(80)
                }
                a.say(a.getString(R.string.found_n, found.size))
                a.choose(a.getString(R.string.found_n, found.size), lines) { i ->
                    val m = found.reversed()[i]
                    a.startActivity(Intent(a, ChatActivity::class.java).putExtra("chat", m.chatId).putExtra("focus", m.msgId))
                }
            })
        }
    }

    // ---------- 22.4 Нотатка про людину

    fun noteRow(a: BaseActivity, user: String, refill: () -> Unit) = a.ui.row(a.getString(R.string.note_title), a.m.personNote(user).ifEmpty { a.getString(R.string.note_empty) }) {
        val e = a.ui.input(a.getString(R.string.note_title), multiline = true).apply { setText(a.m.personNote(user)); minLines = 3 }
        android.app.AlertDialog.Builder(a).setTitle(R.string.note_title)
            .setView(a.ui.vertical(20).apply { addView(a.ui.text(a.getString(R.string.note_hint), 15, a.p.text2)); addView(e) })
            .setPositiveButton(R.string.save) { _, _ -> a.m.setPersonNote(user, e.text.toString()); a.say(a.getString(R.string.note_saved)); refill() }
            .setNegativeButton(R.string.cancel, null).show()
    }
}
