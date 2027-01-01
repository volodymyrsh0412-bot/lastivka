package ua.lastivka.app

import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.StatFs
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import org.json.JSONObject
import ua.lastivka.core.Backup
import ua.lastivka.core.Drive
import ua.lastivka.core.model.Media
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File

/** Пам'ять і копії (розділ 7). */
class BackupActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.set_storage)) {} }
    override fun onResume() { super.onResume(); build() }

    private fun build() {
        body.removeAllViews()
        val sizes = Backup.sizes(m)
        fun sz(b: Long) = Attachments.size(this, b)
        fun check(key: String, def: Boolean, label: String) = body.addView(ui.check(label, m.settingBool(key, def)) { m.setSetting(key, it); build() })

        body.addView(ui.row(getString(R.string.storage_title), getString(R.string.storage_sub)) { startActivity(Intent(this, StorageActivity::class.java)) })
        body.addView(ui.divider())
        // 7.1 Копія на Google Диску
        body.addView(ui.title(getString(R.string.drive_backup), 20))
        if (!GoogleAuth.connected(this)) {
            body.addView(ui.text(getString(R.string.drive_need_google)))
            body.addView(ui.button(getString(R.string.google_connect), primary = false) { GoogleAuth.start(this, "link") })
        } else {
            fun label(name: Int, bytes: Long, key: String, def: Boolean) = getString(R.string.backup_item, getString(name), sz(bytes), getString(if (m.settingBool(key, def)) R.string.checked else R.string.not_checked))
            check("bk_messages", true, label(R.string.bk_messages, sizes.messages, "bk_messages", true))
            check("bk_voice", true, label(R.string.bk_voice, sizes.voice, "bk_voice", true))
            check("bk_photo", true, label(R.string.bk_photo, sizes.photo, "bk_photo", true))
            check("bk_files", false, label(R.string.bk_files, sizes.files, "bk_files", false))
            check("bk_video", false, label(R.string.bk_video, sizes.video, "bk_video", false))
            radio(R.string.bk_how_often, "bk_freq", "weekly", listOf("daily" to R.string.daily, "weekly" to R.string.weekly, "monthly" to R.string.monthly, "manual" to R.string.manual_only))
            radio(R.string.bk_network, "bk_net", "wifi", listOf("wifi" to R.string.wifi_only, "any" to R.string.wifi_and_mobile))
            val freeText = ui.text(getString(R.string.drive_checking), 15, p.text2)
            body.addView(freeText)
            task({ Drive(m.api.http) { GoogleAuth.accessToken(this) }.quota() }, { q ->
                val freeGb = (q.free / 1_000_000_000L).toInt().coerceAtMost(200)
                freeText.text = getString(R.string.drive_free, sz(q.free))
                val cur = m.setting("bk_space_gb", "5").toInt().coerceAtMost(maxOf(freeGb, 1))
                body.addView(ui.slider(getString(R.string.drive_space), maxOf(freeGb, 1), cur, { getString(R.string.gb, it) }) { m.setSetting("bk_space_gb", it.toString()) }, body.indexOfChild(freeText) + 1)
            }, { freeText.text = getString(R.string.drive_unknown) })
            body.addView(ui.button(getString(R.string.backup_now)) { askPasswordThen { pw -> runBackup(pw) } })
            val last = m.store.get("bk_last")?.let { JSONObject(it) }
            body.addView(ui.text(if (last == null) getString(R.string.backup_never) else getString(R.string.backup_last, DateUtils.getRelativeTimeSpanString(last.getLong("ts")), sz(last.getLong("size"))), 15, p.text2))
            body.addView(ui.text(getString(R.string.drive_note), 14, p.text2))
        }

        // 7.2 Завантажувати на телефон самостійно
        body.addView(ui.title(getString(R.string.auto_download), 20))
        check("auto_voice", true, getString(R.string.bk_voice))
        check("auto_photo", true, getString(R.string.bk_photo))
        check("auto_file", false, getString(R.string.bk_files))
        check("auto_video", false, getString(R.string.bk_video))
        body.addView(ui.text(getString(R.string.auto_download_note), 14, p.text2))
        val stat = StatFs(filesDir.absolutePath)
        val freeGb = (stat.availableBytes / 1_000_000_000L).toInt().coerceIn(1, 200)
        body.addView(ui.slider(getString(R.string.phone_space), freeGb, m.setting("phone_space_gb", "5").toInt().coerceAtMost(freeGb), { getString(R.string.gb, it) }) { m.setSetting("phone_space_gb", it.toString()) })
        val used = File(filesDir, "lastivka/media").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        body.addView(ui.text(getString(R.string.phone_used, sz(used)), 15, p.text2))
        body.addView(ui.button(getString(R.string.free_space), primary = false) { freeSpace() })

        // 7.6 Хто не хоче Google
        body.addView(ui.title(getString(R.string.file_backup), 20))
        body.addView(ui.text(getString(R.string.file_backup_explain), 15, p.text2))
        body.addView(ui.button(getString(R.string.save_backup_file), primary = false) { askPasswordThen { pw -> saveFile(pw) } })
    }

    private fun radio(title: Int, key: String, def: String, options: List<Pair<String, Int>>) {
        body.addView(ui.text(getString(title), 18))
        val g = RadioGroup(this)
        for ((v, label) in options) g.addView(RadioButton(this).apply { text = getString(label); textSize = 17f; setTextColor(p.text); minHeight = ui.dp(48); id = View.generateViewId(); isChecked = m.setting(key, def) == v; setOnClickListener { m.setSetting(key, v) } })
        body.addView(g)
    }

    /** Копія зашифрована головним паролем. Пароль перевіряється на цьому телефоні. */
    private fun askPasswordThen(go: (String) -> Unit) {
        if (!m.hasMasterPassword) { confirm(getString(R.string.master_password), getString(R.string.backup_need_password), getString(R.string.password_create)) { startActivity(Intent(this, PasswordActivity::class.java)) }; return }
        val e = ui.password(getString(R.string.password_field))
        AlertDialog.Builder(this).setTitle(R.string.master_password).setView(ui.vertical(20).apply { addView(e); addView(ui.showPassword(e)) }).setPositiveButton(R.string.ok) { _, _ ->
            val pw = e.text.toString()
            task({ m.checkMasterPassword(pw) }, { ok -> if (ok) go(pw) else info(getString(R.string.error_title), getString(R.string.err_wrong_password)) })
        }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun runBackup(pw: String) {
        @Suppress("DEPRECATION")
        val pd = ProgressDialog.show(this, null, getString(R.string.backup_running), true)
        task({ BackupScheduler.driveBackup(this, pw) }, { pd.dismiss(); toast(getString(R.string.backup_done)); build() }, { pd.dismiss(); showError(it) })
    }

    private fun saveFile(pw: String) {
        pendingPassword = pw
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, "lastivka-kopiia.zip"), 3)
    }

    private var pendingPassword = ""

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 3 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val pw = pendingPassword; pendingPassword = ""
        @Suppress("DEPRECATION")
        val pd = ProgressDialog.show(this, null, getString(R.string.backup_running), true)
        task({
            val tmp = File(cacheDir, "kopiia.zip")
            Backup.export(m, app.vault.get("pickle_key")!!, pw, tmp, BackupScheduler.options(m))
            contentResolver.openOutputStream(uri)!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            tmp.delete()
        }, { pd.dismiss(); toast(getString(R.string.backup_file_saved)) }, { pd.dismiss(); showError(it) })
    }

    /** Прибрати з телефона старі великі файли, які вже є на Диску. Те, чого на Диску немає, не видаляється. */
    private fun freeSpace() {
        val map = m.store.get("drive_media")?.let { JSONObject(it) } ?: JSONObject()
        val candidates = m.store.allMessages().filter { it.media?.local?.isNotEmpty() == true && map.has(it.msgId) && File(it.media!!.local).exists() }
            .sortedBy { it.ts }
        val bytes = candidates.sumOf { File(it.media!!.local).length() }
        if (candidates.isEmpty()) { info(getString(R.string.free_space), getString(R.string.nothing_to_free)); return }
        confirm(getString(R.string.free_space), getString(R.string.free_space_q, candidates.size, Attachments.size(this, bytes)), getString(R.string.free)) {
            for (x in candidates) { File(x.media!!.local).delete(); x.media!!.local = ""; x.media!!.onDrive = true; m.store.updateMessage(x) }
            toast(getString(R.string.freed, Attachments.size(this, bytes)))
            build()
        }
    }
}

