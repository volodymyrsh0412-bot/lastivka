package ua.lastivka.app

import android.app.Activity
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import ua.lastivka.core.Event
import ua.lastivka.core.Messenger
import ua.lastivka.core.net.Api
import java.io.File
import java.util.concurrent.Executors

/** Програма: одне ядро на весь час роботи, зв'язок, коли програма відкрита. */
class LastivkaApp : Application() {
    lateinit var vault: Vault
    private var _messenger: Messenger? = null
    val pool = Executors.newFixedThreadPool(4)
    val main = Handler(Looper.getMainLooper())
    var started = 0
        private set
    val inForeground get() = started > 0
    /** Відкритий зараз чат: у ньому нові повідомлення озвучуються, а не приходять сповіщенням. */
    @Volatile var openChat: String? = null
    lateinit var lock: AppLock
    lateinit var notifier: Notifier

    override fun onCreate() {
        super.onCreate()
        if (CrashReport.isReportProcess()) return
        CrashReport.install(this)
        instance = this
        vault = Vault(this)
        lock = AppLock(this)
        notifier = Notifier(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { if (started++ == 0) onForeground() }
            override fun onActivityStopped(a: Activity) { if (--started == 0) onBackground() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        scheduleSync(this)
        try { Updates.schedule(this) } catch (e: Exception) { }
        // Зб. 10: з'явився інтернет або змінилася мережа — одразу підключитися і забрати нове.
        try {
            getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = onNetworkChanged()
                override fun onLost(network: android.net.Network) { /* обрив помітить сам сокет */ }
            })
        } catch (e: Exception) { }
        // Розділ 9: Ніка знає, коли грає голосове чи аудіо, щоб не говорити поверх нього.
        var wasPlaying = false
        VoicePlayer.addListener { val now = VoicePlayer.playing; if (now != wasPlaying) { wasPlaying = now; try { Nika.event(this, "playing", now) } catch (e: Exception) { } } }
    }

    val messenger: Messenger
        @Synchronized get() {
            _messenger?.let { return it }
            val dbKey = vault.getOrCreate("db_key")
            val pickleKey = vault.getOrCreate("pickle_key")
            val m = Messenger(SqlStore(this, dbKey), Api(System.getProperty("lastivka.test.server") ?: BuildInfo.SERVER), pickleKey, File(filesDir, "lastivka"))
            m.addListener { e -> onEvent(e) }
            m.onDriveDone = { id -> bg { DriveFiles.onDone(this, id) } }
            _messenger = m
            Calls.init(this, m)
            return m
        }

    val messengerReady: Boolean get() = vault.get("pickle_key") != null

    /** Після відновлення копії: ключ сесій із копії. */
    @Synchronized fun adoptPickleKey(key: ByteArray) {
        vault.set("pickle_key", key)
        _messenger?.disconnect()
        _messenger = null
    }

    @Synchronized fun resetAll() {
        _messenger?.disconnect()
        _messenger?.wipeLocal()
        vault.remove("pickle_key")
        _messenger = null
    }

    private fun onEvent(e: Event) {
        when (e) {
            is Event.Incoming -> {
                if (started == 0 || openChat != e.chat.id) notifier.message(e.chat, e.message, e.senderName)
                // Розділ 9: подія для Ніки про нове повідомлення (лише ім'я і чат, без тексту), якщо людина дозволила.
                if (!e.message.silent && _messenger?.settingBool("nika_read_aloud", true) == true) try { Nika.event(this, "new_message", e.chat.title) } catch (x: Exception) { }
            }
            is Event.LoginAlert -> notifier.loginAlert(e.deviceName, e.deviceId)
            is Event.FriendRequest -> notifier.simple(e.user.hashCode(), getString(R.string.notif_friend_request, e.name), getString(R.string.notif_open_friends))
            is Event.FriendAdded -> if (e.via == "invite") notifier.simple(e.user.hashCode(), getString(R.string.notif_friend_added, e.name), getString(R.string.notif_can_decline))
            is Event.DeviceReplaced -> notifier.simple(7, getString(R.string.replaced_title), getString(R.string.replaced_text))
            is Event.Security -> notifier.simple(15, getString(R.string.security_title), getString(when (e.what) {
                "tfa_on" -> R.string.security_tfa_on; "tfa_off" -> R.string.security_tfa_off; "password_changed" -> R.string.security_password
                "email_changed" -> R.string.security_email; "email_removed" -> R.string.security_email_removed; "logout_others" -> R.string.security_logout_others
                else -> R.string.security_other }))
            else -> {}
        }
    }

    private var retry = 2000L
    private val reconnect = Runnable { connect() }

    private fun onForeground() {
        if (lock.shouldLockOnReturn()) lock.locked = true
        try { if (_messenger != null) DataUsage.sample(this) } catch (e: Exception) { }
        connect()
        // Зб. 10, пункт 7: чи налаштований посередник для дзвінків — раз на добу (від цього залежить перемикач у приватності).
        val mm = _messenger
        if (mm != null && mm.isRegistered && System.currentTimeMillis() - (mm.setting("turn_checked", "0").toLongOrNull() ?: 0) > 86_400_000L) bg {
            try { val j = mm.iceServers(); mm.setSetting("turn_ok", j.optBoolean("turn")); mm.setSetting("turn_checked", System.currentTimeMillis().toString()) } catch (e: Exception) { }
        }
    }

    private fun onBackground() {
        lock.wentBackground()
        try { if (_messenger != null) DataUsage.sample(this) } catch (e: Exception) { }
        // Під час дзвінка зв'язок не рвемо: по ньому йде «завершити».
        // «Завжди на зв'язку» і дзвінок: зв'язок не рвемо (зб. 10, розділ 1).
        main.postDelayed({ if (started == 0 && !Calls.active && !alwaysConnected()) _messenger?.disconnect() }, 30_000)
    }

    fun alwaysConnected(): Boolean = try { _messenger?.settingBool("always_connected", false) == true } catch (e: Exception) { false }

    private var lastNetworkChange = 0L
    private fun onNetworkChanged() {
        val m = _messenger ?: return
        if (!m.isRegistered) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastNetworkChange < 3000) return
        lastNetworkChange = now
        if (started > 0 || alwaysConnected() || Calls.active) { main.post { connect(); m.reconnectNow() } }
    }

    fun connect() {
        val m = _messenger ?: if (vault.get("pickle_key") != null) messenger else return
        if (!m.isRegistered || m.replaced) return
        main.removeCallbacks(reconnect)
        m.connect { bg { m.sync() } }
        bg { try { m.sync(); retry = 2000L } catch (e: Exception) { main.postDelayed(reconnect, retry); retry = minOf(retry * 2, 60_000L) } }
    }

    fun bg(block: () -> Unit) { pool.execute { try { block() } catch (e: Throwable) { /* мережа або сервер недоступні */ } } }

    companion object {
        lateinit var instance: LastivkaApp

        /** Раз на 15 хвилин телефон перевіряє нові повідомлення, навіть коли програма закрита. */
        fun scheduleSync(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)!!
            if (js.getPendingJob(1) != null) return
            js.schedule(JobInfo.Builder(1, ComponentName(ctx, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build())
        }
    }
}

val Context.app: LastivkaApp get() = applicationContext as LastivkaApp
