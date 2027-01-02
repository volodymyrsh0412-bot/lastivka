package ua.lastivka.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Автоматичне оновлення (розділ 11). Випуски лежать у публічному репозиторії lastivka-updates власника:
 * version.json (номер, розмір, SHA-256, що нового) і сам APK. Випускає лише власник (vypustyty-lastivku.bat).
 * Перед встановленням перевіряється SHA-256 і те, що новий APK підписано тим самим ключем, що й встановлена програма.
 */
object Updates {
    data class Info(val version: Int, val name: String, val size: Long, val sha256: String, val apk: String, val notes: String)

    /** 11.6: назва виду сповіщень «Оновлення програми» — новою мовою (лише якщо канал уже є). */
    fun renameChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)!!
        if (nm.getNotificationChannel(CH_UPDATES) != null) nm.createNotificationChannel(NotificationChannel(CH_UPDATES, ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Оновлення вмикаються лише в збірці, де задано адресу випусків. Недороблене — сховане. */
    val available get() = BuildInfo.UPDATES.isNotEmpty()

    fun parse(json: String): Info? = try {
        val o = JSONObject(json)
        val apk = o.optString("apk", "lastivka.apk")
        // Ім'я файлу лише з простих знаків: щоб version.json не міг послати програму на чужу адресу.
        if (!Regex("^[A-Za-z0-9._-]+\\.apk$").matches(apk)) null
        else {
            val sha = o.getString("sha256").lowercase()
            if (!Regex("^[0-9a-f]{64}$").matches(sha)) null
            else Info(o.getInt("version"), o.optString("name", o.getInt("version").toString()), o.optLong("size"), sha, apk, o.optString("notes").take(4000))
        }
    } catch (e: Exception) { null }

    fun isNewer(i: Info) = i.version > BuildInfo.BUILD

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        // GitHub віддає файли через переадресацію на інший сервер: ідемо за нею вручну, лише https (або тестовий сервер).
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "Lastivka")
            val code = c.responseCode
            if (code in 300..399) {
                val next = URL(u, c.getHeaderField("Location") ?: throw IllegalStateException("redirect"))
                if (next.protocol != "https" && !BuildInfo.UPDATES.startsWith("http://10.0.2.2")) throw SecurityException("not https")
                c.disconnect(); u = next; return@repeat
            }
            if (code != 200) throw java.io.IOException("HTTP $code")
            return c
        }
        throw java.io.IOException("too many redirects")
    }

    fun check(): Info? {
        if (!available) return null
        val text = open(BuildInfo.UPDATES + "version.json").inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        return parse(text)
    }

    fun apkFile(ctx: Context) = File(ctx.cacheDir, "update/lastivka-update.apk")

    /** Завантажує і перевіряє. Повертає файл або кидає помилку з поясненням. */
    fun download(ctx: Context, i: Info, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        val f = apkFile(ctx)
        f.parentFile?.mkdirs()
        if (f.exists() && f.length() == i.size && sha256(f) == i.sha256 && sameSigner(ctx, f)) return f
        val c = open(BuildInfo.UPDATES + i.apk)
        val total = if (i.size > 0) i.size else c.contentLengthLong
        val tmp = File(f.parentFile, "part")
        c.inputStream.use { input -> tmp.outputStream().use { out ->
            val buf = ByteArray(64 * 1024); var done = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; progress(done, total)
                if (done > 300L * 1024 * 1024) throw java.io.IOException("too big") }
        } }
        if (sha256(tmp) != i.sha256) { tmp.delete(); throw SecurityException(ctx.getString(R.string.upd_bad_hash)) }
        if (!sameSigner(ctx, tmp)) { tmp.delete(); throw SecurityException(ctx.getString(R.string.upd_bad_signer)) }
        f.delete(); tmp.renameTo(f)
        return f
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { val b = ByteArray(64 * 1024); while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo?): Set<String> {
        if (p == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory } else p.signatures
        return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** Новий APK — та сама програма і підписаний тим самим ключем. Інакше Android і так не поставить його поверх. */
    @Suppress("DEPRECATION")
    fun sameSigner(ctx: Context, f: File): Boolean {
        val pm = ctx.packageManager
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(f.absolutePath, flag) ?: return false
        if (archive.packageName != ctx.packageName) return false
        val mine = signers(pm.getPackageInfo(ctx.packageName, flag))
        val theirs = signers(archive)
        return mine.isNotEmpty() && theirs.isNotEmpty() && theirs.any { it in mine }
    }

    /** Під час дзвінка, запису чи прослуховування не встановлюємо: встановлення закриває програму. */
    fun busy(): Boolean = Calls.active || VoicePlayer.playing || VoiceRecorder.active

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun askInstallPermission(a: Activity) {
        AlertDialog.Builder(a).setTitle(R.string.upd_perm_title).setMessage(R.string.upd_perm_text)
            .setPositiveButton(R.string.upd_perm_open) { _, _ ->
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            }.setNegativeButton(R.string.later, null).show()
    }

    /** Сповіщення «Оновлення не встановилося». Прибирається після вдалого оновлення і коли стоїть найновіша версія. */
    const val NOTE_FAILED = 13
    /** Скільки чекати відповіді Android, перш ніж вважати незавершений сеанс забутим (вікно закрили без відповіді). */
    private const val SESSION_STALE = 10 * 60_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", 0)

    fun clearFailed(ctx: Context) { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_FAILED) }

    /** Версія, яка зараз стоїть (за Android, а не за цим процесом: після оновлення тут може бути ще старий код). */
    fun installedVersion(ctx: Context): Long = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
    } catch (e: Exception) { BuildInfo.BUILD.toLong() }

    /** Встановлення вже йде (сеанс створено і Android ще не відповів) — другого вікна не відкриваємо. */
    fun installing(ctx: Context): Boolean {
        val id = prefs(ctx).getInt("session", -1)
        if (id < 0) return false
        val at = prefs(ctx).getLong("session_at", 0)
        val alive = try { ctx.packageManager.packageInstaller.getSessionInfo(id) != null } catch (e: Exception) { false }
        if (alive && System.currentTimeMillis() - at < SESSION_STALE) return true
        prefs(ctx).edit().remove("session").apply()
        return false
    }

    /** Відповідь Android прийшла (успіх, відмова, помилка): можна пробувати знову. */
    fun sessionFinished(ctx: Context) { prefs(ctx).edit().remove("session").apply() }

    /**
     * Встановлює поверх поточної програми через PackageInstaller. Android сам спитає «Оновити?».
     * 14: один сеанс за раз — друге натискання, поки вікно Android відкрите, нового сеансу не створює;
     * старі незавершені сеанси своєї програми закриваються перед новим. Повертає false, якщо встановлення вже йде.
     */
    fun install(ctx: Context, f: File, version: Int = 0): Boolean {
        if (installing(ctx)) return false
        val pi = ctx.packageManager.packageInstaller
        for (old in try { pi.mySessions } catch (e: Exception) { emptyList() }) try { pi.abandonSession(old.sessionId) } catch (e: Exception) { }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        prefs(ctx).edit().putInt("session", id).putLong("session_at", System.currentTimeMillis()).putInt("want", version).apply()
        clearFailed(ctx)
        try {
            pi.openSession(id).use { s ->
                f.inputStream().use { input -> s.openWrite("lastivka.apk", 0, f.length()).use { out -> input.copyTo(out); s.fsync(out) } }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(ctx, 11, Intent(ctx, UpdateReceiver::class.java).setAction("installed"), flags)
                s.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            try { pi.abandonSession(id) } catch (x: Exception) { }
            sessionFinished(ctx)
            throw e
        }
        return true
    }

    /** Зрозумілий текст замість англійського тексту Android. Технічний текст іде лише в журнал програми. */
    fun failureText(ctx: Context, status: Int): Int = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.upd_failed_aborted
        PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.upd_failed_space
        PackageInstaller.STATUS_FAILURE_INVALID -> R.string.upd_failed_broken
        else -> R.string.upd_failed_other
    }

    /** Android сказав «не встановлено». Якщо ця версія вже стоїть — нічого не показуємо. */
    fun onFailure(ctx: Context, status: Int, technical: String) {
        sessionFinished(ctx)
        android.util.Log.w("LastivkaUpdate", "install status $status: $technical")
        val want = prefs(ctx).getInt("want", 0)
        if (want > 0 && installedVersion(ctx) >= want) { clearFailed(ctx); return }
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT))
        // Натискання відкриває вікно оновлення в Ластівці.
        val open = PendingIntent.getActivity(ctx, NOTE_FAILED, Intent(ctx, SettingsActivity::class.java).putExtra("section", 9).putExtra("check_update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTE_FAILED, Notification.Builder(ctx, CH_UPDATES).setSmallIcon(R.drawable.ic_system_update)
            .setContentTitle(ctx.getString(R.string.upd_failed)).setContentText(ctx.getString(failureText(ctx, status)))
            .setStyle(Notification.BigTextStyle().bigText(ctx.getString(failureText(ctx, status))))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    fun onSuccess(ctx: Context) { sessionFinished(ctx); clearFailed(ctx); apkFile(ctx).delete() }

    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || !cm.isActiveNetworkMetered
    }

    // ------------------------------------------------------------ кожні 6 годин (11.7; раніше раз на добу)

    private const val JOB_OLD = 41
    private const val JOB = 42
    const val CH_UPDATES = "updates"

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        js.cancel(JOB_OLD)
        if (!available) { js.cancel(JOB); return }
        if (js.getPendingJob(JOB) != null) return
        js.schedule(JobInfo.Builder(JOB, ComponentName(ctx, UpdateJob::class.java))
            .setPeriodic(6L * 60 * 60 * 1000).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    }

    /** Щоденна перевірка: сповіщення «Є оновлення»; якщо дозволено — ще й тихо завантажує (за бажанням лише через Wi‑Fi). */
    fun background(ctx: Context) {
        val app = ctx.applicationContext as LastivkaApp
        val m = app.messenger
        val i = check() ?: return
        if (!isNewer(i)) { clearFailed(ctx); return }
        val auto = m.settingBool("upd_auto", true)
        val wifiOnly = m.settingBool("upd_wifi", true)
        var ready = false
        if (auto && (!wifiOnly || onWifi(ctx))) ready = try { download(ctx, i); true } catch (e: Exception) { false }
        if (m.setting("upd_notified", "") == i.version.toString() + ready) return
        m.setSetting("upd_notified", i.version.toString() + ready)
        val nm = ctx.getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 12, Intent(ctx, SettingsActivity::class.java).putExtra("section", 9).putExtra("check_update", true), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(12, Notification.Builder(ctx, CH_UPDATES).setSmallIcon(R.drawable.ic_system_update)
            .setContentTitle(ctx.getString(if (ready) R.string.upd_ready_title else R.string.upd_found_title, i.name))
            .setContentText(i.notes.lineSequence().firstOrNull().orEmpty()).setContentIntent(open).setAutoCancel(true).build())
    }

    /** 11.7: програма оновилася (вона при цьому закривається без слів) — кажемо сповіщенням, яка тепер версія. */
    fun done(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)!!
        nm.cancel(12)
        nm.cancel(NOTE_FAILED)
        sessionFinished(ctx)
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(12, Notification.Builder(ctx, CH_UPDATES).setSmallIcon(R.drawable.ic_system_update).setContentTitle(ctx.getString(R.string.upd_done))
            .setContentText(ctx.getString(R.string.about_build, BuildInfo.BUILD)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, 14, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
    }

    // ------------------------------------------------------------ вікно «Є оновлення»

    fun showDialog(a: BaseActivity, i: Info) {
        val size = android.text.format.Formatter.formatShortFileSize(a, i.size)
        val text = a.getString(R.string.upd_dialog_text, i.name, size, i.notes.ifBlank { a.getString(R.string.upd_no_notes) })
        AlertDialog.Builder(a).setTitle(R.string.upd_dialog_title).setMessage(text)
            .setPositiveButton(R.string.upd_update) { _, _ -> start(a, i) }
            .setNegativeButton(R.string.later, null).show()
    }

    fun start(a: BaseActivity, i: Info) {
        // Вікно Android уже відкрите — другого не відкриваємо.
        if (installing(a)) { a.info(a.getString(R.string.upd_dialog_title), a.getString(R.string.upd_already)); return }
        if (busy()) { a.info(a.getString(R.string.upd_dialog_title), a.getString(R.string.upd_busy)); return }
        if (!canInstall(a)) { askInstallPermission(a); return }
        @Suppress("DEPRECATION")
        val pd = android.app.ProgressDialog(a).apply { setTitle(R.string.upd_downloading); setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL); max = 100; setCancelable(false); show() }
        a.task({ download(a, i) { done, total -> if (total > 0) a.runOnUiThread { pd.progress = (done * 100 / total).toInt() } } }, { f ->
            pd.dismiss()
            if (busy()) { a.info(a.getString(R.string.upd_dialog_title), a.getString(R.string.upd_busy)); return@task }
            try { if (!install(a, f, i.version)) a.toast(a.getString(R.string.upd_already)) } catch (e: Exception) { a.showError(e) }
        }, { pd.dismiss(); a.showError(it) })
    }

    /** Кнопка «Перевірити оновлення». */
    fun checkNow(a: BaseActivity) {
        a.task({ check() }, { i ->
            when {
                i == null -> a.info(a.getString(R.string.upd_check), a.getString(R.string.upd_check_failed))
                !isNewer(i) -> { clearFailed(a); a.info(a.getString(R.string.upd_check), a.getString(R.string.upd_latest, BuildInfo.BUILD)) }
                else -> showDialog(a, i)
            }
        })
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        (applicationContext as LastivkaApp).bg { try { Updates.background(this) } finally { jobFinished(params, false) } }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}

/** Відповідь Android на встановлення: якщо треба підтвердження — показуємо його екран. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.onSuccess(ctx)
            else -> Updates.onFailure(ctx, intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE), intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty())
        }
    }
}
