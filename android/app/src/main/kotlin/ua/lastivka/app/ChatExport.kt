package ua.lastivka.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import ua.lastivka.core.Messenger
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/*
 * 12 (ніч), розділ 22.8. «Зберегти розмову у файл»: один архів — розмова.txt (час, ім'я, текст) і папка files з файлами.
 * Файл не зашифрований, людину про це попереджаємо. Без «переглянути один раз» і без повідомлень, що зникають.
 */
object ChatExport {
    const val REQ = 31

    /** Що потрапить в архів: лише звичайні, не видалені, без «один раз» і без тих, що зникають. */
    fun pick(m: Messenger, chatId: String, from: Long, to: Long): List<Message> {
        val chatTtl = m.store.chat(chatId)?.ttl ?: 0
        if (chatTtl > 0) return emptyList()
        return m.messages(chatId).filter { x ->
            x.ts in from..to && !x.deleted && x.kind != MsgKind.UNDECRYPTABLE && x.expireAt <= 0 && !x.extra.optBoolean("once")
        }
    }

    class Result(val messages: Int, val files: Int)

    fun write(ctx: Context, m: Messenger, chatId: String, list: List<Message>, withFiles: Boolean, out: OutputStream): Result {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val used = HashSet<String>()
        var files = 0
        ZipOutputStream(out).use { z ->
            val sb = StringBuilder()
            sb.append(m.chatTitle(chatId)).append("\r\n\r\n")
            val toAdd = ArrayList<Pair<String, File>>()
            for (x in list) {
                val who = when { x.kind == MsgKind.SYSTEM -> ""; x.outgoing -> m.myName; else -> m.senderName(x.chatId, x.sender) }
                val line = StringBuilder(fmt.format(Date(x.ts))).append(", ").append(if (who.isEmpty()) "—" else who).append(": ")
                val text = when (x.kind) {
                    MsgKind.TEXT, MsgKind.SYSTEM -> x.text
                    MsgKind.POLL, MsgKind.TODO, MsgKind.CONTACT, MsgKind.LOCATION -> m.previewText(x) + if (x.kind == MsgKind.LOCATION) " " + x.text else ""
                    else -> m.previewText(x)
                }
                line.append(text)
                val md = x.media
                if (withFiles && md != null) {
                    val f = md.local.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.isFile }
                    val base = (md.name.ifEmpty { f?.name ?: x.msgId }).replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    if (f != null) {
                        var name = "files/$base"; var k = 2
                        while (!used.add(name)) { name = "files/" + base.substringBeforeLast('.') + " ($k)" + (if (base.contains('.')) "." + base.substringAfterLast('.') else ""); k++ }
                        toAdd.add(name to f)
                        line.append(" ").append(ctx.getString(R.string.export_file_line, name))
                    } else line.append(" ").append(ctx.getString(R.string.export_file_missing, base))
                }
                sb.append(line.toString().replace("\n", "\r\n    ")).append("\r\n")
            }
            z.putNextEntry(ZipEntry(ctx.getString(R.string.export_txt_name)))
            z.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            z.write(sb.toString().toByteArray(Charsets.UTF_8)); z.closeEntry()
            for ((name, f) in toAdd) { z.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry(); files++ }
        }
        return Result(list.size, files)
    }

    // ---------- екран: період, з файлами чи без, попередження, куди зберегти

    private var pending: Triple<String, List<Message>, Boolean>? = null

    fun start(a: BaseActivity, chatId: String) {
        val periods = listOf(a.getString(R.string.export_all), a.getString(R.string.export_week), a.getString(R.string.export_month), a.getString(R.string.export_period))
        a.choose(a.getString(R.string.export_title), periods) { i ->
            val now = System.currentTimeMillis()
            when (i) {
                0 -> options(a, chatId, 0, now)
                1 -> options(a, chatId, now - 7 * 86_400_000L, now)
                2 -> options(a, chatId, now - 30 * 86_400_000L, now)
                else -> day(a, a.getString(R.string.export_from), now - 7 * 86_400_000L) { from ->
                    day(a, a.getString(R.string.export_to), now) { to -> options(a, chatId, from, to + 86_400_000L - 1) }
                }
            }
        }
    }

    private fun day(a: BaseActivity, title: String, start: Long, done: (Long) -> Unit) {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = start }
        android.app.DatePickerDialog(a, { _, y, mo, d ->
            done(java.util.Calendar.getInstance().apply { set(y, mo, d, 0, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis)
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).apply { setTitle(title) }.show()
    }

    private fun options(a: BaseActivity, chatId: String, from: Long, to: Long) {
        val list = pick(a.m, chatId, from, to)
        if (list.isEmpty()) { a.info(a.getString(R.string.export_title), a.getString(R.string.export_nothing)); return }
        val withFiles = a.ui.check(a.getString(R.string.export_files), false) {}
        android.app.AlertDialog.Builder(a).setTitle(R.string.export_title)
            .setView(a.ui.vertical(20).apply { addView(a.ui.text(a.getString(R.string.export_warn), 16)); addView(withFiles) })
            .setPositiveButton(R.string.export_go) { _, _ ->
                pending = Triple(chatId, list, withFiles.isChecked)
                val name = "lastivka-" + a.m.chatTitle(chatId).replace(Regex("[\\\\/:*?\"<>|]"), "_").take(40) + "-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".zip"
                try { a.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), REQ) }
                catch (e: Exception) { pending = null }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** Людина вибрала, куди зберегти. */
    fun onResult(a: BaseActivity, uri: Uri) {
        val (chatId, list, withFiles) = pending ?: return
        pending = null
        a.toast(a.getString(R.string.export_working))
        a.task({ a.contentResolver.openOutputStream(uri)!!.use { write(a, a.m, chatId, list, withFiles, it) } }, { r ->
            val t = a.getString(R.string.export_done, r.messages, r.files); a.toast(t); a.say(t)
        })
    }
}
