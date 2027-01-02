package ua.lastivka.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.model.Message
import java.util.Calendar

/*
 * 12 (ніч), розділ 22.1. Нагадування про повідомлення.
 * Живуть лише на цьому телефоні (сервер про них не знає), працюють без інтернету й після перезавантаження, для кожного акаунта свої.
 * Точний будильник — якщо телефон дозволяє; ні — приблизний, і людині це пояснюємо.
 * Тексту повідомлень тут не зберігаємо: лише де воно (акаунт, чат, повідомлення) і коли.
 */
class Reminder(val id: String, val slot: Int, val chat: String, val msg: String, val at: Long) {
    fun json(): JSONObject = JSONObject().put("id", id).put("slot", slot).put("chat", chat).put("msg", msg).put("at", at)
    companion object { fun of(o: JSONObject) = Reminder(o.optString("id"), o.optInt("slot"), o.optString("chat"), o.optString("msg"), o.optLong("at")) }
}

object Reminders {
    private const val PREFS = "reminders"
    private const val REQ = 78

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized fun all(ctx: Context): List<Reminder> {
        val a = try { JSONArray(prefs(ctx).getString("list", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Reminder::of) }.sortedBy { it.at }
    }

    @Synchronized private fun save(ctx: Context, list: List<Reminder>) {
        prefs(ctx).edit().putString("list", JSONArray().apply { list.forEach { put(it.json()) } }.toString()).apply()
    }

    fun forMessage(ctx: Context, slot: Int, chat: String, msg: String) = all(ctx).firstOrNull { it.slot == slot && it.chat == chat && it.msg == msg }

    /** Поставити (або перенести) нагадування. Повертає true, якщо будильник точний. */
    fun set(ctx: Context, slot: Int, chat: String, msg: String, at: Long): Boolean {
        val list = all(ctx).filterNot { it.slot == slot && it.chat == chat && it.msg == msg } + Reminder(java.util.UUID.randomUUID().toString(), slot, chat, msg, at)
        save(ctx, list)
        return plan(ctx)
    }

    fun cancel(ctx: Context, id: String) { save(ctx, all(ctx).filterNot { it.id == id }); plan(ctx) }

    fun exactAllowed(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /** Будильник на найближче. Точний, якщо дозволено, інакше приблизний. */
    fun plan(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        val pi = PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val next = all(ctx).minOfOrNull { it.at }
        if (next == null) { am.cancel(pi); return exactAllowed(ctx) }
        return try {
            if (exactAllowed(ctx)) { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); true }
            else { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); false }
        } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); false }
    }

    /** Настав час: сповіщення про кожне, чий час прийшов. */
    fun fire(ctx: Context, now: Long = System.currentTimeMillis()): List<Reminder> {
        val due = all(ctx).filter { it.at <= now + 30_000 }
        if (due.isEmpty()) { plan(ctx); return due }
        save(ctx, all(ctx).filterNot { r -> due.any { it.id == r.id } })
        val app = ctx.applicationContext as LastivkaApp
        val nm = ctx.getSystemService(NotificationManager::class.java)
        for (r in due) {
            val mm = try { app.messengerFor(r.slot) } catch (e: Exception) { null }
            val msg = mm?.store?.message(r.chat, r.msg)
            val title = ctx.getString(R.string.rem_title) + (mm?.let { ": " + it.chatTitle(r.chat) } ?: "")
            val text = msg?.let { mm.previewText(it) }?.take(200) ?: ""
            val open = PendingIntent.getActivity(ctx, r.id.hashCode(), Intent(ctx, ChatActivity::class.java).putExtra("chat", r.chat).putExtra("account", r.slot).putExtra("focus", r.msg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            nm?.notify(r.id.hashCode(), Notification.Builder(ctx, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
        }
        plan(ctx)
        return due
    }

    // ---------- вибір часу

    fun evening(now: Calendar = Calendar.getInstance()): Long {
        val c = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 19); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (c.timeInMillis <= now.timeInMillis + 60_000) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    fun tomorrowMorning(now: Calendar = Calendar.getInstance()): Long {
        val c = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        return c.timeInMillis
    }

    fun whenText(ctx: Context, at: Long) = android.text.format.DateUtils.formatDateTime(ctx, at,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY)

    /** Дія «Нагадати» на повідомленні. */
    fun ask(a: BaseActivity, slot: Int, msg: Message) {
        val have = forMessage(a, slot, msg.chatId, msg.msgId)
        val items = mutableListOf(a.getString(R.string.rem_hour), a.getString(R.string.rem_evening), a.getString(R.string.rem_morning), a.getString(R.string.rem_custom))
        if (have != null) items.add(a.getString(R.string.rem_cancel))
        val title = if (have != null) a.getString(R.string.rem_existing, whenText(a, have.at)) else a.getString(R.string.rem_action)
        a.choose(title, items) { i ->
            when (i) {
                0 -> done(a, slot, msg, System.currentTimeMillis() + 3_600_000L)
                1 -> done(a, slot, msg, evening())
                2 -> done(a, slot, msg, tomorrowMorning())
                3 -> pickTime(a, have?.at ?: (System.currentTimeMillis() + 3_600_000L)) { at -> done(a, slot, msg, at) }
                else -> { cancel(a, have!!.id); a.say(a.getString(R.string.rem_cancelled)) }
            }
        }
    }

    private fun done(a: BaseActivity, slot: Int, msg: Message, at: Long) {
        if (at <= System.currentTimeMillis()) { a.info(a.getString(R.string.rem_action), a.getString(R.string.rem_past)); return }
        val exact = set(a, slot, msg.chatId, msg.msgId, at)
        val line = a.getString(R.string.rem_set, whenText(a, at))
        if (exact) { a.toast(line); a.say(line); return }
        // Точних не дозволено: нагадаємо приблизно й скажемо чесно.
        val b = android.app.AlertDialog.Builder(a).setTitle(R.string.rem_action).setMessage(line + "\n\n" + a.getString(R.string.rem_rough)).setPositiveButton(R.string.close, null)
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setNeutralButton(R.string.rem_allow_exact) { _, _ ->
            try { a.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).setData(android.net.Uri.parse("package:" + a.packageName))) } catch (e: Exception) { }
        }
        b.show()
    }

    /** Дата, потім час — звичайними вікнами Android, з ними працює диктор. */
    fun pickTime(a: BaseActivity, start: Long, done: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = start }
        android.app.DatePickerDialog(a, { _, y, mo, d ->
            android.app.TimePickerDialog(a, { _, h, mi ->
                val r = Calendar.getInstance().apply { set(y, mo, d, h, mi, 0); set(Calendar.MILLISECOND, 0) }
                done(r.timeInMillis)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(a)).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        (ctx.applicationContext as LastivkaApp).pool.execute {
            try { Reminders.fire(ctx) } catch (e: Exception) { }
            pending.finish()
        }
    }
}

/** Налаштування › Чати › Нагадування: усі нагадування, змінити час, скасувати, відкрити. */
class RemindersActivity : BaseActivity() {
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = screen(getString(R.string.rem_list)) {}
    }

    override fun onResume() { super.onResume(); fill() }

    private fun fill() {
        body.removeAllViews()
        val list = Reminders.all(this)
        if (list.isEmpty()) { body.addView(ui.text(getString(R.string.rem_none), 17)); return }
        for (r in list) {
            val mm = try { app.messengerFor(r.slot) } catch (e: Exception) { null }
            val preview = mm?.store?.message(r.chat, r.msg)?.let { mm.previewText(it) }?.take(80) ?: ""
            body.addView(ui.row(getString(R.string.rem_row, Reminders.whenText(this, r.at), mm?.chatTitle(r.chat) ?: "", preview), "") {
                choose(Reminders.whenText(this, r.at), listOf(getString(R.string.rem_change), getString(R.string.rem_cancel), getString(R.string.rem_open))) { i ->
                    when (i) {
                        0 -> Reminders.pickTime(this, r.at) { at ->
                            if (at <= System.currentTimeMillis()) info(getString(R.string.rem_action), getString(R.string.rem_past))
                            else { Reminders.set(this, r.slot, r.chat, r.msg, at); fill(); say(getString(R.string.rem_set, Reminders.whenText(this, at))) }
                        }
                        1 -> { Reminders.cancel(this, r.id); fill(); say(getString(R.string.rem_cancelled)) }
                        else -> startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", r.chat).putExtra("account", r.slot).putExtra("focus", r.msg))
                    }
                }
            })
            body.addView(ui.divider())
        }
    }
}
