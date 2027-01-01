package ua.lastivka.app

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import org.json.JSONObject

/**
 * Зб. 10, пункт 8: двофакторний вхід. Від початку вимкнено; вхід без пошти й Google для інших лишається.
 * Увімкнути можна, коли є головний пароль і підключено Google або підтверджено пошту.
 */
class TfaActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.tfa_title)) {} }
    override fun onResume() { super.onResume(); load() }

    private fun load() {
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.loading), 17))
        task({ m.tfaState() }, { s -> show(s) }, { e ->
            body.removeAllViews(); body.addView(ui.text(errorText(e), 17)); body.addView(ui.button(getString(R.string.try_again)) { load() })
        })
    }

    private fun show(s: JSONObject) {
        body.removeAllViews()
        val on = s.optBoolean("on"); val young = s.optBoolean("young")
        body.addView(ui.text(getString(R.string.tfa_explain)))
        body.addView(ui.space(8))
        body.addView(ui.check(getString(R.string.tfa_switch), on) { v ->
            when {
                v && !s.optBoolean("has_password") -> { info(getString(R.string.tfa_title), getString(R.string.tfa_need_password)); load() }
                v && !s.optBoolean("google") && !s.optBoolean("email") -> { info(getString(R.string.tfa_title), getString(if (s.optBoolean("email_on")) R.string.tfa_need_factor else R.string.tfa_need_google)); load() }
                v -> askPassword { pw -> task({ m.setTfa(true, pw) }, { toast(getString(R.string.tfa_turned_on)); load() }, { showError(it); load() }) }
                young -> { info(getString(R.string.tfa_title), getString(R.string.tfa_young)); load() }
                else -> askPassword { pw -> secondConfirm(this, s) { ticket, code -> task({ m.setTfa(false, pw, ticket, code) }, { toast(getString(R.string.tfa_turned_off)); load() }, { showError(it); load() }) } }
            }
        })
        val google = s.optBoolean("google")
        body.addView(ui.row(getString(R.string.tfa_google), getString(if (google) R.string.tfa_connected else R.string.tfa_not_connected)) {
            if (on && young) { info(getString(R.string.tfa_title), getString(R.string.tfa_young)); return@row }
            GoogleAuth.start(this, "link")
        })
        // Пошта — лише коли на сервері налаштовано службу листів.
        if (s.optBoolean("email_on")) {
            val email = s.optBoolean("email")
            body.addView(ui.row(getString(R.string.tfa_email), getString(if (email) R.string.tfa_email_confirmed else R.string.tfa_not_connected)) {
                if (on && young) { info(getString(R.string.tfa_title), getString(R.string.tfa_young)); return@row }
                setEmail(s)
            })
        }
        body.addView(ui.row(getString(R.string.my_devices), getString(R.string.my_devices_sub)) { startActivity(Intent(this, DevicesActivity::class.java)) })
        if (on && young) body.addView(ui.text(getString(R.string.tfa_young), 15, p.text2))
        body.addView(ui.space(8))
        body.addView(ui.text(getString(R.string.anti_scam), 15, p.danger))
    }

    private fun askPassword(done: (String) -> Unit) {
        val box = ui.vertical(20)
        val e = ui.password(getString(R.string.password_field)).apply { contentDescription = getString(R.string.password_field) }
        box.addView(e); box.addView(ui.showPassword(e)); box.addView(ui.text(getString(R.string.anti_scam), 14, p.text2))
        AlertDialog.Builder(this).setTitle(R.string.master_password).setView(box)
            .setPositiveButton(R.string.continue_) { _, _ -> val pw = e.text.toString(); if (pw.isNotEmpty()) done(pw) }
            .setNegativeButton(R.string.cancel) { _, _ -> load() }.show()
        e.requestFocus()
    }

    private fun setEmail(s: JSONObject) {
        askLine(getString(R.string.tfa_email), getString(R.string.email_field), getString(R.string.continue_)) { email ->
            if (email.isEmpty()) return@askLine
            askPassword { pw ->
                val go = { ticket: String?, code: String? ->
                    task({ m.emailStart(email, pw, "set", ticket, code) }, {
                        askLine(getString(R.string.email_code_title), getString(R.string.email_code_field), getString(R.string.confirm_)) { c ->
                            task({ m.emailVerify(c) }, { toast(getString(R.string.email_confirmed)); load() })
                        }
                    })
                }
                if (s.optBoolean("on") && s.optBoolean("email")) secondConfirm(this, s) { t, c -> go(t, c) } else go(null, null)
            }
        }
    }
}