/** Резервні копії на Google Диск: за розкладом і вручну. */
object BackupScheduler {
    fun options(m: ua.lastivka.core.Messenger) = Backup.Options(
        voice = m.settingBool("bk_voice", true), photo = m.settingBool("bk_photo", true),
        files = m.settingBool("bk_files", false), video = m.settingBool("bk_video", false))

    private fun drive(ctx: Context) = Drive(ctx.app.messenger.api.http) { GoogleAuth.accessToken(ctx) }

    /** Головний файл копії і нові вкладення на Диск. Програма не переходить межу місця. */
    fun driveBackup(ctx: Context, password: String) {
        val m = ctx.app.messenger
        val d = drive(ctx)
        val limit = m.setting("bk_space_gb", "5").toLong() * 1_000_000_000L
        val map = m.store.get("drive_media")?.let { JSONObject(it) } ?: JSONObject()
        var used = map.keys().asSequence().count().toLong() * 0 // розмір рахуємо нижче
        val existing = d.listBackups().associateBy { it.optString("name") }
        used = existing.values.sumOf { it.optLong("size") }
        for (x in Backup.mediaForDrive(m, options(m))) {
            if (map.has(x.msgId)) continue
            val f = File(x.media!!.local)
            if (used + f.length() > limit) throw IllegalStateException(ctx.getString(R.string.drive_limit_reached))
            val enc = File(ctx.cacheDir, "m-${x.msgId}.bin")
            f.inputStream().use { i -> javax.crypto.CipherOutputStream(enc.outputStream(), ua.lastivka.core.crypto.Crypto.fileCipher(ua.lastivka.core.crypto.Crypto.unb64(x.media!!.key), ua.lastivka.core.crypto.Crypto.unb64(x.media!!.iv), true)).use { i.copyTo(it) } }
            val id = d.upload(enc, "m-${x.msgId}.bin", appData = true)
            used += enc.length()
            enc.delete()
            map.put(x.msgId, id)
            m.store.put("drive_media", map.toString())
        }
        val ids = HashMap<String, String>(); for (k in map.keys()) ids[k] = map.getString(k)
        val main = Backup.exportMain(m, ctx.app.vault.get("pickle_key")!!, password, options(m), ids)
        val tmp = File(ctx.cacheDir, "lastivka-main.bin").also { it.writeBytes(main) }
        val newId = d.upload(tmp, "lastivka-main.bin", appData = true)
        existing["lastivka-main.bin"]?.let { if (it.optString("id") != newId) d.delete(it.optString("id")) }
        m.store.put("bk_last", JSONObject().put("ts", System.currentTimeMillis()).put("size", used + tmp.length()).toString())
        m.store.put("bk_pw_ok", "1")
        tmp.delete()
    }

