package ua.lastivka.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File
import java.util.Calendar

/** Перевірка нових повідомлень у фоні (кожні 15 хвилин). */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext as LastivkaApp
        if (app.readyMessengers().isEmpty()) return false
        app.pool.execute {
            try {
                // Зб. 10: кожен акаунт.
                for ((_, mm) in app.readyMessengers()) try { mm.sync() } catch (e: Exception) { }
                BackupScheduler.maybeAutoBackup(app)
                try { Push.refresh(app) } catch (e: Exception) { }
            } catch (e: Exception) { }
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}

/** Після ввімкнення телефона знову планує перевірку. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        LastivkaApp.scheduleSync(ctx); try { Scheduler.plan(ctx) } catch (e: Exception) { }
        // 12 (ніч), розділ 22.1: нагадування переживають перезавантаження.
        try { Reminders.plan(ctx) } catch (e: Exception) { }
        try { Birthdays.plan(ctx) } catch (e: Exception) { }
        // Зб. 10: після ввімкнення телефона й після оновлення програми «Завжди на зв'язку» запускається саме.
        try { ConnectionService.update(ctx) } catch (e: Exception) { }
        try { Updates.schedule(ctx) } catch (e: Exception) { }
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) try { Updates.done(ctx) } catch (e: Exception) { }
    }
}

/**
 * «Завжди на зв'язку»: служба тримає з'єднання з сервером, щоб повідомлення приходили одразу
 * навіть без Google (Firebase). Вмикається в налаштуваннях сповіщень. Витрачає трохи більше заряду.
 */
class ConnectionService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as LastivkaApp
        val n = Notification.Builder(this, Notifier.CH_SERVICE).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(getString(R.string.service_title)).setContentText(getString(R.string.service_text))
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        try { if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(3, n, 0x200 /* remoteMessaging */) else startForeground(3, n) } catch (e: Exception) { }
        if (Fg.takeStop(ConnectionService::class.java)) { stopForeground(true); stopSelf(); return START_NOT_STICKY }
        app.connect()
        return START_STICKY
    }
    override fun onDestroy() { Fg.destroyed(ConnectionService::class.java); super.onDestroy() }

    companion object {
        fun update(ctx: Context) {
            val on = ctx.app.alwaysConnected()
            val i = Intent(ctx, ConnectionService::class.java)
            if (on) Fg.start(ctx, ConnectionService::class.java, i) else Fg.stop(ctx, ConnectionService::class.java)
        }
    }
}

/** Відповідь на «Хтось заходить у ваш акаунт. Це ви?» прямо зі сповіщення. */
class LoginAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val allow = intent.getBooleanExtra("allow", false)
        val device = intent.getStringExtra("device_id") ?: ""
        val app = ctx.app
        val pending = goAsync()
        app.pool.execute {
            try { app.messenger.answerLogin(allow, device) } catch (e: Exception) { }
            ctx.getSystemService(NotificationManager::class.java)!!.cancel(Notifier.ID_LOGIN)
            pending.finish()
        }
    }
}

/** Будильник для «Надіслати пізніше»: будить програму, коли настає час найближчого запланованого. */
object Scheduler {
    fun plan(ctx: Context) {
        val next = ctx.app.messenger.scheduled().minOfOrNull { it.at } ?: return
        val am = ctx.getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, 77, Intent(ctx, ScheduleReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Неточний будильник: дозволу на точні не потрібно. Може спрацювати на кілька хвилин пізніше.
        am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi)
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.app
        val pending = goAsync()
        app.pool.execute {
            try { app.messenger.flushScheduled(); app.messenger.flushOutboxQuietly() } catch (e: Exception) { }
            try { Scheduler.plan(ctx) } catch (e: Exception) { }
            pending.finish()
        }
    }
}

/** Відповідь, написана або вибрана у сповіщенні. */
class ReplyReceiver : BroadcastReceiver() {
    companion object { const val KEY = "reply_text" }
    override fun onReceive(ctx: Context, intent: Intent) {
        val chat = intent.getStringExtra("chat") ?: return
        val text = android.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY)?.toString()?.trim() ?: return
        if (text.isEmpty()) return
        val app = ctx.app
        val pending = goAsync()
        app.pool.execute {
            // Зб. 10: відповідь іде з того акаунта, на який прийшло повідомлення.
            val mm = app.messengerFor(intent.getIntExtra("account", app.current))
            try { mm.sendText(chat, text); mm.markRead(chat) } catch (e: Exception) { }
            app.notifier.cancelChat(chat, intent.getIntExtra("account", app.current))
            pending.finish()
        }
    }
}

