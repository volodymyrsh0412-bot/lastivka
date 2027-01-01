package ua.lastivka.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Bundle
import android.os.Process
import android.text.format.DateUtils
import android.widget.LinearLayout
import ua.lastivka.core.model.MsgKind
import java.io.File

/**
 * Інтернет, який витратила Ластівка (В4). Android рахує байти програми від увімкнення телефона;
 * різницю між замірами записуємо до Wi‑Fi або мобільного — за тим, яка мережа зараз. Тому «приблизно».
 */
object DataUsage {
    private var lastTotal = -1L

    fun sample(ctx: Context) {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid); val tx = TrafficStats.getUidTxBytes(uid)
        if (rx < 0 || tx < 0) return // телефон не рахує
        val total = rx + tx
        val m = ctx.app.messenger
        if (lastTotal < 0 || total < lastTotal) { lastTotal = total; if (m.setting("du_since", "0") == "0") m.setSetting("du_since", System.currentTimeMillis().toString()); return }
        val delta = total - lastTotal
        lastTotal = total
        if (delta <= 0) return
        val key = if (onMobile(ctx)) "du_mobile" else "du_wifi"
        m.setSetting(key, (m.setting(key, "0").toLongOrNull() ?: 0L) + delta)
    }

    private fun onMobile(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun reset(ctx: Context) {
        val m = ctx.app.messenger
        m.setSetting("du_wifi", "0"); m.setSetting("du_mobile", "0"); m.setSetting("du_since", System.currentTimeMillis().toString())
    }
}

/** Пам'ять на телефоні (В1–В4): скільки займає, тимчасові файли, великі файли, інтернет. */
class StorageActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.storage_title)) {} }
    override fun onResume() { super.onResume(); build() }

    private fun sz(b: Long) = Attachments.size(this, b)

    private fun dirSize(f: File): Long = if (!f.exists()) 0 else if (f.isFile) f.length() else (f.listFiles() ?: emptyArray()).sumOf { dirSize(it) }

    private fun cacheDirs() = listOf(cacheDir, File(filesDir, "share"), externalCacheDir).filterNotNull()

    private fun build() {
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.loading), 17))
        task({
            val all = m.store.allMessages()
            val byType = LinkedHashMap<String, Long>()
            val byChat = HashMap<String, Long>()
            var text = 0L
            val files = ArrayList<Pair<ua.lastivka.core.model.Message, Long>>()
            for (x in all) {
                text += x.text.length * 2L + 200
                val f = x.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.exists() } ?: continue
                val len = f.length()
                byType[x.kind] = (byType[x.kind] ?: 0) + len
                byChat[x.chatId] = (byChat[x.chatId] ?: 0) + len
                files.add(x to len)
            }
            Triple(Triple(text, byType, byChat), files.sortedByDescending { it.second }, cacheDirs().sumOf { dirSize(it) })
        }, { (sums, files, cache) -> show(sums.first, sums.second, sums.third, files, cache) })
    }

    private fun show(text: Long, byType: Map<String, Long>, byChat: Map<String, Long>, files: List<Pair<ua.lastivka.core.model.Message, Long>>, cache: Long) {
        body.removeAllViews()
        val media = byType.values.sum()
        body.addView(ui.title(getString(R.string.storage_total, sz(text + media + cache)), 20))
        body.addView(ui.text(getString(R.string.storage_by_type), 18))
        body.addView(ui.text(listOf(
            getString(R.string.storage_messages, sz(text)), getString(R.string.storage_voice, sz(byType[MsgKind.VOICE] ?: 0)),
            getString(R.string.storage_photo, sz(byType[MsgKind.PHOTO] ?: 0)), getString(R.string.storage_files, sz(byType[MsgKind.FILE] ?: 0)),
            getString(R.string.storage_video, sz(byType[MsgKind.VIDEO] ?: 0))).joinToString("\n"), 16))
        if (byChat.isNotEmpty()) {
            body.addView(ui.space(8))
            body.addView(ui.text(getString(R.string.storage_by_chat), 18))
            body.addView(ui.text(byChat.entries.sortedByDescending { it.value }.take(10).joinToString("\n") { getString(R.string.storage_chat_row, m.chatTitle(it.key), sz(it.value)) }, 16))
        }
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.cache_clear, sz(cache)), primary = false) {
            task({ for (d in cacheDirs()) d.listFiles()?.forEach { it.deleteRecursively() } }, { toast(getString(R.string.cache_cleared)); build() })
        })
        body.addView(ui.row(getString(R.string.big_files), if (files.isEmpty()) getString(R.string.big_files_none) else sz(files.sumOf { it.second })) { bigFiles(files) })
        // Інтернет
        DataUsage.sample(this)
        body.addView(ui.space(8))
        body.addView(ui.text(getString(R.string.data_usage), 18))
        val since = m.setting("du_since", "0").toLongOrNull() ?: 0L
        body.addView(ui.text(getString(R.string.data_wifi, sz(m.setting("du_wifi", "0").toLongOrNull() ?: 0)) + "\n" +
            getString(R.string.data_mobile, sz(m.setting("du_mobile", "0").toLongOrNull() ?: 0)), 16))
        if (since > 0) body.addView(ui.text(getString(R.string.data_since, DateUtils.formatDateTime(this, since, DateUtils.FORMAT_SHOW_DATE)), 14, p.text2))
        body.addView(ui.flatButton(getString(R.string.data_reset)) { DataUsage.reset(this); build() })
    }

    private fun bigFiles(files: List<Pair<ua.lastivka.core.model.Message, Long>>) {
        if (files.isEmpty()) { info(getString(R.string.big_files), getString(R.string.big_files_none)); return }
        val top = files.take(50)
        choose(getString(R.string.big_files), top.map { (msg, len) -> getString(R.string.big_file_row, msg.media?.name?.ifEmpty { null } ?: m.previewText(msg), sz(len), m.chatTitle(msg.chatId)) }) { i ->
            val msg = top[i].first
            val name = msg.media?.name?.ifEmpty { null } ?: m.previewText(msg)
            val drive = GoogleAuth.connected(this)
            val text = getString(R.string.file_delete_q, name) + if (!drive) "\n\n" + getString(R.string.file_delete_no_drive) else ""
            confirm(getString(R.string.delete), text, getString(R.string.delete)) {
                task({ m.deleteLocalMedia(msg) }, { toast(getString(R.string.file_deleted)); build() })
            }
        }
    }
}
