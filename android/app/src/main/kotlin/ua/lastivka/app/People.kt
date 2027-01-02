package ua.lastivka.app

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import org.json.JSONObject

/** Профіль друга: код безпеки, блокування, скарга, видалення з друзів. */
class ContactActivity : BaseActivity() {
    private lateinit var user: String
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        user = intent.getStringExtra("user") ?: run { finish(); return }
        body = screen(m.nameOf(user)) {}
        bg { try { m.fetchProfile(user); runOnUiThread { build() } } catch (e: Exception) { } }
    }

    override fun onResume() { super.onResume(); build() }

    private fun build() {
        val c = m.store.contact(user) ?: return
        body.removeAllViews()
        body.addView(ui.title(c.name))
        if (c.handle.isNotEmpty()) body.addView(ui.text("@" + c.handle, 16, p.text2))
        if (c.about.isNotEmpty()) body.addView(ui.text(c.about))
        m.birthdayOf(user)?.let { (d, mo, y) -> body.addView(ui.text(getString(R.string.bday_of, Birthdays.text(this, d, mo, y)), 16)) }
        if (c.keyChanged) body.addView(ui.text(getString(R.string.key_changed_long, c.name), 16, p.danger))
        body.addView(ui.space(8))
        body.addView(ui.title(getString(R.string.safety_code), 20))
        body.addView(ui.text(getString(R.string.safety_explain), 15, p.text2))
        val code = ui.text(getString(R.string.loading), 22).apply { setTextIsSelectable(true); minHeight = ui.dp(48) }
        body.addView(code)
        task({ m.safetyCode(user) }, { s ->
            code.text = s
            // Читається групами по 5 цифр, зручно вголос.
            code.contentDescription = s.split(" ").joinToString(". ") { g -> g.toCharArray().joinToString(" ") }
        })
        body.addView(ui.text(if (c.verified) getString(R.string.verified_long) else getString(R.string.not_verified), 16, if (c.verified) p.blue else p.text2))
        body.addView(ui.button(getString(if (c.verified) R.string.unverify else R.string.mark_verified)) { m.markVerified(user, !c.verified); build() })
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.share_code), primary = false) {
            task({ m.safetyCode(user) }, { s -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.share_code_text, c.name, s)), getString(R.string.share_code))) })
        })
        body.addView(ui.space(16))
        // 12 (ніч), розділ 22.4: нотатка про людину — бачу лише я.
        body.addView(Night12.noteRow(this, user) { build() })
        body.addView(ui.row(getString(R.string.write), "") { m.ensureDirectChat(user); startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", user)) })
        body.addView(ui.row(getString(if (c.state == "blocked") R.string.unblock else R.string.block), "") {
            if (c.state == "blocked") task({ m.block(user, false) }, { build() })
            else confirm(getString(R.string.block), getString(R.string.block_q, c.name), getString(R.string.block)) { task({ m.block(user, true) }, { build() }) }
        })
        body.addView(ui.row(getString(R.string.report), getString(R.string.report_sub)) { report(c.name) })
        if (c.state == "friend") body.addView(ui.row(getString(R.string.remove_friend), "", danger = true) {
            confirm(getString(R.string.remove_friend), getString(R.string.remove_friend_q, c.name), getString(R.string.remove)) { task({ m.removeFriend(user) }, { build() }) }
        })
    }

    private fun report(name: String) {
        val e = ui.input(getString(R.string.report_reason), multiline = true)
        val block = ui.check(getString(R.string.report_and_block), true) {}
        AlertDialog.Builder(this).setTitle(getString(R.string.report_title, name)).setView(ui.vertical(20).apply { addView(ui.text(getString(R.string.report_explain), 15, p.text2)); addView(e); addView(block) })
            .setPositiveButton(R.string.send) { _, _ ->
                task({ m.report(user, e.text.toString()); if (block.isChecked) m.block(user, true) }, { toast(getString(R.string.report_sent)); build() })
            }.setNegativeButton(R.string.cancel, null).show()
    }
}

