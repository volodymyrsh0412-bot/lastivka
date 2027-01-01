package ua.lastivka.app

import android.app.ProgressDialog
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONObject
import ua.lastivka.core.Backup
import ua.lastivka.core.crypto.Crypto
import java.io.File

/** Перший екран: картина, «Почати» і «Увійти через Google». */
class WelcomeActivity : BaseActivity() {
    override val lockable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (app.messengerReady && m.isRegistered) {
            startActivity(Intent(this, MainActivity::class.java).also { it.data = intent.data })
            finish(); return
        }
        val root = ui.vertical()
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.welcome_art); scaleType = ImageView.ScaleType.CENTER_CROP; adjustViewBounds = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.embroidery); scaleType = ImageView.ScaleType.FIT_XY; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(24)))
        val box = ui.vertical(20)
        box.addView(ui.title(getString(R.string.app_name), 30).apply { gravity = Gravity.CENTER })
        box.addView(ui.text(getString(R.string.welcome_text)).apply { gravity = Gravity.CENTER })
        box.addView(ui.space(8))
        box.addView(ui.button(getString(R.string.start)) { startActivity(Intent(this, NameActivity::class.java)) })
        box.addView(ui.space(10))
        box.addView(ui.button(getString(R.string.google_sign_in), primary = false) { GoogleAuth.start(this, "login") })
        box.addView(ui.flatButton(getString(R.string.have_account)) { startActivity(Intent(this, LoginActivity::class.java)) })
        // Зб. 10: додаємо ще один акаунт — можна передумати й повернутися до попереднього.
        if (app.readyMessengers().isNotEmpty()) box.addView(ui.flatButton(getString(R.string.account_add_cancel)) {
            val back = intent.getIntExtra("adding_from", app.readyMessengers().first().first)
            app.dropEmptySlot(back)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        root.addView(box)
        setContentView(root)
        intent.data?.let { Invites.remember(this, it.toString()) }
    }
}

/** «Почати»: людина пише або диктує своє ім'я, акаунт створюється сам. */
class NameActivity : BaseActivity() {
    override val lockable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val google = intent.getStringExtra("google_link")
        screen(getString(R.string.start)) {
            addView(ui.title(getString(R.string.name_title)))
            addView(ui.text(getString(R.string.name_hint_text)))
            val name = ui.input(getString(R.string.name_field)).apply { contentDescription = getString(R.string.name_field) }
            addView(name)
            addView(ui.space(12))
            addView(ui.button(getString(R.string.next)) {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = getString(R.string.name_empty); say(getString(R.string.name_empty)); return@button }
                hideKeyboard(name)
                @Suppress("DEPRECATION")
                val pd = ProgressDialog.show(this@NameActivity, null, getString(R.string.creating_account), true)
                task({
                    m.register(n, android.os.Build.MODEL ?: "Телефон")
                    if (google != null) GoogleAuth.link(this@NameActivity, google)
                }, {
                    pd.dismiss()
                    app.connect()
                    startActivity(Intent(this@NameActivity, PasswordActivity::class.java).putExtra("first", true))
                    finishAffinity()
                }, { pd.dismiss(); showError(it) })
            })
            name.requestFocus()
        }
    }
}