/** Свій простий постачальник файлів (замість FileProvider з AndroidX): ділитися копією та вкладеннями. */
class FilesProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(uri: Uri): File {
        val root = context!!.filesDir.canonicalFile
        val f = File(root, uri.path!!.removePrefix("/")).canonicalFile
        if (!f.path.startsWith(root.path)) throw SecurityException("outside")
        return f
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name.substringAfter('-'), f.length())) }
    }
    override fun getType(uri: Uri): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file(uri).extension.lowercase()) ?: "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        fun uri(ctx: Context, f: File): Uri = Uri.parse("content://${ctx.packageName}.files/" + f.canonicalFile.relativeTo(ctx.filesDir.canonicalFile).invariantSeparatorsPath)
    }
}

/** Сповіщення. Поки програма замкнена, замість тексту — «Нове повідомлення». */
class Notifier(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)!!

    init {
        // Старий спільний канал повідомлень замінено каналами з мелодіями (див. ChannelBook).
        try { nm.deleteNotificationChannel(CH_MESSAGES) } catch (e: Exception) { }
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, ctx.getString(R.string.ch_quiet), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, ctx.getString(R.string.ch_alerts), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, ctx.getString(R.string.ch_service), NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_PLAYER, ctx.getString(R.string.ch_player), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    fun quietNow(m: ua.lastivka.core.Messenger): Boolean {
        if (!m.settingBool("quiet_on", false)) return false
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val from = m.setting("quiet_from", "1320").toInt(); val to = m.setting("quiet_to", "420").toInt()
        return if (from <= to) now in from until to else now >= from || now < to
    }

    /** Номер сповіщення: окремий для кожного акаунта (зб. 10). */
    fun chatNotifId(chatId: String, slot: Int) = if (slot == 0) chatId.hashCode() else (chatId + "#" + slot).hashCode()

    /**
     * 11.6: непрочитане повідомлення видалили в обох. Якщо в чаті лишилися інші нові — сповіщення показує останнє з них,
     * тихо (без звуку й вібрації, лише якщо воно ще висить); якщо нових немає — сповіщення чату прибирається.
     */
    /** 11.6: після зміни мови — видимі сповіщення чатів переписати новою мовою, тихо. */
    fun refreshVisible(slot: Int) {
        val m = ctx.app.messengerFor(slot)
        val active = nm.activeNotifications.map { it.id }.toSet()
        for (c in m.store.chats()) if (chatNotifId(c.id, slot) in active) {
            val left = m.messages(c.id).lastOrNull { !it.outgoing && it.readAt == 0L && it.kind != MsgKind.SYSTEM } ?: continue
            message(c, left, m.nameOf(left.sender), slot, silent = true)
        }
    }

    fun afterDelete(chatId: String, slot: Int = ctx.app.current) {
        val m = ctx.app.messengerFor(slot)
        val chat = m.store.chat(chatId) ?: return cancelChat(chatId, slot)
        val left = m.messages(chatId).lastOrNull { !it.outgoing && it.readAt == 0L && it.kind != MsgKind.SYSTEM }
        val showing = nm.activeNotifications.any { it.id == chatNotifId(chatId, slot) }
        if (left == null) { cancelChat(chatId, slot); return }
        if (showing) message(chat, left, m.nameOf(left.sender), slot, silent = true)
    }

    fun message(chat: Chat, msg: Message, sender: String, slot: Int = ctx.app.current, silent: Boolean = false) {
        val m = ctx.app.messengerFor(slot)
        // Згадку (@ім'я) в групі чути, навіть коли звук групи вимкнено (Є).
        val mentioned = chat.kind == "group" && m.mentionsMe(msg.text)
        if (chat.isMuted() && !mentioned) return
        // 4.8: коментарі й гілки — усі, лише відповіді мені (на мій допис або моє повідомлення), або жодних.
        if (msg.commentOf.isNotEmpty() && !mentioned) {
            val mine = m.store.message(chat.id, msg.commentOf)?.outgoing == true || (msg.replyTo.isNotEmpty() && m.store.message(chat.id, msg.replyTo)?.outgoing == true)
            when (m.setting("cmt_notif", "mine")) { "none" -> return; "mine" -> if (!mine) return }
        }
        // Тема без звуку (3.3): сповіщення не показуємо, крім згадки.
        if (chat.kind == "group" && m.topicMuted(chat.id, msg.topic) && !mentioned) return
        val locked = ctx.app.lock.enabled
        val show = m.setting("notif_show", "text")
        val title: String
        val text: String
        var showsTime = false
        when {
            locked && !m.settingBool("lock_show_name", false) -> { title = ctx.getString(R.string.app_name); text = ctx.getString(R.string.notif_new_message) }
            locked || show == "name" -> { title = if (chat.kind == "group") chat.title else sender; text = ctx.getString(R.string.notif_new_message) }
            show == "none" -> { title = ctx.getString(R.string.app_name); text = ctx.getString(R.string.notif_new_message) }
            else -> {
                // Вигляд сповіщення вибирає людина: частини і їхній порядок (А3).
                val type = SoundTypes.of(chat, msg)
                val order = ua.lastivka.core.ReadOrder.decode(m.setting("nf_$type", ""), ua.lastivka.core.ReadOrder.NOTIF_PARTS, ua.lastivka.core.ReadOrder.notifDefault(type))
                val style = ua.lastivka.core.TimeStyle.decode(m.setting("nfs_$type", ""))
                val body = when (msg.kind) { MsgKind.VOICE -> ctx.getString(R.string.kind_voice); MsgKind.PHOTO -> ctx.getString(R.string.kind_photo); MsgKind.FILE -> ctx.getString(R.string.kind_file); else -> msg.text }
                val values = mapOf("name" to sender, "title" to (if (type == "direct") "" else chat.title), "text" to body)
                title = ""
                text = ua.lastivka.core.Phrase.compose(order, style, values, msg.ts, System.currentTimeMillis())
                showsTime = order.enabled.any { it == "date" || it == "time" }
            }
        }
        // Без звуку і без вібрації — тихий канал; лише без звуку — звичайний канал, у якого звук вимкнено (ChannelBook).
        val quiet = silent || msg.silent || quietNow(m) || (!m.settingBool("notif_sound", true) && !m.settingBool("notif_vibrate", true))
        // Зб. 10: кілька акаунтів — у сповіщенні сказано, на який; дотик відкриває потрібний акаунт і чат.
        val accountName = if (ctx.app.multi) ctx.app.accountName(slot) else ""
        val open = PendingIntent.getActivity(ctx, chatNotifId(chat.id, slot), Intent(ctx, ChatActivity::class.java).putExtra("chat", chat.id).putExtra("account", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val channel = if (quiet) CH_QUIET else ChannelBook(ctx).channelFor(SoundTypes.of(chat, msg), chat)
        val fullTitle = if (accountName.isEmpty()) title else ctx.getString(R.string.notif_for_account, accountName) + if (title.isEmpty()) "" else ", $title"
        val nb = Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_notify).setContentTitle(fullTitle.ifEmpty { null }).setContentText(text)
            .also { if (accountName.isNotEmpty()) it.setSubText(accountName) }
            // 7.5: час — лише так, як людина вибрала у «Вигляді сповіщення» (у тексті); свого Android не додає.
            .setShowWhen(false)
            .setAutoCancel(true).setContentIntent(open).setCategory(Notification.CATEGORY_MESSAGE)
            .setColor(0xFF1A4FA0.toInt()).setVisibility(if (locked) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setNumber(chat.unread).setOnlyAlertOnce(silent)
        // 7.5: довгий текст розгортається; короткий — без розгорнутого вигляду, щоб диктор не читав його двічі.
        if (text.length > 80) nb.setStyle(Notification.BigTextStyle().bigText(text))
        // Відповідь прямо зі сповіщення, зі швидкими відповідями (Б10). Коли телефон заблоковано Ластівкою — ні.
        if (!locked && chat.id != ua.lastivka.core.model.ChatKind.SAVED_ID) {
            val input = android.app.RemoteInput.Builder(ReplyReceiver.KEY).setLabel(ctx.getString(R.string.reply_in_notif))
                .setChoices(QuickReplies.list(ctx).take(5).toTypedArray()).build()
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(ctx, chatNotifId(chat.id, slot), Intent(ctx, ReplyReceiver::class.java).putExtra("chat", chat.id).putExtra("account", slot), flags)
            nb.addAction(Notification.Action.Builder(null, ctx.getString(R.string.reply_in_notif), pi).addRemoteInput(input).build())
        }
        nm.notify(chatNotifId(chat.id, slot), nb.build())
    }

    fun cancelChat(chatId: String, slot: Int = ctx.app.current) = nm.cancel(chatNotifId(chatId, slot))

    fun loginAlert(device: String, deviceId: String = "") {
        fun action(allow: Boolean, label: Int) = Notification.Action.Builder(null, ctx.getString(label),
            PendingIntent.getBroadcast(ctx, if (allow) 1 else 2, Intent(ctx, LoginAnswerReceiver::class.java).putExtra("allow", allow).putExtra("device_id", deviceId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val n = Notification.Builder(ctx, CH_ALERTS).setSmallIcon(R.drawable.ic_notify).setContentTitle(ctx.getString(R.string.login_alert_title))
            .setContentText(ctx.getString(R.string.login_alert_text, device)).setStyle(Notification.BigTextStyle().bigText(ctx.getString(R.string.login_alert_text, device)))
            .addAction(action(true, R.string.login_alert_yes)).addAction(action(false, R.string.login_alert_no)).setAutoCancel(false)
            .setContentIntent(PendingIntent.getActivity(ctx, 9, Intent(ctx, DevicesActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        nm.notify(ID_LOGIN, n)
    }

    /** «Перевірити сповіщення»: звичайне сповіщення тим самим каналом, що й повідомлення від друга. */
    fun test() {
        val n = Notification.Builder(ctx, ChannelBook(ctx).channelFor("direct", null)).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(ctx.getString(R.string.app_name)).setContentText(ctx.getString(R.string.notif_test_text)).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(PendingIntent.getActivity(ctx, 14, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        nm.notify(14, n)
    }

    fun simple(id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, ChannelBook(ctx).channelFor("direct", null)).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java).putExtra("tab", 2), PendingIntent.FLAG_IMMUTABLE)).build()
        nm.notify(id, n)
    }

    companion object {
        const val CH_MESSAGES = "messages"; const val CH_QUIET = "quiet"; const val CH_ALERTS = "alerts"; const val CH_SERVICE = "service"; const val CH_PLAYER = "player"
        const val ID_LOGIN = 5
    }
}

/**
 * Зб. 10, 12А: служби на передньому плані. Android кладе програму, якщо після startForegroundService()
 * служба зупинилася раніше, ніж викликала startForeground(). Тому зупинка до запуску лише позначається,
 * а служба сама зупиняється одразу після startForeground().
 */
object Fg {
    private val starting = HashSet<Class<*>>()
    private val runningSet = HashSet<Class<*>>()
    private val stopAfter = HashSet<Class<*>>()

    @Synchronized fun running(c: Class<*>) = c in runningSet || c in starting

    @Synchronized fun start(ctx: android.content.Context, c: Class<*>, i: android.content.Intent) {
        stopAfter.remove(c)
        try {
            if (c in runningSet) ctx.startService(i)
            else { starting.add(c); if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        } catch (e: Exception) { starting.remove(c) }
    }

    @Synchronized fun stop(ctx: android.content.Context, c: Class<*>) {
        if (c in starting && c !in runningSet) { stopAfter.add(c); return }   // ще не викликала startForeground()
        try { ctx.stopService(android.content.Intent(ctx, c)) } catch (e: Exception) { }
        runningSet.remove(c)
    }

    /** Служба викликала startForeground(). true — її просили зупинитися раніше. */
    @Synchronized fun takeStop(c: Class<*>): Boolean { starting.remove(c); runningSet.add(c); return stopAfter.remove(c) }
    @Synchronized fun destroyed(c: Class<*>) { runningSet.remove(c); starting.remove(c); stopAfter.remove(c) }

    /** Порожнє сповіщення лише для того, щоб виконати вимогу Android перед зупинкою. */
    fun placeholder(s: android.app.Service, id: Int, channel: String, type: Int) {
        try {
            val n = android.app.Notification.Builder(s, channel).setSmallIcon(R.drawable.ic_notify).setContentTitle(s.getString(R.string.app_name)).build()
            if (android.os.Build.VERSION.SDK_INT >= 29) s.startForeground(id, n, type) else s.startForeground(id, n)
        } catch (e: Exception) { }
    }
}