/** Нова група (версія 3). */
class GroupCreateActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildInfo.LEVEL < 3) { info(getString(R.string.new_group), getString(R.string.later_versions)); finish(); return }
        val chosen = HashSet<String>()
        val channel = intent.getBooleanExtra("channel", false)
        screen(getString(if (channel) R.string.new_channel else R.string.new_group)) {
            val label = getString(if (channel) R.string.channel_name else R.string.group_name)
            val name = ui.input(label).apply { contentDescription = label }
            addView(name)
            if (channel) addView(ui.text(getString(R.string.channel_explain), 15, p.text2))
            if (channel) addView(ui.text(getString(R.string.channel_no_secrets), 15, p.danger))
            addView(ui.text(getString(if (channel) R.string.channel_members_pick else R.string.group_members_pick), 18))
            for (c in m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }) addView(ui.check(c.name, false) { if (it) chosen.add(c.id) else chosen.remove(c.id) })
            addView(ui.button(getString(if (channel) R.string.create_channel else R.string.create_group)) {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = getString(R.string.group_name_empty); say(getString(R.string.group_name_empty)); return@button }
                task({ m.createGroup(n, chosen.toList(), channel) }, { g -> startActivity(Intent(this@GroupCreateActivity, ChatActivity::class.java).putExtra("chat", g.id)); finish() })
            })
        }
    }
}