/** Головний пароль: потрібен для нового телефона і для копії. Один пароль на все. */
class PasswordActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val first = intent.getBooleanExtra("first", false)
        screen(getString(R.string.master_password), back = !first) {
            addView(ui.title(getString(if (m.hasMasterPassword) R.string.password_change else R.string.password_create)))
            addView(ui.text(getString(R.string.password_explain)))
            val p1 = ui.password(getString(R.string.password_field)).apply { contentDescription = getString(R.string.password_field) }
            val p2 = ui.password(getString(R.string.password_repeat)).apply { contentDescription = getString(R.string.password_repeat) }
            val hint = ui.input(getString(R.string.password_hint_field)).apply { contentDescription = getString(R.string.password_hint_field) }
            addView(p1); addView(ui.space(8)); addView(p2); addView(ui.showPassword(p1, p2)); addView(ui.space(8)); addView(hint)
            addView(ui.text(getString(R.string.password_hint_warn), 15, p.text2))
            addView(ui.text(getString(R.string.password_warning), 16, p.danger))
            addView(ui.text(getString(R.string.anti_scam), 15, p.text2))
            addView(ui.space(12))
            addView(ui.button(getString(R.string.save)) {
                val a = p1.text.toString(); val b = p2.text.toString()
                when {
                    a.length < 8 -> { p1.error = getString(R.string.password_short); say(getString(R.string.password_short)) }
                    a != b -> { p2.error = getString(R.string.password_mismatch); say(getString(R.string.password_mismatch)) }
                    hint.text.toString().isNotEmpty() && a.contains(hint.text.toString(), true) -> say(getString(R.string.password_hint_contains))
                    m.hasMasterPassword && oldPw == null && !first -> task({ m.tfaState() }, { st ->
                        if (!st.optBoolean("on")) { oldPw = Triple("", null, null); performSaveClick() }
                        else askOld { old -> secondConfirm(this@PasswordActivity, st) { t, c -> oldPw = Triple(old, t, c); performSaveClick() } }
                    }, { e -> showError(e) })
                    else -> {
                        if (oldPw?.first == "") oldPw = null
                        @Suppress("DEPRECATION")
                        val pd = ProgressDialog.show(this@PasswordActivity, null, getString(R.string.saving), true)
                        val hadPassword = m.hasMasterPassword
                        task({ savePassword(a, hint.text.toString()) }, {
                            pd.dismiss(); toast(getString(R.string.password_saved))
                            // Після зміни пароля пояснюємо про старі копії й пропонуємо нову.
                            if (hadPassword && !first) android.app.AlertDialog.Builder(this@PasswordActivity).setTitle(R.string.password_changed_title)
                                .setMessage(R.string.password_changed_text)
                                .setPositiveButton(R.string.backup_now_short) { _, _ -> startActivity(Intent(this@PasswordActivity, BackupActivity::class.java)); finish() }
                                .setNegativeButton(R.string.later) { _, _ -> finish() }.setCancelable(false).show()
                            else next(first)
                        }, { pd.dismiss(); oldPw = null; showError(it) })
                    }
                }
            }.also { saveBtn = it })
            if (first) addView(ui.flatButton(getString(R.string.later)) { next(true) })
        }
    }

    /** Зб. 10: з двофакторним входом зміна пароля — старий пароль і друге підтвердження (Google або код із пошти). */
    private fun savePassword(a: String, hint: String) {
        val old = oldPw
        if (old == null) m.setMasterPassword(a, hint) else m.setMasterPassword(a, hint, old.first, old.second, old.third)
        m.rememberPasswordCheck(a)
        PasswordGuard.remember(this, a)
    }
    private var oldPw: Triple<String, String?, String?>? = null
    private var saveBtn: android.view.View? = null
    private fun performSaveClick() { saveBtn?.performClick() }
    private fun askOld(done: (String) -> Unit) {
        val box = ui.vertical(20)
        val e = ui.password(getString(R.string.password_old_field)).apply { contentDescription = getString(R.string.password_old_field) }
        box.addView(e); box.addView(ui.showPassword(e))
        android.app.AlertDialog.Builder(this).setTitle(R.string.password_old_field).setView(box)
            .setPositiveButton(R.string.continue_) { _, _ -> if (e.text.isNotEmpty()) done(e.text.toString()) }.setNegativeButton(R.string.cancel, null).show()
        e.requestFocus()
    }

    private fun next(first: Boolean) {
        if (first) {
            startActivity(Intent(this, MainActivity::class.java).putExtra("check_invite", true))
        }
        finish()
    }
}

