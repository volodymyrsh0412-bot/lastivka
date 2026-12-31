package ua.lastivka.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import org.json.JSONArray
import ua.lastivka.core.model.Contact

/** Вкладка «Друзі»: список, пошук за іменем, «Запросити», запити на додавання. */
class FriendsView(private val a: MainActivity) {
    private val ui = a.ui
    private val p = a.p
    private val list = ui.vertical()
    val view: View

    init {
        val col = ui.vertical(16)
        col.addView(ui.button(a.getString(R.string.invite)) { Invite.show(a) })
        col.addView(ui.space(12))
        val search = ui.input(a.getString(R.string.find_by_name)).apply { contentDescription = a.getString(R.string.find_by_name) }
        col.addView(search)
        col.addView(ui.flatButton(a.getString(R.string.find)) {
            val q = search.text.toString().trim()
            if (q.length < 3) { a.say(a.getString(R.string.find_short)); return@flatButton }
            a.task({ a.m.search(q) }, { showResults(it) })
        })
        col.addView(list)
        view = ui.scroll(col)
        reload()
    }

    private fun showResults(r: JSONArray) {
        if (r.length() == 0) { a.info(a.getString(R.string.find), a.getString(R.string.nobody_found)); return }
        val items = (0 until r.length()).map { r.getJSONObject(it) }
        a.choose(a.getString(R.string.found), items.map { "${it.optString("name")} (@${it.optString("handle")})" }) { i ->
            val u = items[i]
            a.confirm(a.getString(R.string.add_friend), a.getString(R.string.add_friend_q, u.optString("name")), a.getString(R.string.send_request)) {
                a.task({ a.m.requestFriend(u.getString("id")) }, { a.toast(a.getString(R.string.request_sent)) })
            }
        }
    }

    fun reload() {
        list.removeAllViews()
        val contacts = a.m.store.contacts()
        val incoming = contacts.filter { it.state == "incoming" }
        val requested = contacts.filter { it.state == "requested" }
        val friends = contacts.filter { it.state == "friend" }.sortedBy { it.name.lowercase() }
        if (incoming.isNotEmpty()) {
            list.addView(ui.title(a.getString(R.string.requests), 20))
            for (c in incoming) list.addView(requestRow(c))
        }
        list.addView(ui.title(a.getString(R.string.friends_count, friends.size), 20))
        if (friends.isEmpty()) list.addView(ui.text(a.getString(R.string.no_friends_yet), 16, p.text2))
        for (c in friends) list.addView(friendRow(c))
        if (requested.isNotEmpty()) {
            list.addView(ui.title(a.getString(R.string.waiting_answer), 20))
            for (c in requested) list.addView(ui.text(c.name, 17, p.text2))
        }
        val blocked = contacts.filter { it.state == "blocked" }
        if (blocked.isNotEmpty()) list.addView(ui.text(a.getString(R.string.blocked_count, blocked.size), 15, p.text2))
    }

    private fun requestRow(c: Contact): View = ui.vertical().apply {
        setPadding(0, ui.dp(8), 0, ui.dp(8))
        addView(ui.text(a.getString(R.string.wants_to_add, c.name), 17))
        addView(ui.horizontal().apply {
            addView(ui.button(a.getString(R.string.accept)) { a.task({ a.m.respondFriend(c.id, true) }, { reload() }) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(a), LinearLayout.LayoutParams(ui.dp(16), 1)) // проміжок між кнопками
            addView(ui.button(a.getString(R.string.decline), quiet = true) { a.task({ a.m.respondFriend(c.id, false) }, { reload() }) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
    }

    private fun friendRow(c: Contact): View = ui.horizontal().apply {
        setPadding(0, ui.dp(8), 0, ui.dp(8)); minimumHeight = ui.dp(64); background = ui.ripple(null); isClickable = true; isFocusable = true
        addView(ui.avatar(c.name, c.id))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        col.addView(ui.text(c.name, 18))
        val sub = mutableListOf<String>()
        if (c.verified) sub.add(a.getString(R.string.verified))
        if (c.keyChanged) sub.add(a.getString(R.string.key_changed_short))
        if (sub.isNotEmpty()) col.addView(ui.text(sub.joinToString(", "), 14, if (c.keyChanged) p.danger else p.text2))
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = (listOf(c.name) + sub).joinToString(", ")
        setOnClickListener { a.m.ensureDirectChat(c.id); a.openChat(c.id) }
        accessibilityActions(listOf(
            a.getString(R.string.profile) to { a.startActivity(Intent(a, ContactActivity::class.java).putExtra("user", c.id)) },
        ))
        setOnLongClickListener { a.startActivity(Intent(a, ContactActivity::class.java).putExtra("user", c.id)); true }
    }
}

/** Кнопка «Запросити»: через месенджер, через SMS або скопіювати посилання. */
object Invite {
    fun show(a: BaseActivity) {
        a.choose(a.getString(R.string.invite), listOf(a.getString(R.string.invite_messenger), a.getString(R.string.invite_sms), a.getString(R.string.invite_copy))) { i ->
            a.task({ a.m.createInvite() }, { inv ->
                val text = a.getString(R.string.invite_text, a.m.myName) + " " + inv.link
                when (i) {
                    0 -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), a.getString(R.string.invite_messenger)))
                    1 -> sms(a, text)
                    2 -> {
                        a.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText(a.getString(R.string.app_name), inv.link))
                        a.toast(a.getString(R.string.link_copied))
                    }
                }
            })
        }
    }

    /** SMS іде з телефона самої людини. Перед надсиланням — попередження про плату оператора. */
    private fun sms(a: BaseActivity, text: String) {
        val prefs = a.getSharedPreferences("invite", 0)
        val go = { pickContact(a, text) }
        if (prefs.getBoolean("no_sms_warning", false)) { go(); return }
        val box = a.ui.vertical(20)
        box.addView(a.ui.text(a.getString(R.string.sms_warning)))
        val cb = a.ui.check(a.getString(R.string.dont_warn_again), false) {}
        box.addView(cb)
        AlertDialog.Builder(a).setTitle(a.getString(R.string.invite_sms)).setView(box)
            .setPositiveButton(R.string.send) { _, _ -> if (cb.isChecked) prefs.edit().putBoolean("no_sms_warning", true).apply(); go() }
            .setNeutralButton(R.string.choose_messenger) { _, _ -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), a.getString(R.string.invite_messenger))) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun pickContact(a: BaseActivity, text: String) {
        pendingText = text
        try { a.startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_CONTACT) }
        catch (e: Exception) { a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).putExtra("sms_body", text)) }
    }

    var pendingText = ""
    const val REQ_CONTACT = 77

    /** Викликається з onActivityResult екрана: номер вибраного контакту → програма SMS з готовим текстом. */
    fun onContactPicked(a: BaseActivity, uri: Uri?) {
        var number = ""
        if (uri != null) a.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
            if (c.moveToFirst()) number = c.getString(0) ?: ""
        }
        a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", pendingText))
    }
}