    /** Новий телефон: завантажити головний файл копії з Диска. */
    fun downloadLatestFromDrive(ctx: Context): File? {
        val d = drive(ctx)
        val main = d.listBackups().firstOrNull { it.optString("name") == "lastivka-main.bin" } ?: return null
        val f = File(ctx.cacheDir, "drive-main.bin")
        d.download(main.getString("id")).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    /** Автоматична копія: розклад, Wi‑Fi. Пароль для автоматичної копії не зберігається, тож лише нагадування. */
    fun maybeAutoBackup(app: LastivkaApp) {
        val m = app.messenger
        val freq = m.setting("bk_freq", "weekly")
        if (freq == "manual" || !GoogleAuth.connected(app)) return
        val last = m.store.get("bk_last")?.let { JSONObject(it).getLong("ts") } ?: 0
        val period = when (freq) { "daily" -> DateUtils.DAY_IN_MILLIS; "monthly" -> 30 * DateUtils.DAY_IN_MILLIS; else -> 7 * DateUtils.DAY_IN_MILLIS }
        if (System.currentTimeMillis() - last < period) return
        if (m.setting("bk_net", "wifi") == "wifi") {
            val cm = app.getSystemService(ConnectivityManager::class.java)!!
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
        }
        if (m.store.get("bk_reminded")?.toLongOrNull()?.let { System.currentTimeMillis() - it < DateUtils.DAY_IN_MILLIS } == true) return
        m.store.put("bk_reminded", System.currentTimeMillis().toString())
        app.notifier.simple(11, app.getString(R.string.backup_reminder_title), app.getString(R.string.backup_reminder_text))
    }
}

/** Великі файли через Google Диск відправника (версія 2). */
object DriveFiles {
    fun sendBig(ctx: Context, chatId: String, file: File, name: String, mime: String) {
        val m = ctx.app.messenger
        val key = ua.lastivka.core.crypto.Crypto.newFileKey(); val iv = ua.lastivka.core.crypto.Crypto.random(12)
        val enc = File(ctx.cacheDir, "big-${System.currentTimeMillis()}.bin")
        file.inputStream().use { i -> javax.crypto.CipherOutputStream(enc.outputStream(), ua.lastivka.core.crypto.Crypto.fileCipher(key, iv, true)).use { i.copyTo(it) } }
        val d = Drive(m.api.http) { GoogleAuth.accessToken(ctx) }
        val id = d.upload(enc, "lastivka-${System.currentTimeMillis()}.bin", appData = false)
        d.shareByLink(id)
        val size = file.length()
        enc.delete()
        val local = File(m.filesDir, "media/big-$id-$name").also { it.parentFile.mkdirs(); file.copyTo(it, true) }
        m.sendPreparedMedia(chatId, MsgKind.FILE, Media(key = ua.lastivka.core.crypto.Crypto.b64(key), iv = ua.lastivka.core.crypto.Crypto.b64(iv), size = size, mime = mime, name = name, drive = id, local = local.absolutePath))
        val pending = m.store.get("drive_out")?.let { JSONObject(it) } ?: JSONObject()
        pending.put(id, System.currentTimeMillis())
        m.store.put("drive_out", pending.toString())
    }