/** Новий телефон: ім'я в Ластівці (або Google) і головний пароль. Потім копія. */
class LoginActivity : BaseActivity() {
    override val lockable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val googleTicket = intent.getStringExtra("google_ticket")
        screen(getString(R.string.login_title)) {
            addView(ui.text(getString(R.string.login_explain)))
            val handle = ui.input(getString(R.string.login_handle)).apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; typeface = android.graphics.Typeface.DEFAULT }
            if (googleTicket == null) addView(handle)
            val hintText = ui.text("", 16, p.text2)
            addView(hintText)
            if (googleTicket == null) addView(ui.flatButton(getString(R.string.show_hint)) {
                task({ m.loginInfo(handle.text.toString().trim()) }, { r ->
                    val h = r.optString("hint")
                    hintText.text = if (h.isEmpty()) getString(R.string.no_hint) else getString(R.string.hint_is, h)
                    say(hintText.text.toString())
                })
            })
            val pass = ui.password(getString(R.string.password_field)).apply { contentDescription = getString(R.string.password_field) }
            addView(pass)
            addView(ui.showPassword(pass))
            addView(ui.text(getString(R.string.login_warning), 15, p.text2))
            addView(ui.text(getString(R.string.anti_scam), 15, p.danger))
            addView(ui.space(12))
            addView(ui.button(getString(R.string.sign_in)) {
                hideKeyboard(pass)
                @Suppress("DEPRECATION")
                val pd = ProgressDialog.show(this@LoginActivity, null, getString(R.string.signing_in), true)
                val pw = pass.text.toString()
                task({ m.login(if (googleTicket == null) handle.text.toString().trim().lowercase().removePrefix("@") else null, googleTicket, pw, android.os.Build.MODEL ?: "Телефон", intent.getStringExtra("google_user")) }, {
                    pd.dismiss()
                    PasswordGuard.remember(this@LoginActivity, pw)
                    // Зб. 10: з двофакторним входом новий телефон спершу чекає підтвердження.
                    if (m.loginWaiting) startActivity(Intent(this@LoginActivity, WaitLoginActivity::class.java).putExtra("password", pw))
                    else startActivity(Intent(this@LoginActivity, RestoreActivity::class.java).putExtra("password", pw).putExtra("show_devices", true))
                    finishAffinity()
                }, { pd.dismiss(); showError(it) })
            })
            // Зб. 10, пункт 8: «Забув пароль» — через Google або код із пошти і «Так, це я» на старому телефоні.
            if (googleTicket == null) addView(ui.flatButton(getString(R.string.forgot_password)) {
                val h = handle.text.toString().trim().lowercase().removePrefix("@")
                if (h.isEmpty()) { handle.error = getString(R.string.forgot_need_handle); say(getString(R.string.forgot_need_handle)); return@flatButton }
                confirm(getString(R.string.forgot_password), getString(R.string.forgot_explain), getString(R.string.continue_)) {
                    task({ m.resetStart(h, android.os.Build.MODEL ?: "Телефон") }, {
                        startActivity(Intent(this@LoginActivity, WaitLoginActivity::class.java)); finishAffinity()
                    }, { e -> if (e is ua.lastivka.core.net.ApiException && e.code == "no_second_factor") info(getString(R.string.forgot_password), getString(R.string.forgot_no_factor)) else showError(e) })
                }
            })
        }
    }
}

