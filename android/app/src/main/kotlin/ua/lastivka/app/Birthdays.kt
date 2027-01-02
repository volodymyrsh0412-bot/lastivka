package ua.lastivka.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.NumberPicker
import java.util.Calendar
import java.util.GregorianCalendar

/** 12 (ніч), розділ 22.5: свій день народження (хто бачить: друзі або ніхто) і вранішнє сповіщення про дні народження друзів. */
object Birthdays {
    private const val REQ = 79

    fun monthNames(ctx: Context): List<String> {
        val loc = ctx.resources.configuration.locales[0]
        val sym = android.icu.text.DateFormatSymbols.getInstance(loc)
        return sym.getMonths(android.icu.text.DateFormatSymbols.STANDALONE, android.icu.text.DateFormatSymbols.WIDE).toList().take(12)
    }

    /** «5 березня» або «5 березня 1990». */
    fun text(ctx: Context, d: Int, m: Int, y: Int): String {
        val loc = ctx.resources.configuration.locales[0]
        val c = GregorianCalendar(if (y > 0) y else 2000, m - 1, d)
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, if (y > 0) "dMMMMy" else "dMMMM")
        return java.text.SimpleDateFormat(pattern, loc).format(c.time)
    }

    fun valid(d: Int, m: Int, y: Int): Boolean {
        if (m !in 1..12 || d < 1) return false
        val max = GregorianCalendar(if (y > 0) y else 2000, m - 1, 1).getActualMaximum(Calendar.DAY_OF_MONTH)
        return d <= max
    }

    fun row(a: BaseActivity, refill: () -> Unit) = a.ui.row(a.getString(R.string.bday_title), a.m.myBirthday()?.let { (d, mo, y) ->
        text(a, d, mo, y) + ", " + a.getString(if (a.m.myBirthdayWho() == "friends") R.string.bday_friends else R.string.bday_nobody)
    } ?: a.getString(R.string.bday_none)) { edit(a, refill) }

    private fun edit(a: BaseActivity, refill: () -> Unit) {
        val cur = a.m.myBirthday()
        val day = NumberPicker(a).apply { minValue = 1; maxValue = 31; value = cur?.first ?: 1; contentDescription = a.getString(R.string.bday_day); wrapSelectorWheel = true }
        val month = NumberPicker(a).apply { minValue = 1; maxValue = 12; displayedValues = monthNames(a).toTypedArray(); value = cur?.second ?: 1; contentDescription = a.getString(R.string.bday_month) }
        val year = a.ui.input(a.getString(R.string.bday_year)).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(cur?.third?.takeIf { it > 0 }?.toString() ?: "") }
        val friends = a.ui.check(a.getString(R.string.bday_friends), a.m.myBirthdayWho() == "friends") {}
        val box = a.ui.vertical(20).apply {
            addView(a.ui.text(a.getString(R.string.bday_day), 16)); addView(day)
            addView(a.ui.text(a.getString(R.string.bday_month), 16)); addView(month)
            addView(year)
            addView(a.ui.text(a.getString(R.string.bday_who), 16)); addView(friends)
            addView(a.ui.text(a.getString(R.string.bday_explain), 15, a.p.text2))
        }
        val b = android.app.AlertDialog.Builder(a).setTitle(R.string.bday_title).setView(a.ui.scroll(box))
            .setPositiveButton(R.string.save) { _, _ ->
                val y = year.text.toString().trim().toIntOrNull() ?: 0
                if (!valid(day.value, month.value, y)) { a.info(a.getString(R.string.bday_title), a.getString(R.string.bday_bad)); return@setPositiveButton }
                a.task({ a.m.setMyBirthday(day.value, month.value, y, if (friends.isChecked) "friends" else "nobody") }, { refill() })
            }.setNegativeButton(R.string.cancel, null)
        if (cur != null) b.setNeutralButton(R.string.bday_clear) { _, _ -> a.task({ a.m.clearMyBirthday() }, { refill() }) }
        b.show()
    }

    /** Будильник на 9:00 щодня (приблизний: точність тут не потрібна). */
    fun plan(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, BirthdayReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi)
    }

    /** Уранці: одне сповіщення на кожного друга, у кого сьогодні день народження, лише раз за день. */
    fun check(ctx: Context, now: Calendar = Calendar.getInstance()): List<String> {
        val app = ctx.applicationContext as LastivkaApp
        val shown = ArrayList<String>()
        val today = "%04d-%02d-%02d".format(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
        val prefs = ctx.getSharedPreferences("birthdays", Context.MODE_PRIVATE)
        val leap = GregorianCalendar().isLeapYear(now.get(Calendar.YEAR))
        for (slot in app.slots) {
            val mm = try { app.messengerFor(slot) } catch (e: Exception) { continue }
            if (!mm.settingBool("bday_notify", true)) continue
            for (c in mm.birthdaysOn(now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1, leap)) {
                val key = "$today:$slot:${c.id}"
                if (prefs.getBoolean(key, false)) continue
                prefs.edit().putBoolean(key, true).apply()
                val open = PendingIntent.getActivity(ctx, key.hashCode(), Intent(ctx, ChatActivity::class.java).putExtra("chat", c.id).putExtra("account", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
                ctx.getSystemService(NotificationManager::class.java)?.notify(key.hashCode(), Notification.Builder(ctx, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(ctx.getString(R.string.bday_today, c.name)).setContentIntent(open).setAutoCancel(true).build())
                shown.add(c.name)
            }
        }
        return shown
    }
}

class BirthdayReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        (ctx.applicationContext as LastivkaApp).pool.execute {
            try { Birthdays.check(ctx) } catch (e: Exception) { }
            try { Birthdays.plan(ctx) } catch (e: Exception) { }
            pending.finish()
        }
    }
}
