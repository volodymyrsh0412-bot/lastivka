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
        screen(getString(R.string.new_group)) {
            val name = ui.input(getString(R.string.group_name)).apply { contentDescription = getString(R.string.group_name) }
            addView(name)
            addView(ui.text(getString(R.string.group_members_pick), 18))
            for (c in m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }) addView(ui.check(c.name, false) { if (it) chosen.add(c.id) else chosen.remove(c.id) })
            addView(ui.button(getString(R.string.create_group)) {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = getString(R.string.group_name_empty); say(getString(R.string.group_name_empty)); return@button }
                task({ m.createGroup(n, chosen.toList()) }, { g -> startActivity(Intent(this@GroupCreateActivity, ChatActivity::class.java).putExtra("chat", g.id)); finish() })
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

    private fun build() {
        val g = m.store.group(gid) ?: return
        body.removeAllViews()
        val admin = g.isAdmin(m.userId)
        body.addView(ui.title(g.name))
        if (g.about.isNotEmpty()) body.addView(ui.text(g.about))
        if (g.left) { body.addView(ui.text(getString(R.string.group_left_status), 16, p.danger)); return }
        if (admin) {
            body.addView(ui.row(getString(R.string.group_rename), "") { rename(g.name, g.about) })
            body.addView(ui.check(getString(R.string.only_admins_write_option), g.onlyAdminsWrite) { v -> task({ m.groupUpdate(gid, JSONObject().put("only_admins_write", v)) }, { build() }) })
            body.addView(ui.row(getString(R.string.group_invite_link), getString(if (g.inviteCode.isNotEmpty()) R.string.link_active else R.string.link_none)) { inviteLink(g.inviteCode) })
            body.addView(ui.row(getString(R.string.group_add_members), "") { addMembers() })
        }
        body.addView(ui.title(resources.getQuantityString(R.plurals.members, g.members.size, g.members.size), 20))
        for (mem in g.members.sortedWith(compareBy({ if (it.role == "owner") 0 else if (it.role == "admin") 1 else 2 }, { it.name.lowercase() }))) {
            val role = when (mem.role) { "owner" -> getString(R.string.role_owner); "admin" -> getString(R.string.role_admin); else -> "" }
            val me = mem.id == m.userId
            body.addView(ui.row(if (me) getString(R.string.you) else mem.name, role) {
                if (me) return@row
                val acts = mutableListOf<Pair<String, () -> Unit>>(getString(R.string.write) to { m.ensureDirectChat(mem.id); startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", mem.id)) })
                if (g.role(m.userId) == "owner" && mem.role != "owner") acts.add(getString(if (mem.role == "admin") R.string.remove_admin else R.string.make_admin) to { task({ m.groupSetRole(gid, mem.id, mem.role != "admin") }, { build() }) })
                if (admin && mem.role == "member" || g.role(m.userId) == "owner" && mem.role != "owner") acts.add(getString(R.string.remove_from_group) to {
                    confirm(getString(R.string.remove_from_group), getString(R.string.remove_from_group_q, mem.name), getString(R.string.remove)) { task({ m.groupRemove(gid, mem.id) }, { build() }) }
                })
                choose(mem.name, acts.map { it.first }) { acts[it].second() }
            })
        }
        body.addView(ui.space(16))
        body.addView(ui.button(getString(R.string.leave_group), danger = true) {
            confirm(getString(R.string.leave_group), getString(R.string.leave_group_q, g.name), getString(R.string.leave)) { task({ m.groupLeave(gid) }, { finish() }) }
        })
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