/** Після входу на новому телефоні: повернути листування з копії. */
class RestoreActivity : BaseActivity() {
    private var password = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        password = intent.getStringExtra("password") ?: ""
        screen(getString(R.string.restore_title), back = false) {
            addView(ui.text(getString(R.string.restore_explain)))
            addView(ui.button(getString(R.string.restore_from_file)) {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
            })
            addView(ui.space(8))
            addView(ui.button(getString(R.string.restore_from_drive), primary = false) {
                if (!GoogleAuth.connected(this@RestoreActivity)) { GoogleAuth.start(this@RestoreActivity, "drive_restore"); return@button }
                restoreFromDrive()
            })
            addView(ui.space(8))
            addView(ui.flatButton(getString(R.string.restore_none), p.danger) {
                confirm(getString(R.string.restore_none), getString(R.string.restore_none_warning), getString(R.string.continue_)) {
                    task({ m.startFreshKeys() }, { goMain() })
                }
            })
        }
    }

    override fun onResume() {
        super.onResume()
        if (intent.getBooleanExtra("drive_ready", false)) { intent.removeExtra("drive_ready"); restoreFromDrive() }
    }

    private fun restoreFromDrive() {
        @Suppress("DEPRECATION")
        val pd = ProgressDialog.show(this, null, getString(R.string.downloading_backup), true)
        task({ BackupScheduler.downloadLatestFromDrive(this) }, { f -> pd.dismiss(); if (f == null) info(getString(R.string.restore_title), getString(R.string.no_drive_backup)) else restoreFile(f) },
            { pd.dismiss(); showError(it) })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        val tmp = File(cacheDir, "restore.zip")
        contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        restoreFile(tmp)
    }

    private fun restoreFile(f: File) {
        @Suppress("DEPRECATION")
        val pd = ProgressDialog.show(this, null, getString(R.string.restoring), true)
        task({
            val opened = Backup.open(f, password) ?: throw IllegalStateException(getString(R.string.backup_wrong_password))
            if (opened.userId != m.userId) throw IllegalStateException(getString(R.string.backup_other_account))
            val token = m.store.get("token"); val dev = m.store.get("device_id"); val pc = m.store.get("password_check")
            app.adoptPickleKey(opened.pickleKey)
            val mm = app.messenger
            mm.store.put("token", token); mm.store.put("device_id", dev); mm.store.put("password_check", pc)
            mm.api.token = token
            Backup.restore(mm, opened)
            mm.ensureKeys(replace = true)
            mm.refreshContacts()
        }, { pd.dismiss(); toast(getString(R.string.restored)); goMain() }, { pd.dismiss(); info(getString(R.string.error_title), it.message ?: errorText(it)) })
    }

    private fun goMain() {
        app.connect(); startActivity(Intent(this, MainActivity::class.java))
        // Зб. 10: після входу одразу «Мої пристрої».
        if (intent.getBooleanExtra("show_devices", false)) startActivity(Intent(this, DevicesActivity::class.java).putExtra("after_login", true))
        finish()
    }
}

/** Запрошення: посилання з повідомлення або скопійоване перед встановленням. */
object Invites {
    // 12: /k# і lastivka://room# — запрошення в кімнату «Вітальні».
    private val re = Regex("""(?:/(i|g|k)/?#|lastivka://(invite|group|room)#)([A-Za-z0-9_-]{16,64})""")

    fun parse(text: String): Pair<String, String>? {
        val mt = re.find(text) ?: return null
        val kind = when { mt.groupValues[1] == "g" || mt.groupValues[2] == "group" -> "group"; mt.groupValues[1] == "k" || mt.groupValues[2] == "room" -> "room"; else -> "friend" }
        return kind to mt.groupValues[3]
    }

    fun remember(a: android.app.Activity, text: String) {
        parse(text)?.let { a.getSharedPreferences("invite", 0).edit().putString("pending", it.second).apply() }
    }

    fun pending(a: android.app.Activity): String? {
        a.getSharedPreferences("invite", 0).getString("pending", null)?.let { return it }
        val cm = a.getSystemService(ClipboardManager::class.java)!!
        val clip = try { cm.primaryClip?.getItemAt(0)?.coerceToText(a)?.toString() } catch (e: Exception) { null } ?: return null
        return parse(clip)?.second
    }

    fun clear(a: android.app.Activity) { a.getSharedPreferences("invite", 0).edit().remove("pending").apply() }
}

/** Вхід через Google. Таємний ключ проєкту Google лежить лише на сервері. */
object GoogleAuth {
    fun start(a: android.app.Activity, purpose: String) = GoogleCheck.thenOpen(a) { open(a, purpose) }

    /** Доповнення 1 до 12: браузер відкривається лише тоді, коли на сервері є ключ Google. */
    private fun open(a: android.app.Activity, purpose: String) {
        val state = Crypto.b64url(Crypto.random(12))
        a.getSharedPreferences("google", 0).edit().putString("state", state).putString("purpose", purpose).apply()
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${BuildInfo.SERVER}/v1/google/start?state=$state"))) }
        catch (e: Exception) { a.info(a.getString(R.string.error_title), a.getString(R.string.no_browser)) }
    }

    fun connected(a: android.content.Context): Boolean = a.app.vault.get("google_refresh") != null

