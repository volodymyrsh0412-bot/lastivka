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
        if (app.vault.get("pickle_key") == null) return false
        app.pool.execute {
            try {
                app.messenger.sync()
                BackupScheduler.maybeAutoBackup(app)
            } catch (e: Exception) { }
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}

/** Після ввімкнення телефона знову планує перевірку. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) { LastivkaApp.scheduleSync(ctx) }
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
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(3, n, 0x200 /* remoteMessaging */) else startForeground(3, n)
        if (app.vault.get("pickle_key") != null) app.messenger.connect { app.bg { app.messenger.sync() } }
        return START_STICKY
    }
    override fun onDestroy() { super.onDestroy() }

    companion object {
        fun update(ctx: Context) {
            val on = ctx.app.vault.get("pickle_key") != null && ctx.app.messenger.settingBool("always_connected", false)
            val i = Intent(ctx, ConnectionService::class.java)
            if (on) ctx.startForegroundService(i) else ctx.stopService(i)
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
        nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, ctx.getString(R.string.ch_messages), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, ctx.getString(R.string.ch_quiet), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, ctx.getString(R.string.ch_alerts), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, ctx.getString(R.string.ch_service), NotificationManager.IMPORTANCE_MIN))
    }

    private fun quietNow(m: ua.lastivka.core.Messenger): Boolean {
        if (!m.settingBool("quiet_on", false)) return false
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val from = m.setting("quiet_from", "1320").toInt(); val to = m.setting("quiet_to", "420").toInt()
        return if (from <= to) now in from until to else now >= from || now < to
    }

    fun message(chat: Chat, msg: Message, sender: String) {
        val m = ctx.app.messenger
        if (chat.muted) return
        val locked = ctx.app.lock.enabled
        val show = m.setting("notif_show", "text")
        val title: String
        val text: String
        when {
            locked && !m.settingBool("lock_show_name", false) -> { title = ctx.getString(R.string.app_name); text = ctx.getString(R.string.notif_new_message) }
            locked || show == "name" -> { title = if (chat.kind == "group") chat.title else sender; text = ctx.getString(R.string.notif_new_message) }
            show == "none" -> { title = ctx.getString(R.string.app_name); text = ctx.getString(R.string.notif_new_message) }
            else -> {
                title = if (chat.kind == "group") chat.title else sender
                val body = when (msg.kind) { MsgKind.VOICE -> ctx.getString(R.string.kind_voice); MsgKind.PHOTO -> ctx.getString(R.string.kind_photo); MsgKind.FILE -> ctx.getString(R.string.kind_file); else -> msg.text }
                text = if (chat.kind == "group") "$sender: $body" else body
            }
        }
        val quiet = quietNow(m) || (!m.settingBool("notif_sound", true) && !m.settingBool("notif_vibrate", true))
        val open = PendingIntent.getActivity(ctx, chat.id.hashCode(), Intent(ctx, ChatActivity::class.java).putExtra("chat", chat.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, if (quiet) CH_QUIET else CH_MESSAGES).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open).setCategory(Notification.CATEGORY_MESSAGE)
            .setColor(0xFF1A4FA0.toInt()).setVisibility(if (locked) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setNumber(chat.unread).build()
        nm.notify(chat.id.hashCode(), n)
    }

    fun cancelChat(chatId: String) = nm.cancel(chatId.hashCode())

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

    fun simple(id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, CH_MESSAGES).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java).putExtra("tab", 2), PendingIntent.FLAG_IMMUTABLE)).build()
        nm.notify(id, n)
    }

    companion object {
        const val CH_MESSAGES = "messages"; const val CH_QUIET = "quiet"; const val CH_ALERTS = "alerts"; const val CH_SERVICE = "service"
        const val ID_LOGIN = 5
    }
}
