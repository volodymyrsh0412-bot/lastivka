package ua.lastivka.app

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Зб. 10, розділ 1: чому сповіщення не приходять або мовчать. Стан показується в налаштуваннях сповіщень.
 */
object Diagnostics {
    fun notificationsAllowed(ctx: Context): Boolean = ctx.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    fun batteryUnrestricted(ctx: Context): Boolean = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

    /** Пояснює простими словами і відкриває системне питання «Дозволити працювати у фоні без обмежень?». */
    fun askBattery(a: Activity) {
        if (batteryUnrestricted(a)) return
        AlertDialog.Builder(a).setTitle(R.string.battery_title).setMessage(R.string.battery_text)
            .setPositiveButton(R.string.battery_allow) { _, _ ->
                try { a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.packageName))) }
                catch (e: Exception) { try { a.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (x: Exception) { } }
            }.setNegativeButton(R.string.later, null).show()
    }

    /** Android 14+: дозвіл показувати вхідний дзвінок на весь екран, коли телефон заблоковано. */
    fun fullScreenAllowed(ctx: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 34) ctx.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true else true

    fun openFullScreenSettings(a: Activity) {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        try { a.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { openNotificationSettings(a) }
    }

    fun openNotificationSettings(a: Activity) {
        try { a.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName)) } catch (e: Exception) { }
    }

    fun isSamsung() = android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** Кроки для Samsung: «сплячі програми» вимикають Ластівку, і дзвінок не приходить, поки її не відкрити. */
    fun samsungSteps(a: Activity) {
        AlertDialog.Builder(a).setTitle(R.string.samsung_title).setMessage(R.string.samsung_steps)
            .setPositiveButton(R.string.open_battery_settings) { _, _ ->
                try { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { }
            }.setNegativeButton(R.string.close, null).show()
    }

    /**
     * Зб. 11, пункт 2: щоб вхідний дзвінок було видно на заблокованому телефоні, потрібні дозвіл на весь екран (Android 14+)
     * і робота у фоні без обмежень. Під час першого запуску кажемо, чого бракує, і відкриваємо потрібне налаштування.
     */
    fun callReadinessOnce(a: Activity, then: () -> Unit) {
        val app = a.applicationContext as LastivkaApp
        val m = app.messenger
        if (m.settingBool("calls_ready_asked", false)) { then(); return }
        val full = fullScreenAllowed(a); val battery = batteryUnrestricted(a)
        if (full && battery && !isSamsung()) { m.setSetting("calls_ready_asked", true); then(); return }
        m.setSetting("calls_ready_asked", true)
        val lines = ArrayList<String>()
        if (!full) lines.add(a.getString(R.string.ready_need_fullscreen))
        if (!battery) lines.add(a.getString(R.string.ready_need_battery))
        if (isSamsung()) lines.add(a.getString(R.string.ready_samsung))
        AlertDialog.Builder(a).setTitle(R.string.ready_title).setMessage(a.getString(R.string.ready_text) + "\n\n" + lines.joinToString("\n\n"))
            .setPositiveButton(R.string.open_settings) { _, _ ->
                when {
                    !full -> openFullScreenSettings(a)
                    !battery -> askBattery(a)
                    else -> samsungSteps(a)
                }
            }.setNegativeButton(R.string.later) { _, _ -> then() }.show()
    }

    /** Чому може не бути звуку: перелік причин простими словами. Порожній — причин не видно. */
    fun soundProblems(ctx: Context): List<String> {
        val out = ArrayList<String>()
        val app = ctx.applicationContext as LastivkaApp
        val m = app.messenger
        val am = ctx.getSystemService(AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!m.settingBool("notif_sound", true)) out.add(ctx.getString(R.string.diag_sound_off_here))
        if (am != null) {
            when (am.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> out.add(ctx.getString(R.string.diag_phone_silent))
                AudioManager.RINGER_MODE_VIBRATE -> out.add(ctx.getString(R.string.diag_phone_vibrate))
            }
            if (am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0 && am.ringerMode == AudioManager.RINGER_MODE_NORMAL) out.add(ctx.getString(R.string.diag_volume_zero))
        }
        if (nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) out.add(ctx.getString(R.string.diag_dnd))
        if (Notifier(ctx).quietNow(m)) out.add(ctx.getString(R.string.diag_quiet_hours))
        // Канал «Особисті чати»: Android дозволяє людині вимкнути звук каналу в системних налаштуваннях.
        val ch = nm?.getNotificationChannel(ChannelBook(ctx).channelFor("direct", null))
        if (ch != null) {
            if (ch.importance < NotificationManager.IMPORTANCE_DEFAULT) out.add(ctx.getString(R.string.diag_channel_quiet))
            else if (ch.sound == null && m.settingBool("notif_sound", true) && ChannelBook(ctx).typeSound("direct") != "none") out.add(ctx.getString(R.string.diag_channel_nosound))
        }
        return out
    }
}