/**
 * Друге підтвердження для важливих змін: вхід через Google або код із пошти.
 * Google повертається в програму окремим екраном; квиток лишається в налаштуваннях і забирається тут.
 */
fun secondConfirm(a: BaseActivity, s: JSONObject, done: (ticket: String?, code: String?) -> Unit) {
    val opts = ArrayList<Pair<String, () -> Unit>>()
    if (s.optBoolean("google")) opts.add(a.getString(R.string.second_google) to {
        SecondTicket.waiting = done
        GoogleAuth.start(a, "second")
    })
    if (s.optBoolean("email") && s.optBoolean("email_on")) opts.add(a.getString(R.string.second_email) to {
        a.askLine(a.getString(R.string.tfa_email), a.getString(R.string.email_field), a.getString(R.string.continue_)) { email ->
            a.task({ a.m.emailStart(email, purpose = "second") }, {
                a.askLine(a.getString(R.string.email_code_title), a.getString(R.string.email_code_field), a.getString(R.string.confirm_)) { c -> done(null, c) }
            })
        }
    })
    if (opts.isEmpty()) { a.info(a.getString(R.string.tfa_title), a.getString(R.string.second_none)); return }
    a.choose(a.getString(R.string.second_title), opts.map { it.first }) { opts[it].second() }
}

/** Квиток Google для другого підтвердження: його приносить GoogleReturnActivity. */
object SecondTicket {
    var waiting: ((String?, String?) -> Unit)? = null
    fun deliver(ticket: String) { val w = waiting; waiting = null; w?.invoke(ticket, null) }
}

/**
 * Зб. 10, пункт 8: новий телефон чекає підтвердження входу. До того він нічого не отримує, не пише, не дзвонить
 * і не бачить друзів, а старий телефон працює далі. Способи: «Так, це я» на старому телефоні, Google, код із пошти.
 * Якщо нічого з цього немає, вхід відкриється через 24 години.
 */
class WaitLoginActivity : BaseActivity() {
    override val lockable = false
    private lateinit var body: LinearLayout
    private var password = ""
    private val poll = object : Runnable { override fun run() { check(quiet = true); body.postDelayed(this, 10_000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        password = intent.getStringExtra("password") ?: ""
        body = screen(getString(R.string.wait_title), back = false) {}
        check(quiet = false)
    }

    override fun onResume() { super.onResume(); body.postDelayed(poll, 10_000); WaitGoogle.pending?.let { WaitGoogle.pending = null; useGoogle(it) } }
    override fun onPause() { super.onPause(); body.removeCallbacks(poll) }

    private fun check(quiet: Boolean) {
        task({ m.loginStatus() }, { s -> if (s.optString("role") == "active") done() else if (s.optString("role") == "gone") gone() else show(s, quiet) }, { if (!quiet) showError(it) })
    }

    private var shown = ""
    private fun show(s: JSONObject, quiet: Boolean) {
        val key = s.toString()
        if (quiet && key == shown) return
        shown = key
        body.removeAllViews()
        val reset = s.optString("conf").startsWith("reset")
        val until = s.optLong("restricted_until")
        body.addView(ui.text(getString(if (reset) R.string.wait_reset_explain else R.string.wait_explain)))
        body.addView(ui.space(8))
        if (until > 0) body.addView(ui.text(getString(R.string.wait_until, android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(until)), android.text.format.DateFormat.getDateFormat(this).format(java.util.Date(until))), 16, p.text2))
        if (s.optString("conf") == "reset1") body.addView(ui.text(getString(R.string.wait_reset_phone), 16))
        else {
            if (!reset) body.addView(ui.text(getString(R.string.wait_old_phone), 16))
            if (s.optBoolean("google")) body.addView(ui.button(getString(R.string.second_google)) { WaitGoogle.active = true; GoogleAuth.start(this, "wait_login") })
            if (s.optBoolean("email") && s.optBoolean("email_on")) body.addView(ui.button(getString(R.string.second_email), primary = false) { emailCode() })
            if (reset && !s.optBoolean("google") && !(s.optBoolean("email") && s.optBoolean("email_on"))) body.addView(ui.text(getString(R.string.wait_reset_none), 16, p.danger))
        }
        body.addView(ui.space(8))
        body.addView(ui.flatButton(getString(R.string.wait_check)) { check(quiet = false) })
        body.addView(ui.flatButton(getString(R.string.wait_cancel), p.danger) {
            confirm(getString(R.string.wait_cancel), getString(R.string.wait_cancel_q), getString(R.string.wait_cancel)) {
                task({ try { m.logoutHere() } catch (e: Exception) { }; app.resetAll() }, { startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)) })
            }
        })
        body.addView(ui.space(8))
        body.addView(ui.text(getString(R.string.anti_scam), 15, p.text2))
        if (!quiet) say(getString(R.string.wait_title))
    }

    private fun emailCode() {
        askLine(getString(R.string.tfa_email), getString(R.string.email_field), getString(R.string.continue_)) { email ->
            if (email.isEmpty()) return@askLine
            task({ m.loginEmailStart(email) }, {
                askLine(getString(R.string.email_code_title), getString(R.string.email_code_sent_any), getString(R.string.confirm_)) { c ->
                    task({ m.loginEmailVerify(c) }, { r -> if (r.optBoolean("confirmed")) done() else check(quiet = false) })
                }
            })
        }
    }

    private fun useGoogle(ticket: String) {
        task({ m.loginGoogle(ticket) }, { r -> if (r.optBoolean("confirmed")) done() else check(quiet = false) })
    }

    private fun gone() {
        info(getString(R.string.wait_title), getString(R.string.wait_rejected))
        task({ app.resetAll() }, { startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)) })
    }

    private var finished = false
    private fun done() {
        if (finished) return
        finished = true
        body.removeCallbacks(poll)
        toast(getString(R.string.wait_confirmed))
        if (m.mustSetPassword) {
            // «Забув пароль»: новий пароль, нові ключі; стару копію без старого пароля відкрити не можна.
            startActivity(Intent(this, NewPasswordAfterResetActivity::class.java))
        } else {
            startActivity(Intent(this, RestoreActivity::class.java).putExtra("password", password).putExtra("show_devices", true))
        }
        finishAffinity()
    }
}