    fun receiveBig(ctx: Context, msg: Message) {
        val m = ctx.app.messenger
        val media = msg.media ?: return
        if (media.drive.isNotEmpty() && media.blob.isEmpty() && !msg.outgoing) {
            m.decryptMediaFrom(msg, Drive.publicDownload(m.api.http, media.drive, BuildInfo.GOOGLE_API_KEY))
            m.confirmDriveDownload(msg)
            return
        }
        // власна копія на Диску (файл прибрано з телефона)
        val map = m.store.get("drive_media")?.let { JSONObject(it) } ?: throw java.io.IOException("not_on_drive")
        val id = map.optString(msg.msgId).ifEmpty { throw java.io.IOException("not_on_drive") }
        m.decryptMediaFrom(msg, Drive(m.api.http) { GoogleAuth.accessToken(ctx) }.download(id))
    }

    /** Друг завантажив файл — стерти його з нашого Диска. */
    fun onDone(ctx: Context, driveId: String) {
        val m = ctx.app.messenger
        try { Drive(m.api.http) { GoogleAuth.accessToken(ctx) }.delete(driveId) } catch (e: Exception) { return }
        val pending = m.store.get("drive_out")?.let { JSONObject(it) } ?: return
        pending.remove(driveId)
        m.store.put("drive_out", pending.toString())
    }
}
