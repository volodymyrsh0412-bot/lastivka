package ua.lastivka.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import ua.lastivka.core.model.Message
import java.io.File

/**
 * «Поділитися» (Б3): у Ластівці кільком чатам одразу (можна дописати текст), в іншу програму
 * (перший раз попереджаємо, що там може не бути такого захисту) або скопіювати текст.
 */
object Share {
    fun open(a: BaseActivity, msg: Message) {
        val items = mutableListOf(a.getString(R.string.share_in_app), a.getString(R.string.share_other_app))
        if (msg.text.isNotEmpty()) items.add(a.getString(R.string.share_copy))
        a.choose(a.getString(R.string.share), items) { i ->
            when (i) {
                0 -> inApp(a, msg)
                1 -> otherApp(a, msg)
                2 -> copy(a, msg.text)
            }
        }
    }

    fun inApp(a: BaseActivity, msg: Message) {
        // Зб. 10: кілька акаунтів — спершу вибрати, з якого надіслати.
        val accs = a.app.readyMessengers()
        if (accs.size > 1) {
            a.choose(a.getString(R.string.share_from_account), accs.map { (slot, _) -> a.app.accountName(slot) + if (slot == a.app.current) ", " + a.getString(R.string.account_selected) else "" }) { i -> inAppFrom(a, msg, accs[i].second) }
            return
        }
        inAppFrom(a, msg, a.app.messenger)
    }

    private fun inAppFrom(a: BaseActivity, msg: Message, m: ua.lastivka.core.Messenger) {
        val chats = m.chatList().filter { it.id != msg.chatId }
        if (chats.isEmpty()) { a.info(a.getString(R.string.share), a.getString(R.string.no_chats)); return }
        a.pickMany(a.getString(R.string.share_pick), chats.map { it.title }, a.getString(R.string.next)) { picked ->
            if (picked.isEmpty()) return@pickMany
            a.askLine(a.getString(R.string.share), a.getString(R.string.share_add_text), a.getString(R.string.send)) { extra ->
                a.bg {
                    for (i in picked) {
                        val to = chats[i].id
                        try {
                            m.forward(msg, to)
                            if (extra.isNotEmpty()) m.sendText(to, extra)
                        } catch (e: Exception) { }
                    }
                }
                ChatSounds.play(a, "sent")
                a.toast(a.getString(R.string.share_done, picked.size))
            }
        }
    }

    fun otherApp(a: BaseActivity, msg: Message) {
        val m = a.app.messenger
        val go = {
            if (msg.media == null) {
                a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg.text), a.getString(R.string.share)))
            } else a.task({ m.downloadMedia(msg) }, { f: File ->
                // Копія у спільній теці програми, щоб інша програма могла прочитати файл.
                val out = File(a.filesDir, "share/" + (msg.media?.name?.ifEmpty { null } ?: "file")).apply { parentFile?.mkdirs() }
                f.copyTo(out, overwrite = true)
                val i = Intent(Intent.ACTION_SEND).setType(msg.media?.mime ?: "*/*")
                    .putExtra(Intent.EXTRA_STREAM, FilesProvider.uri(a, out)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (msg.text.isNotEmpty()) i.putExtra(Intent.EXTRA_TEXT, msg.text)
                a.startActivity(Intent.createChooser(i, a.getString(R.string.share)))
            })
        }
        if (m.settingBool("share_warned", false)) go()
        else a.confirm(a.getString(R.string.share_warn_title), a.getString(R.string.share_warn), a.getString(R.string.next)) { m.setSetting("share_warned", "1"); go() }
    }

    fun copy(a: Activity, text: String) {
        if (text.isEmpty()) { a.info(a.getString(R.string.share), a.getString(R.string.nothing_to_copy)); return }
        a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Ластівка", text))
        android.widget.Toast.makeText(a, a.getString(R.string.copied), android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Швидкі відповіді (Б10): «Так», «Ні», «Передзвоню», «Я вдома» і свої. Зберігаються в налаштуваннях через «|». */
object QuickReplies {
    fun list(a: android.content.Context): List<String> {
        val m = a.app.messenger
        val s = m.setting("quick_replies", a.getString(R.string.quick_default))
        return s.split("|").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun save(a: android.content.Context, items: List<String>) {
        a.app.messenger.setSetting("quick_replies", items.joinToString("|") { it.replace("|", "/") })
    }
}