object WaitGoogle { var active = false; var pending: String? = null }

/** Після «Забув пароль»: новий пароль і нові ключі. Чесно кажемо, що стара копія без старого пароля не відкриється. */
class NewPasswordAfterResetActivity : BaseActivity() {
    override val lockable = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen(getString(R.string.reset_new_title), back = false) {
            addView(ui.text(getString(R.string.reset_new_explain)))
            addView(ui.text(getString(R.string.reset_old_backup), 16, p.danger))
            val p1 = ui.password(getString(R.string.password_field)).apply { contentDescription = getString(R.string.password_field) }
            val p2 = ui.password(getString(R.string.password_repeat)).apply { contentDescription = getString(R.string.password_repeat) }
            addView(p1); addView(ui.space(8)); addView(p2); addView(ui.showPassword(p1, p2))
            addView(ui.text(getString(R.string.anti_scam), 15, p.text2))
            addView(ui.button(getString(R.string.save)) {
                val a = p1.text.toString(); val b = p2.text.toString()
                when {
                    a.length < 8 -> { p1.error = getString(R.string.password_short); say(getString(R.string.password_short)) }
                    a != b -> { p2.error = getString(R.string.password_mismatch); say(getString(R.string.password_mismatch)) }
                    else -> {
                        @Suppress("DEPRECATION")
                        val pd = ProgressDialog.show(this@NewPasswordAfterResetActivity, null, getString(R.string.saving), true)
                        task({ m.setMasterPassword(a, ""); m.rememberPasswordCheck(a); m.startFreshKeys() }, {
                            pd.dismiss(); app.connect()
                            startActivity(Intent(this@NewPasswordAfterResetActivity, MainActivity::class.java))
                            startActivity(Intent(this@NewPasswordAfterResetActivity, DevicesActivity::class.java).putExtra("after_login", true))
                            finish()
                        }, { pd.dismiss(); showError(it) })
                    }
                }
            })
        }
    }
}

/** Один раз запропонувати двофакторний вхід (після того, як є головний пароль). */
fun offerTfaOnce(a: BaseActivity) {
    val m = a.m
    if (!m.hasMasterPassword || m.settingBool("tfa_offered", false) || m.loginUnconfirmed) return
    m.setSetting("tfa_offered", true)
    AlertDialog.Builder(a).setTitle(R.string.tfa_offer_title).setMessage(R.string.tfa_offer_text)
        .setPositiveButton(R.string.tfa_offer_yes) { _, _ -> a.startActivity(Intent(a, TfaActivity::class.java)) }
        .setNegativeButton(R.string.later, null).show()
}

/**
 * Зб. 10, пункт 9: попередження, якщо людина надсилає в чат свій головний пароль або код входу.
 * Перевірка лише на телефоні: відбиток пароля — HMAC ключем, який не виходить зі сховища ключів Android.
 */
object PasswordGuard {
    private const val ALIAS = "lastivka_pw_guard"

