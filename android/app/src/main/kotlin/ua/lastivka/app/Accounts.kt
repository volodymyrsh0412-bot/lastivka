package ua.lastivka.app

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout

/**
 * Зб. 10, пункт 10: кілька акаунтів на одному телефоні, до трьох. Кожен — окремі база, ключі, пароль, друзі,
 * копія і двофакторний вхід. Замок на вхід у програму спільний. Інші люди не бачать, що акаунти належать одній людині.
 */
object Accounts {
    /** 11.5 (рішення власника): три безкоштовні акаунти. У кого вже більше — лишаються, нові не додаються. */
    const val MAX = 3
    /** «Володимир, вибрано, 3 нових» — так рядок читає диктор. */
    fun label(a: BaseActivity, slot: Int): String {
        val app = a.app
        val parts = mutableListOf(app.accountName(slot).ifEmpty { a.getString(R.string.account_no_name) })
        if (slot == app.current) parts.add(a.getString(R.string.account_selected))
        val n = app.unreadIn(slot)
        if (n > 0) parts.add(a.resources.getQuantityString(R.plurals.new_count, n, n))
        return parts.joinToString(", ")
    }

    /** Вибір акаунта (кнопка вгорі головного екрана). */
    fun choose(a: BaseActivity) {
        val app = a.app
        val ready = app.readyMessengers().map { it.first }
        val items = ready.map { label(a, it) }.toMutableList()
        val canAdd = ready.size < MAX
        if (canAdd) items.add(a.getString(R.string.account_add))
        a.choose(a.getString(R.string.accounts_title), items) { i ->
            if (i < ready.size) switchTo(a, ready[i]) else add(a)
        }
    }

    fun switchTo(a: BaseActivity, slot: Int) {
        if (slot == a.app.current) return
        a.app.switchAccount(slot)
        a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun add(a: BaseActivity) {
        val prev = a.app.current
        if (a.app.addAccountSlot() == null) { a.info(a.getString(R.string.accounts_title), a.getString(R.string.account_max)); return }
        a.startActivity(Intent(a, WelcomeActivity::class.java).putExtra("adding_from", prev).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Налаштування «Акаунти»: список, «Додати акаунт», «Вийти з цього акаунта», сповіщення кожного. */
class AccountsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.accounts_title)) {} }
    override fun onResume() { super.onResume(); build() }

    private fun build() {
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.accounts_explain), 16, p.text2))
        val list = app.readyMessengers()
        for ((slot, mm) in list) {
            body.addView(ui.row(Accounts.label(this, slot), if (slot == app.current) "" else getString(R.string.account_switch)) { Accounts.switchTo(this, slot) })
            if (list.size > 1) body.addView(ui.check(getString(R.string.account_notifications, app.accountName(slot)), mm.settingBool("notif_account_on", true)) { v -> mm.setSetting("notif_account_on", v) })
        }
        body.addView(ui.space(12))
        if (list.size < Accounts.MAX) body.addView(ui.button(getString(R.string.account_add)) { Accounts.add(this) })
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.account_logout), danger = true) {
            confirm(getString(R.string.account_logout), getString(R.string.account_logout_q, app.accountName(app.current)), getString(R.string.account_logout)) {
                task({ try { m.logoutHere() } catch (e: Exception) { }; app.resetAll() }, {
                    val next = if (app.messengerReady && m.isRegistered) MainActivity::class.java else WelcomeActivity::class.java
                    startActivity(Intent(this, next).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
        })
    }
}
