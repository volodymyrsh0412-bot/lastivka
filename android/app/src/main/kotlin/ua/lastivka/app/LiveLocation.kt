package ua.lastivka.app

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import ua.lastivka.core.Geo
import ua.lastivka.core.model.Message

/*
 * 12 (ніч), розділ 22.9. «Де я зараз»: місце наживо 15 хвилин, годину або 8 годин.
 * Служба переднього плану (location) зі сповіщенням і кнопкою «Зупинити». Надсилає не частіше ніж раз на хвилину
 * і лише коли людина зрушила хоча б на 25 метрів. Закінчується сама. Сервер місця не бачить: воно в зашифрованому повідомленні.
 */
object LiveLocation {
    const val MIN_INTERVAL = 60_000L
    const val MIN_METERS = 25f

    var pendingMinutes = 0

    fun start(a: BaseActivity, chatId: String) {
        val opts = listOf(15 to a.getString(R.string.live_15), 60 to a.getString(R.string.live_60), 480 to a.getString(R.string.live_480))
        a.choose(a.getString(R.string.live_how_long), opts.map { it.second }) { i ->
            pendingMinutes = opts[i].first
            // Дозвіл на місце — лише тепер, коли людина сама це вмикає.
            Extras.sendLocation(a, chatId)
        }
    }

    /** Місце знайдено (з Extras.findAndSend): питаємо ще раз і починаємо. */
    fun confirm(a: BaseActivity, chatId: String, l: Location) {
        val minutes = pendingMinutes; pendingMinutes = 0
        val label = when (minutes) { 15 -> a.getString(R.string.live_15); 60 -> a.getString(R.string.live_60); else -> a.getString(R.string.live_480) }
        a.confirm(a.getString(R.string.live_attach), a.getString(R.string.live_q, label.lowercase()), a.getString(R.string.live_share)) {
            a.task({ a.m.sendLive(chatId, l.latitude, l.longitude, l.accuracy, minutes) }, { ChatSounds.play(a, "sent"); LiveLocationService.start(a) })
        }
    }

    /** Що чує людина: відстань від неї (якщо її телефон уже знає своє місце) і коли оновлено. */
    fun describe(ctx: Context, m: ua.lastivka.core.Messenger, msg: Message, now: Long = System.currentTimeMillis()): String? {
        if (m.liveUntil(msg) == 0L) return null
        val upd = msg.extra.optLong("upd", msg.ts)
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(upd, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
        if (msg.outgoing) return if (m.liveActive(msg, now)) ctx.getString(R.string.live_desc_mine, android.text.format.DateUtils.formatDateTime(ctx, m.liveUntil(msg), android.text.format.DateUtils.FORMAT_SHOW_TIME)) else ctx.getString(R.string.live_desc_over, ago)
        if (!m.liveActive(msg, now)) return ctx.getString(R.string.live_desc_over, ago)
        val me = myLastKnown(ctx) ?: return ctx.getString(R.string.live_desc, ago)
        val d = Geo.meters(me.latitude, me.longitude, msg.extra.optDouble("lat"), msg.extra.optDouble("lon"))
        return ctx.getString(R.string.live_desc_near, distance(ctx, d), ago)
    }

    fun distance(ctx: Context, d: Double): String =
        if (d < 1000) ((Math.round(d / 10.0) * 10).toInt().coerceAtLeast(10)).let { ctx.resources.getQuantityString(R.plurals.live_m, it, it) }
        else ctx.getString(R.string.live_km, String.format(ctx.resources.configuration.locales[0], "%.1f", d / 1000))

    /** Лише те, що телефон уже знає: нових запитів місця в отримувача не робимо. */
    @Suppress("MissingPermission")
    private fun myLastKnown(ctx: Context): Location? {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }
            .filter { System.currentTimeMillis() - it.time < 30 * 60_000 }.maxByOrNull { it.time }
    }

    /** Чи надсилати нове місце: не частіше ніж раз на хвилину і лише коли зрушили. */
    fun shouldSend(lastAt: Long, lastLat: Double, lastLon: Double, l: Location, now: Long): Boolean {
        if (now - lastAt < MIN_INTERVAL) return false
        return Geo.meters(lastLat, lastLon, l.latitude, l.longitude) >= MIN_METERS
    }
}

class LiveLocationService : Service(), LocationListener {
    companion object {
        const val ACTION_STOP = "ua.lastivka.app.LIVE_STOP"
        fun start(ctx: Context) { try { ctx.startForegroundService(Intent(ctx, LiveLocationService::class.java)) } catch (e: Exception) { } }
    }
    private val main = Handler(Looper.getMainLooper())
    private val tick = Runnable { check() }
    private val app get() = applicationContext as LastivkaApp

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val live = live()
        val stopPi = PendingIntent.getService(this, 1, Intent(this, LiveLocationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val until = live.maxOfOrNull { app.messenger.liveUntil(it) } ?: 0L
        val chat = live.firstOrNull()?.let { app.messenger.chatTitle(it.chatId) } ?: ""
        val n = Notification.Builder(this, Notifier.CH_SERVICE).setSmallIcon(R.drawable.ic_notify).setOngoing(true)
            .setContentTitle(getString(R.string.live_notify_title))
            .setContentText(getString(R.string.live_notify_text, android.text.format.DateUtils.formatDateTime(this, until, android.text.format.DateUtils.FORMAT_SHOW_TIME), chat))
            .addAction(Notification.Action.Builder(null, getString(R.string.live_stop), stopPi).build()).build()
        try { if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(6, n, 8 /* location */) else startForeground(6, n) } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP || live.isEmpty()) {
            app.pool.execute { for (x in live) try { app.messenger.liveStop(x) } catch (e: Exception) { }; try { app.messenger.flushOutboxQuietly() } catch (e: Exception) { } }
            if (intent?.action == ACTION_STOP) main.post { android.widget.Toast.makeText(this, R.string.live_stopped, android.widget.Toast.LENGTH_SHORT).show() }
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY
        }
        request()
        main.removeCallbacks(tick); main.postDelayed(tick, 30_000)
        return START_STICKY
    }

    private fun live(): List<Message> = try { app.messenger.myLive() } catch (e: Exception) { emptyList() }

    @Suppress("MissingPermission")
    private fun request() {
        val lm = getSystemService(LocationManager::class.java) ?: return
        try { lm.removeUpdates(this) } catch (e: Exception) { }
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) try {
            if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, LiveLocation.MIN_INTERVAL, LiveLocation.MIN_METERS, this, Looper.getMainLooper())
        } catch (e: Exception) { }
    }

    /** Кінець часу — стоп сам. */
    private fun check() {
        if (live().isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        main.postDelayed(tick, 30_000)
    }

    override fun onLocationChanged(l: Location) {
        val now = System.currentTimeMillis()
        val list = live(); if (list.isEmpty()) { check(); return }
        app.pool.execute {
            for (x in list) {
                val lastAt = x.extra.optLong("upd"); val lat = x.extra.optDouble("lat"); val lon = x.extra.optDouble("lon")
                if (LiveLocation.shouldSend(lastAt, lat, lon, l, now)) try { app.messenger.liveUpdate(x, l.latitude, l.longitude, l.accuracy) } catch (e: Exception) { }
            }
            try { app.messenger.flushOutboxQuietly() } catch (e: Exception) { }
        }
    }

    @Deprecated("old") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}

    override fun onDestroy() {
        main.removeCallbacks(tick)
        try { getSystemService(LocationManager::class.java)?.removeUpdates(this) } catch (e: Exception) { }
        super.onDestroy()
    }
}