    private fun mac(text: String): String? = try {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = (ks.getEntry(ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.secretKey ?: run {
            val g = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            g.init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_SIGN).build())
            g.generateKey()
        }
        val m = javax.crypto.Mac.getInstance("HmacSHA256"); m.init(key)
        android.util.Base64.encodeToString(m.doFinal(text.toByteArray()), android.util.Base64.NO_WRAP)
    } catch (e: Exception) { null }

    fun remember(a: android.content.Context, password: String) {
        val v = mac(password) ?: return
        a.app.messenger.store.put("pw_guard", v)
    }

    fun isPassword(a: android.content.Context, text: String): Boolean {
        val stored = a.app.messenger.store.get("pw_guard") ?: return false
        val cands = (listOf(text.trim()) + text.lines().map { it.trim() } + text.split(Regex("\\s+"))).filter { it.length in 8..128 }.distinct().take(40)
        return cands.any { mac(it) == stored }
    }

    /** Схоже на код входу: шість цифр, а тексту навколо мало. */
    fun isCode(text: String): Boolean = text.length <= 40 && Regex("(^|\\D)\\d{6}(\\D|$)").containsMatchIn(text) && text.count { it.isLetter() } <= 20
}

/** Зб. 10, пункт 9: «Мене зламали» — вийти на всіх інших пристроях, новий пароль, перевірити Google і пошту. */
class HackedActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen(getString(R.string.hacked_title)) {
            addView(ui.text(getString(R.string.hacked_explain)))
            addView(ui.space(8))
            addView(ui.button(getString(R.string.hacked_step1)) {
                confirm(getString(R.string.logout_others), getString(R.string.logout_others_q), getString(R.string.logout_others)) {
                    task({ m.logoutOthers() }, { toast(getString(R.string.logout_others_done)); say(getString(R.string.logout_others_done)) })
                }
            })
            addView(ui.space(8))
            addView(ui.button(getString(R.string.hacked_step2), primary = false) { startActivity(Intent(this@HackedActivity, PasswordActivity::class.java)) })
            addView(ui.space(8))
            addView(ui.button(getString(R.string.hacked_step3), primary = false) { startActivity(Intent(this@HackedActivity, TfaActivity::class.java)) })
            addView(ui.space(8))
            addView(ui.text(getString(R.string.hacked_young), 15, p.text2))
            addView(ui.text(getString(R.string.anti_scam), 15, p.danger))
        }
    }
}


/** Спитати головний пароль (поле з «Показати пароль» і попередженням про шахраїв). */
fun askPasswordDialog(a: BaseActivity, done: (String) -> Unit, cancel: () -> Unit = {}) {
    val box = a.ui.vertical(20)
    val e = a.ui.password(a.getString(R.string.password_field)).apply { contentDescription = a.getString(R.string.password_field) }
    box.addView(e); box.addView(a.ui.showPassword(e)); box.addView(a.ui.text(a.getString(R.string.anti_scam), 14, a.p.text2))
    AlertDialog.Builder(a).setTitle(R.string.master_password).setView(box)
        .setPositiveButton(R.string.continue_) { _, _ -> val pw = e.text.toString(); if (pw.isNotEmpty()) done(pw) else cancel() }
        .setNegativeButton(R.string.cancel) { _, _ -> cancel() }.setOnCancelListener { cancel() }.show()
    e.requestFocus()
}

/**
 * Зб. 11, пункт 4: якщо ввімкнено двофакторний вхід — пароль і друге підтвердження, інакше одразу [go].
 * [go] отримує пароль і друге підтвердження (або null, коли двофакторний вхід вимкнено).
 */
fun guardedAction(a: BaseActivity, go: (password: String?, ticket: String?, code: String?) -> Unit, cancel: () -> Unit = {}) {
    a.task({ a.m.tfaState() }, { s ->
        if (!s.optBoolean("on")) { go(null, null, null); return@task }
        askPasswordDialog(a, { pw ->
            if (!s.optBoolean("google") && !s.optBoolean("email")) go(pw, null, null)
            else secondConfirm(a, s) { t, c -> go(pw, t, c) }
        }, cancel)
    }, { e -> a.showError(e); cancel() })
}

/** Підключити або замінити Google: квиток нового Google уже є, з двофакторним входом просимо пароль і друге підтвердження. */
class LinkGoogleActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ticket = intent.getStringExtra("ticket") ?: run { finish(); return }
        screen(getString(R.string.google_connect)) { addView(ui.text(getString(R.string.google_linking), 17)) }
        guardedAction(this, { pw, t, c ->
            task({ m.linkGoogle(ticket, pw, t, c) }, { toast(getString(R.string.google_linked)); finish() }, { e -> showError(e); window.decorView.postDelayed({ finish() }, 2500) })
        }, { finish() })
    }
}
