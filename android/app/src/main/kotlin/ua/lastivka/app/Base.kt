package ua.lastivka.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ua.lastivka.core.Messenger
import ua.lastivka.core.net.ApiException
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Спільне для всіх екранів: тема, замок, фонові дії, зрозумілі помилки. */
abstract class BaseActivity : Activity() {
    lateinit var ui: Ui
    val p: Palette get() = ui.p
    val m: Messenger get() = app.messenger
    /** Чат, куди надіслати місце, коли людина дасть дозвіл. */
    var pendingLocationChat: String? = null
    open val needsAccount = true
    open val lockable = true

    // Мова вікна: через applyOverrideConfiguration — так вона тримається й тоді, коли система згодом
    // оновлює налаштування вікна (з createConfigurationContext англійська телефона поверталася).
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        Lang.override(newBase)?.let { applyOverrideConfiguration(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val theme = if (app.messengerReady) m.setting("theme", "system") else "system"
        val scene = if (app.messengerReady) m.setting("scene", "") else ""
        val dark = ua.lastivka.core.Scenes.dark(scene, when (theme) { "dark" -> true; "light" -> false; else -> isSystemDark(this) })
        setTheme(if (dark) R.style.Lastivka_Dark else R.style.Lastivka)
        super.onCreate(savedInstanceState)
        val accent = if (app.messengerReady) m.setting("accent", "blue") else "blue"
        ui = Ui(this, Palette(dark, accent, scene))
        look = lookNow()
        window.decorView.setBackgroundColor(ui.p.bg)
        if (android.os.Build.VERSION.SDK_INT >= 35) keepInsideBars(dark)
    }

    /** Від Android 15 вікно займає весь екран. Відступаємо від рядка стану, нижньої смуги й клавіатури. */
    @android.annotation.TargetApi(35)
    private fun keepInsideBars(dark: Boolean) {
        findViewById<View>(android.R.id.content)?.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsets.CONSUMED
        }
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
    }

    companion object { /** Рядок, на який повернути фокус диктора після перебудови екрана. */ var focusAfterRecreate: String? = null }

    /** 11.7: вигляд, з яким побудовано цей екран. Змінили тему в налаштуваннях — екрани позаду перебудуються, коли до них повернуться. */
    private var look = ""
    private fun lookNow() = if (app.messengerReady) m.setting("theme", "system") + "/" + m.setting("accent", "blue") + "/" + m.setting("scene", "") + "/" + m.settingBool("pattern", true) else ""

    /** Назва рядка, з якого людина пішла на інший екран: після повернення фокус диктора стає на нього ж. */
    var lastTapKey: String? = null

    override fun onPostResume() {
        super.onPostResume()
        val key = lastTapKey ?: focusAfterRecreate ?: return
        lastTapKey = null; focusAfterRecreate = null
        window.decorView.postDelayed({
            val v = window.decorView.findViewWithTag<View>("row:$key") ?: return@postDelayed
            v.requestFocus()
            v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }, 350)
    }

    override fun onResume() {
        super.onResume()
        if (this !is CallActivity && this !is SettingsActivity && look.isNotEmpty() && lookNow().let { it.isNotEmpty() && it != look }) { recreate(); return }
        if (lockable && app.lock.locked) startActivity(Intent(this, LockActivity::class.java))
        Calls.addListener(callBarListener); updateCallBar()
    }

    override fun onPause() { super.onPause(); Calls.removeListener(callBarListener) }

    // Зб. 10, 14Б: поки триває дзвінок, угорі кожного екрана Ластівки смужка «Триває дзвінок, Ірина. Повернутися».
    private var callBar: TextView? = null
    private val callBarListener: () -> Unit = { updateCallBar() }