    fun link(a: android.content.Context, ticket: String) { a.app.messenger.linkGoogle(ticket) }

    fun saveTokens(a: android.content.Context, r: JSONObject) {
        if (r.optString("refresh_token").isNotEmpty() && r.optString("refresh_token") != "null") a.app.vault.set("google_refresh", r.getString("refresh_token").toByteArray())
        a.app.vault.set("google_access", (r.optString("access_token") + "|" + (System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000)).toByteArray())
        a.getSharedPreferences("google", 0).edit().putString("email", r.optString("email")).apply()
    }

    /** Діючий токен доступу до Диска (оновлюється через сервер). */
    fun accessToken(a: android.content.Context): String {
        val cur = a.app.vault.get("google_access")?.let { String(it) }
        if (cur != null) {
            val (t, exp) = cur.split("|").let { it[0] to it.getOrElse(1) { "0" }.toLong() }
            if (exp > System.currentTimeMillis() + 60_000) return t
        }
        val refresh = a.app.vault.get("google_refresh")?.let { String(it) } ?: throw java.io.IOException("google_not_connected")
        val r = ua.lastivka.core.net.Api(BuildInfo.SERVER).post("/v1/google/refresh", JSONObject().put("refresh_token", refresh))
        a.app.vault.set("google_access", (r.getString("access_token") + "|" + (System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000)).toByteArray())
        return r.getString("access_token")
    }

    fun disconnect(a: android.content.Context) { a.app.vault.remove("google_refresh"); a.app.vault.remove("google_access") }
}

/** Повернення з браузера після входу в Google (lastivka://google?ticket=...). */
class GoogleReturnActivity : BaseActivity() {
    override val lockable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        val prefs = getSharedPreferences("google", 0)
        if (uri == null || uri.getQueryParameter("state") != prefs.getString("state", "?")) { finish(); return }
        val purpose = prefs.getString("purpose", "login")
        setContentView(ui.vertical(24).apply { addView(ui.text(getString(R.string.google_wait))) })
        task({ ua.lastivka.core.net.Api(BuildInfo.SERVER).post("/v1/google/redeem", JSONObject().put("ticket", uri.getQueryParameter("ticket"))) }, { r ->
            GoogleAuth.saveTokens(this, r)
            when (purpose) {
                "login" -> if (r.optString("existing_user").let { it.isNotEmpty() && it != "null" }) {
                    // Зб. 10: один Google — кілька своїх акаунтів: питаємо, до якого входити.
                    val users = r.optJSONArray("existing_users")
                    if (users != null && users.length() > 1) {
                        val list = (0 until users.length()).map { users.getJSONObject(it) }
                        choose(getString(R.string.google_which_account), list.map { it.optString("name").ifEmpty { it.optString("id") } }) { i ->
                            m.store.put("pending_google_user", list[i].getString("id"))
                            startActivity(Intent(this, LoginActivity::class.java).putExtra("google_ticket", r.getString("login_ticket")).putExtra("google_user", list[i].getString("id")))
                            finish()
                        }
                        return@task
                    }
                    m.store.put("pending_google_user", r.getString("existing_user"))
                    startActivity(Intent(this, LoginActivity::class.java).putExtra("google_ticket", r.getString("login_ticket")))
                } else {
                    startActivity(Intent(this, NameActivity::class.java).putExtra("google_link", r.getString("link_ticket")))
                }
                // Зб. 11, пункт 4: з двофакторним входом Google міняється лише з паролем і другим підтвердженням.
                "link" -> { startActivity(Intent(this, LinkGoogleActivity::class.java).putExtra("ticket", r.getString("link_ticket"))); finish(); return@task }
                // Зб. 10: друге підтвердження і підтвердження входу на новому телефоні через Google.
                "second" -> SecondTicket.deliver(r.getString("link_ticket"))
                "wait_login" -> { WaitGoogle.pending = r.getString("link_ticket"); startActivity(Intent(this, WaitLoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
                "drive_restore" -> startActivity(Intent(this, RestoreActivity::class.java).putExtra("drive_ready", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                else -> toast(getString(R.string.google_linked))
            }
            finish()
        }, { showError(it); finish() })
    }
}