/** Група: учасники, адміністратори, запрошення посиланням (версія 3). */
class GroupActivity : BaseActivity() {
    private lateinit var gid: String
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gid = intent.getStringExtra("group") ?: run { finish(); return }
        body = screen(getString(R.string.group_info)) {}
        bg { m.refreshGroup(gid); runOnUiThread { build() } }
    }

    override fun onResume() { super.onResume(); build() }

    private var anchors = HashMap<String, android.view.View>()
    private var shown = false

    /** 3.1: відкрито з «Додатково» на певному місці — гортаємо туди і ставимо фокус диктора. */
    private fun showAnchor() {
        if (shown) return
        val v = anchors[intent.getStringExtra("show") ?: return] ?: return
        shown = true
        v.post {
            (body.parent as? android.widget.ScrollView)?.smoothScrollTo(0, v.top)
            v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            v.requestFocus()
        }
    }

    private fun build() {
        val g = m.store.group(gid) ?: return
        anchors.clear()
        body.removeAllViews()
        val admin = g.isAdmin(m.userId)
        body.addView(ui.title(g.name))
        if (g.about.isNotEmpty()) body.addView(ui.text(g.about))
        if (g.left) { body.addView(ui.text(getString(R.string.group_left_status), 16, p.danger)); return }
        // 6.2 (зб. 10): адміністратор бачить лише те, на що має право; власник — усе.
        val mayInfo = g.adminMay(m.userId, "info"); val mayLinks = g.adminMay(m.userId, "links"); val mayMembers = g.adminMay(m.userId, "members")
        if (admin) {
            body.addView(ui.title(getString(R.string.extra_group_settings), 20).also { anchors["settings"] = it; it.isFocusable = true })
            if (mayInfo) body.addView(ui.row(getString(R.string.group_rename), "") { rename(g.name, g.about) })
            if (mayInfo) body.addView(ui.check(getString(R.string.only_admins_write_option), g.onlyAdminsWrite) { v -> task({ m.groupUpdate(gid, JSONObject().put("only_admins_write", v)) }, { build() }) })
            if (mayLinks) body.addView(ui.row(getString(R.string.group_invite_link), getString(if (g.inviteCode.isNotEmpty()) R.string.link_active else R.string.link_none)) { inviteLink(g.inviteCode) }.also { anchors["invite"] = it })
            if (mayLinks) body.addView(ui.row(getString(R.string.links_more), getString(R.string.links_more_sub)) { extraLinks() })
            if (mayMembers) body.addView(ui.row(getString(R.string.group_add_members), "") { addMembers() })
        }
        if (admin && mayInfo) {
            // Порядок у групі (Є)
            val slowText = when { g.slow <= 0 -> getString(R.string.slow_off); g.slow < 60 -> getString(R.string.slow_sec, g.slow); else -> getString(R.string.slow_min, g.slow / 60) }
            body.addView(ui.row(getString(R.string.slow_title, slowText), "") {
                val opts = listOf(0, 10, 30, 60, 300, 900, 3600)
                choose(getString(R.string.slow_pick), opts.map { when { it == 0 -> getString(R.string.slow_off); it < 60 -> getString(R.string.slow_sec, it); else -> getString(R.string.slow_min, it / 60) } }) { i ->
                    task({ m.groupUpdate(gid, JSONObject().put("slow", opts[i])) }, { build() })
                }
            })
            body.addView(ui.check(getString(R.string.approve_option), g.approve) { v -> task({ m.groupUpdate(gid, JSONObject().put("approve", v)) }, { build() }) })
            body.addView(ui.check(getString(R.string.members_add_option), g.membersAdd) { v -> task({ m.groupUpdate(gid, JSONObject().put("members_add", v)) }, { build() }) })
            body.addView(ui.check(getString(R.string.members_pin_option), g.membersPin) { v -> task({ m.groupUpdate(gid, JSONObject().put("members_pin", v)) }, { build() }) })
            if (g.channel) body.addView(ui.check(getString(R.string.comments_option), g.comments) { v -> task({ m.groupUpdate(gid, JSONObject().put("comments", v)) }, { build() }) })
            permissions(g)
        }
        if (admin) {
            if (mayMembers) body.addView(ui.row(getString(R.string.requests_row), getString(R.string.requests_count, g.requests)) { requests() })
            if (mayMembers) body.addView(ui.row(getString(R.string.bans_row), "") { bans() })
            body.addView(ui.row(getString(R.string.log_row), "") { adminLog() })
            body.addView(ui.text(getString(R.string.group_load_note), 14, p.text2))
        } else if (g.membersAdd) {
            body.addView(ui.row(getString(R.string.group_add_members), "") { addMembers() })
        }
        body.addView(ui.title(resources.getQuantityString(R.plurals.members, g.members.size, g.members.size), 20).also { anchors["members"] = it; it.isFocusable = true })
        for (mem in g.members.sortedWith(compareBy({ if (it.role == "owner") 0 else if (it.role == "admin") 1 else 2 }, { it.name.lowercase() }))) {
            val role = when (mem.role) { "owner" -> getString(R.string.role_owner); "admin" -> getString(R.string.role_admin); else -> "" }
            val me = mem.id == m.userId
            body.addView(ui.row(if (me) getString(R.string.you) else mem.name, role) {
                if (me) return@row
                val acts = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.write) to { m.ensureDirectChat(mem.id); startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", mem.id)) })
                val owner = g.role(m.userId) == "owner"
                if (owner && mem.role != "owner") acts.add(getString(if (mem.role == "admin") R.string.remove_admin else R.string.make_admin) to { task({ m.groupSetRole(gid, mem.id, mem.role != "admin") }, { build() }) })
                else if (g.adminMay(m.userId, "admins") && mem.role == "member") acts.add(getString(R.string.make_admin) to { task({ m.groupSetRole(gid, mem.id, true) }, { build() }) })
                // 6.2: власник задає кожному адміністраторові окремі права.
                if (owner && mem.role == "admin") acts.add(getString(R.string.admin_rights) to { adminRights(g, mem) })
                // 6.2: обмеження окремого учасника (що саме йому не можна надсилати).
                if (mayMembers && mem.role == "member") acts.add(getString(R.string.member_limits) to { memberLimits(g, mem) })
                if (admin && mayMembers && mem.role == "member" || owner && mem.role != "owner") {
                    acts.add(getString(R.string.remove_from_group) to {
                        confirm(getString(R.string.remove_from_group), getString(R.string.remove_from_group_q, mem.name), getString(R.string.remove)) { task({ m.groupRemove(gid, mem.id) }, { build() }) }
                    })
                    acts.add(getString(R.string.ban_member) to {
                        // 6.5: заборона на годину, добу, тиждень або назавжди.
                        val opts = listOf(1 to R.string.ban_hour, 24 to R.string.ban_day, 168 to R.string.ban_week, 0 to R.string.ban_forever)
                        choose(getString(R.string.ban_member_q, mem.name), opts.map { getString(it.second) }) { i -> task({ m.groupBan(gid, mem.id, true, opts[i].first) }, { build() }) }
                    })
                    if (g.adminMay(m.userId, "delete")) acts.add(getString(R.string.purge_member) to {
                        confirm(getString(R.string.purge_member), getString(R.string.purge_member_q, mem.name), getString(R.string.delete)) { task({ m.purgeMember(gid, mem.id) }, { toast(getString(R.string.purge_done)) }) }
                    })
                }
                choose(mem.name, acts.map { it.first }) { acts[it].second() }
            })
        }
        body.addView(ui.space(16))
        body.addView(ui.button(getString(R.string.leave_group), danger = true) {
            confirm(getString(R.string.leave_group), getString(R.string.leave_group_q, g.name), getString(R.string.leave)) { task({ m.groupLeave(gid) }, { finish() }) }
        })
        showAnchor()
    }

    private fun setPerm(key: String, value: Any) = task({ m.groupUpdate(gid, JSONObject().put("perms", JSONObject().put(key, value))) }, { build() })

    /**
     * Дозволи (розділи 4.5, 4.6, 5.1, 5.3, 6.1, 6.6). Вміст зашифрований, тож сервер лише зберігає дозволи,
     * а програми ховають заборонені кнопки й не показують заборонене від не-адміністраторів.
     */
    private fun permissions(g: ua.lastivka.core.model.GroupInfo) {
        fun perm(key: String, def: Boolean, title: Int) = body.addView(ui.check(getString(title), g.perm(key, def)) { v -> setPerm(key, v) })
        if (!g.channel) {
            body.addView(ui.text(getString(R.string.perm_members_title), 18).apply { setPadding(0, ui.dp(12), 0, ui.dp(4)) })
            perm("m_text", true, R.string.perm_m_text); perm("m_voice", true, R.string.perm_m_voice); perm("m_media", true, R.string.perm_m_media)
            perm("m_files", true, R.string.perm_m_files); perm("m_links", true, R.string.perm_m_links); perm("m_polls", true, R.string.perm_m_polls)
            perm("m_react", true, R.string.perm_m_react); perm("m_topics", false, R.string.perm_m_topics); perm("m_share", true, R.string.perm_m_share)
            val h = g.permNum("new_links_h", 24)
            body.addView(ui.row(getString(R.string.perm_new_links_row), if (h == 0) getString(R.string.slow_off) else getString(R.string.perm_hours, h)) {
                val opts = listOf(0, 1, 24, 72, 168)
                choose(getString(R.string.perm_new_links_row), opts.map { if (it == 0) getString(R.string.slow_off) else getString(R.string.perm_hours, it) }) { i -> setPerm("new_links_h", opts[i]) }
            })
        }
        body.addView(ui.text(getString(R.string.perm_comments_title), 18).apply { setPadding(0, ui.dp(12), 0, ui.dp(4)) })
        if (g.channel) {
            val who = g.permStr("c_who", "all")
            body.addView(ui.row(getString(R.string.perm_c_who), getString(if (who == "admins") R.string.perm_c_who_admins else R.string.perm_c_who_all)) {
                choose(getString(R.string.perm_c_who), listOf(getString(R.string.perm_c_who_all), getString(R.string.perm_c_who_admins))) { i -> setPerm("c_who", if (i == 0) "all" else "admins") }
            })
        }
        perm("c_text", true, R.string.perm_c_text); perm("c_voice", true, R.string.perm_c_voice); perm("c_media", true, R.string.perm_c_media)
        perm("c_files", true, R.string.perm_c_files); perm("c_links", true, R.string.perm_c_links); perm("c_react", true, R.string.perm_c_react)
        if (g.channel) {
            body.addView(ui.text(getString(R.string.perm_channel_title), 18).apply { setPadding(0, ui.dp(12), 0, ui.dp(4)) })
            perm("views", true, R.string.perm_views); perm("sign", false, R.string.perm_sign)
            // 5.3 (зб. 10): нові підписники бачать старі дописи. Попередження — одразу під перемикачем.
            perm("history", true, R.string.perm_history)
            body.addView(ui.text(getString(R.string.channel_no_secrets), 15, p.danger))
        }
        body.addView(ui.text(getString(R.string.perm_note), 14, p.text2))
    }

    /** 6.3: кілька посилань зі строком і кількістю входів. */
    private fun extraLinks() {
        task({ m.groupLinks(gid) }, { list ->
            val labels = list.map { l ->
                val left = (l.optLong("expires") - System.currentTimeMillis()) / 86_400_000L
                val state = if (l.optBoolean("valid")) getString(R.string.link_days_left, maxOf(0L, left)) else getString(R.string.link_expired)
                getString(R.string.link_row, l.optString("name"), l.optInt("uses"), l.optInt("max"), state)
            } + getString(R.string.link_new)
            choose(getString(R.string.links_more), labels) { i ->
                if (i == list.size) newLink()
                else {
                    val l = list[i]; val url = m.groupLinkUrl(l.getString("hash"))
                    val acts = mutableListOf<Pair<String, () -> Unit>>()
                    if (url != null) { acts.add(getString(R.string.copy) to { copy(url) }); acts.add(getString(R.string.share) to { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), getString(R.string.share))) }) }
                    acts.add(getString(R.string.link_revoke) to { task({ m.groupRemoveLink(gid, l.getString("hash")) }, { toast(getString(R.string.link_revoked)) }) })
                    choose(l.optString("name"), acts.map { it.first }) { acts[it].second() }
                }
            }
        })
    }

    private fun newLink() {
        askLine(getString(R.string.link_new), getString(R.string.link_name), getString(R.string.next)) { name ->
            val days = listOf(1, 7, 30, 365)
            choose(getString(R.string.link_days), days.map { resources.getQuantityString(R.plurals.days_n, it, it) }) { d ->
                val maxes = listOf(1, 10, 100, 100000)
                choose(getString(R.string.link_max), maxes.map { if (it >= 100000) getString(R.string.link_unlimited) else it.toString() }) { x ->
                    task({ m.groupAddLink(gid, name.ifBlank { getString(R.string.link_default_name) }, days[d], maxes[x]) }, { url ->
                        copy(url); info(getString(R.string.link_new), getString(R.string.link_created, url))
                    })
                }
            }
        }
    }

    private fun requests() {
        task({ m.groupRequests(gid) }, { list ->
            if (list.isEmpty()) { info(getString(R.string.requests_row), getString(R.string.requests_count, 0)); return@task }
            val acts = list.flatMap { r -> val n = r.optString("name"); listOf<Pair<String, () -> Unit>>(
                getString(R.string.request_accept, n) to { task({ m.groupAnswer(gid, r.getString("user"), true) }, { build() }) },
                getString(R.string.request_decline, n) to { task({ m.groupAnswer(gid, r.getString("user"), false) }, { build() }) }) }
            choose(getString(R.string.requests_row), acts.map { it.first }) { acts[it].second() }
        })
    }

    private fun bans() {
        task({ m.groupBans(gid) }, { list ->
            if (list.isEmpty()) { info(getString(R.string.bans_row), getString(R.string.log_empty)); return@task }
            val names = list.map { m.nameOf(it.getString("user")) }
            choose(getString(R.string.bans_row), names) { i ->
                confirm(getString(R.string.unblock), getString(R.string.unban_q, names[i]), getString(R.string.unblock)) { task({ m.groupBan(gid, list[i].getString("user"), false) }, { build() }) }
            }
        })
    }

    private fun adminLog() {
        task({ m.groupLog(gid) }, { list ->
            if (list.isEmpty()) { info(getString(R.string.log_row), getString(R.string.log_empty)); return@task }
            val words = listOf("added", "removed", "banned", "unbanned", "approved", "declined", "made_admin", "removed_admin", "updated").zip(getString(R.string.log_words).split("|")).toMap()
            val lines = list.map { e ->
                val t = android.text.format.DateUtils.formatDateTime(this, e.getLong("ts"), android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME)
                val target = e.optString("target").let { if (e.optString("action") == "updated") "" else m.nameOf(it) }
                "$t: ${m.nameOf(e.getString("by"))} ${words[e.optString("action")] ?: e.optString("action")} $target".trim()
            }
            info(getString(R.string.log_row), lines.joinToString("\n"))
        })
    }

    /** 6.2: права адміністратора — позначені дозволено, зняті заборонено. */
    private fun adminRights(g: ua.lastivka.core.model.GroupInfo, mem: ua.lastivka.core.model.GroupMember) {
        val keys = listOf("info" to R.string.right_info, "members" to R.string.right_members, "links" to R.string.right_links, "admins" to R.string.right_admins, "delete" to R.string.right_delete, "pin" to R.string.right_pin)
        val checked = BooleanArray(keys.size) { g.adminMay(mem.id, keys[it].first) }
        AlertDialog.Builder(this).setTitle(getString(R.string.admin_rights_title, mem.name))
            .setMultiChoiceItems(keys.map { getString(it.second) }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton(R.string.save) { _, _ ->
                val o = JSONObject(); keys.forEachIndexed { i, k -> if (!checked[i]) o.put(k.first, false) }
                task({ m.groupSetRights(gid, mem.id, o) }, { build(); say(getString(R.string.saved)) })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** 6.2: що окремому учасникові можна надсилати. Загальні дозволи групи діють і далі: тут можна лише обмежити. */
    private fun memberLimits(g: ua.lastivka.core.model.GroupInfo, mem: ua.lastivka.core.model.GroupMember) {
        val keys = listOf("text" to R.string.perm_m_text, "voice" to R.string.perm_m_voice, "media" to R.string.perm_m_media, "files" to R.string.perm_m_files, "links" to R.string.perm_m_links, "polls" to R.string.perm_m_polls, "react" to R.string.perm_m_react)
        val checked = BooleanArray(keys.size) { g.memberLimit(mem.id, "m_" + keys[it].first) }
        AlertDialog.Builder(this).setTitle(getString(R.string.member_limits_title, mem.name))
            .setMultiChoiceItems(keys.map { getString(it.second) }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton(R.string.save) { _, _ ->
                val o = JSONObject(); keys.forEachIndexed { i, k -> if (!checked[i]) o.put("m_" + k.first, false) }
                task({ m.groupSetMemberPerms(gid, mem.id, o) }, { build(); say(getString(R.string.saved)) })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun rename(name: String, about: String) {
        val n = ui.input(getString(R.string.group_name)).apply { setText(name) }
        val a = ui.input(getString(R.string.group_about), multiline = true).apply { setText(about) }
        AlertDialog.Builder(this).setTitle(R.string.group_rename).setView(ui.vertical(20).apply { addView(n); addView(a) })
            .setPositiveButton(R.string.save) { _, _ -> task({ m.groupUpdate(gid, JSONObject().put("name", n.text.toString().trim()).put("about", a.text.toString())) }, { build() }) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun inviteLink(code: String) {
        val items = mutableListOf(getString(R.string.share_link), getString(R.string.new_link))
        if (code.isNotEmpty()) items.add(getString(R.string.cancel_link))
        choose(getString(R.string.group_invite_link), items) { i ->
            when (i) {
                0, 1 -> task({ if (i == 0 && code.isNotEmpty()) "${BuildInfo.SERVER}/g#$code" else m.groupInvite(gid) }, { link ->
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.group_invite_text, m.store.group(gid)?.name ?: "") + " " + link), getString(R.string.share_link)))
                    build()
                })
                2 -> task({ m.groupUninvite(gid) }, { toast(getString(R.string.link_cancelled)); build() })
            }
        }
    }

    private fun addMembers() {
        val g = m.store.group(gid) ?: return
        val friends = m.store.contacts().filter { it.state == "friend" && g.members.none { mm -> mm.id == it.id } }
        if (friends.isEmpty()) { info(getString(R.string.group_add_members), getString(R.string.no_friends_to_add)); return }
        val chosen = BooleanArray(friends.size)
        AlertDialog.Builder(this).setTitle(R.string.group_add_members).setMultiChoiceItems(friends.map { it.name }.toTypedArray(), chosen) { _, i, c -> chosen[i] = c }
            .setPositiveButton(R.string.add) { _, _ -> task({ m.groupAdd(gid, friends.filterIndexed { i, _ -> chosen[i] }.map { it.id }) }, { build() }) }
            .setNegativeButton(R.string.cancel, null).show()
    }
}

/** Екран замка: код або відбиток пальця. Забутий код скидається головним паролем. */
class LockActivity : BaseActivity() {
    override val lockable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen(getString(R.string.app_name), back = false) {
            addView(ui.title(getString(R.string.locked_title)))
            val pin = ui.password(getString(R.string.pin_field)).apply {
                // Цифри коду диктор вимовляє лише в навушниках (так працює поле пароля в Android).
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
                typeface = android.graphics.Typeface.DEFAULT
            }
            addView(pin)
            addView(ui.showPassword(pin))
            addView(ui.button(getString(R.string.unlock)) {
                if (app.lock.check(pin.text.toString())) finish() else { pin.setText(""); say(getString(R.string.pin_wrong)); pin.error = getString(R.string.pin_wrong) }
            })
            if (app.lock.useFingerprint && android.os.Build.VERSION.SDK_INT >= 28) {
                addView(ui.space(8))
                addView(ui.button(getString(R.string.use_fingerprint), primary = false) { fingerprint() })
                app.main.postDelayed({ fingerprint() }, 400)
            }
            addView(ui.flatButton(getString(R.string.forgot_pin)) { forgot() })
            pin.requestFocus()
        }
    }

    private fun fingerprint() {
        if (android.os.Build.VERSION.SDK_INT < 28) return
        val bp = android.hardware.biometrics.BiometricPrompt.Builder(this).setTitle(getString(R.string.app_name)).setSubtitle(getString(R.string.locked_title))
            .setNegativeButton(getString(R.string.use_pin), mainExecutor) { _, _ -> }.build()
        bp.authenticate(android.os.CancellationSignal(), mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) { app.lock.unlock(); finish() }
        })
    }

    private fun forgot() {
        if (!m.hasMasterPassword) { info(getString(R.string.forgot_pin), getString(R.string.forgot_pin_no_password)); return }
        val e = ui.password(getString(R.string.password_field))
        AlertDialog.Builder(this).setTitle(R.string.forgot_pin).setView(ui.vertical(20).apply { addView(ui.text(getString(R.string.forgot_pin_explain))); addView(e); addView(ui.showPassword(e)) })
            .setPositiveButton(R.string.ok) { _, _ ->
                val pw = e.text.toString()
                task({ m.checkMasterPassword(pw) }, { ok -> if (ok) { app.lock.disable(); toast(getString(R.string.lock_reset)); finish() } else info(getString(R.string.error_title), getString(R.string.err_wrong_password)) })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { moveTaskToBack(true) }
}