    override fun setContentView(view: View) {
        if (this is CallActivity) { super.setContentView(view); return }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = TextView(this).apply {
            textSize = 17f; setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFF1B7F3B.toInt())
            minHeight = ui.dp(48); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
            isClickable = true; isFocusable = true; visibility = View.GONE
            setOnClickListener { startActivity(Intent(this@BaseActivity, CallActivity::class.java)) }
        }
        callBar = bar
        wrap.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        wrap.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        super.setContentView(wrap)
        updateCallBar()
    }

    private fun updateCallBar() {
        val b = callBar ?: return
        val on = Calls.active && Calls.state != Calls.State.RINGING_IN
        if (on) b.text = getString(R.string.call_bar, Calls.name())
        b.visibility = if (on) View.VISIBLE else View.GONE
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Invite.REQ_CONTACT && resultCode == RESULT_OK) Invite.onContactPicked(this, data?.data)
    }

    fun bg(work: () -> Unit) = app.bg(work)

    fun <T> task(work: () -> T, done: (T) -> Unit, fail: (Exception) -> Unit = { showError(it) }) {
        app.pool.execute {
            try { val r = work(); runOnUiThread { if (!isFinishing) done(r) } }
            catch (e: Throwable) {
                // Не лише Exception: помилки на зразок NoClassDefFoundError теж показуємо, а не падаємо.
                val x = e as? Exception ?: RuntimeException(e.javaClass.simpleName + ": " + e.message, e)
                runOnUiThread { if (!isFinishing) fail(x) }
            }
        }
    }

    fun errorText(e: Exception): String = when (e) {
        is ApiException -> when (e.code) {
            "unauthorized" -> getString(R.string.err_unauthorized)
            "device_replaced" -> getString(R.string.replaced_text)
            "wrong_password" -> getString(R.string.err_wrong_password)
            "locked" -> getString(R.string.err_locked)
            "not_confirmed" -> getString(R.string.err_not_confirmed)
            "not_trusted" -> getString(R.string.err_not_trusted)
            "no_user" -> getString(R.string.err_no_user)
            "no_password" -> getString(R.string.err_no_password)
            "invite_expired" -> getString(R.string.err_invite_expired)
            "own_invite" -> getString(R.string.err_own_invite)
            "slow_down", "too_many_invites" -> getString(R.string.err_slow_down)
            "handle_taken" -> getString(R.string.err_handle_taken)
            "bad_handle" -> getString(R.string.err_bad_handle)
            "bad_name" -> getString(R.string.err_bad_name)
            "not_admin", "not_owner", "owner" -> getString(R.string.err_not_admin)
            "google_off" -> getString(R.string.err_google_off)
            // Зб. 10
            "too_new" -> getString(R.string.tfa_young)
            "need_second" -> getString(R.string.err_need_second)
            "bad_code" -> getString(R.string.err_bad_code)
            "no_right" -> getString(R.string.err_no_right)
            "no_second_factor" -> getString(R.string.forgot_no_factor)
            "google_full" -> getString(R.string.err_google_full)
            "bad_email" -> getString(R.string.err_bad_email)
            "mail_failed" -> getString(R.string.err_mail_failed)
            "login_waiting" -> getString(R.string.wait_explain)
            "last_factor" -> getString(R.string.err_last_factor)
            "bad_ticket" -> getString(R.string.err_bad_ticket)
            "too_big" -> getString(R.string.err_too_big)
            "banned" -> getString(R.string.group_banned)
            "too_fast" -> getString(R.string.too_fast)
            "slow_mode" -> getString(R.string.slow_wait, e.detail?.toIntOrNull() ?: 30)
            else -> getString(R.string.err_server, e.code)
        }
        is IOException -> getString(R.string.err_network)
        else -> getString(R.string.err_generic, e.message ?: e.javaClass.simpleName)
    }

    fun showError(e: Exception) { ChatSounds.play(this, "error"); info(getString(R.string.error_title), errorText(e)) }

    fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    /** Озвучити без переміщення фокуса диктора. */
    fun say(text: String) { window.decorView.announceForAccessibility(text) }

    fun hideKeyboard(v: View) { getSystemService(InputMethodManager::class.java)!!.hideSoftInputFromWindow(v.windowToken, 0) }

    /** Верхня смуга: «Назад», заголовок і кнопки праворуч. */
    fun topBar(title: String, back: Boolean = true, vararg actions: View): LinearLayout = ui.horizontal().apply {
        setBackgroundColor(p.blueDark); setPadding(ui.dp(4), ui.dp(4), ui.dp(8), ui.dp(4)); minimumHeight = ui.dp(60)
        if (back) addView(ui.icon(R.drawable.ic_arrow_back, getString(R.string.back), 0xFFFFFFFF.toInt()) { finish() })
        addView(TextView(context).apply {
            text = title; setTextColor(0xFFFFFFFF.toInt()); textSize = 20f; setPadding(ui.dp(12), 0, 0, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (a in actions) addView(a)
    }

    /** Звичайний екран: смуга зверху і вміст, що прокручується. */
    fun screen(title: String, back: Boolean = true, build: LinearLayout.() -> Unit): LinearLayout {
        val root = ui.vertical()
        root.addView(topBar(title, back))
        val content = ui.vertical(16)
        content.build()
        root.addView(ui.scroll(content), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        return content
    }
}

/** Замок на вхід у програму: код із 4–6 цифр або відбиток пальця. Від початку вимкнений. */
class AppLock(private val app: LastivkaApp) {
    @Volatile var locked = false
    private var backgroundAt = 0L

    /** Зб. 10: замок спільний для всіх акаунтів — лежить у першому. */
    private fun m() = app.primaryMessenger
    val enabled: Boolean get() = app.readyMessengers().isNotEmpty() && m().settingBool("lock_on", false) && m().store.get("lock_pin") != null
    val useFingerprint: Boolean get() = enabled && m().settingBool("lock_bio", false)

    fun wentBackground() { backgroundAt = System.currentTimeMillis() }

    fun shouldLockOnReturn(): Boolean {
        if (!enabled) return false
        if (locked) return true
        if (backgroundAt == 0L) return true // програму щойно запущено
        val delayMin = m().setting("lock_delay", "0").toLong()
        return System.currentTimeMillis() - backgroundAt >= delayMin * 60_000
    }

    private fun hash(pin: String, salt: ByteArray): String {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val k = f.generateSecret(PBEKeySpec(pin.toCharArray(), salt, 30_000, 256)).encoded
        return android.util.Base64.encodeToString(salt + k, android.util.Base64.NO_WRAP)
    }

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        m().store.put("lock_pin", hash(pin, salt))
        m().setSetting("lock_on", true)
    }

    fun check(pin: String): Boolean {
        val stored = m().store.get("lock_pin") ?: return false
        val raw = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
        val salt = raw.copyOfRange(0, 16)
        val ok = hash(pin, salt) == stored
        if (ok) locked = false
        return ok
    }

    fun disable() {
        m().store.put("lock_pin", null)
        m().setSetting("lock_on", false)
        locked = false
    }

    fun unlock() { locked = false }
}
