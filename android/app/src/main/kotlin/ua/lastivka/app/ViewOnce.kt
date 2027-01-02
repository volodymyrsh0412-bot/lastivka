package ua.lastivka.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.VideoView
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File

/** 12 (ніч), розділ 22.3: «Переглянути один раз». Знімок екрана заборонено (FLAG_SECURE), після закриття файл зникає в обох. */
object ViewOnce {
    const val REQ_PICK = 32
    var pickFor: String? = null

    /** Відправник: попередження, потім вибір фото чи відео. */
    fun startPick(a: ChatActivity, chatId: String, isGroup: Boolean) {
        if (isGroup || chatId == ua.lastivka.core.model.ChatKind.SAVED_ID) { a.info(a.getString(R.string.once_attach), a.getString(R.string.once_only_direct)); return }
        android.app.AlertDialog.Builder(a).setTitle(R.string.once_attach).setMessage(R.string.once_warn)
            .setPositiveButton(R.string.once_go) { _, _ ->
                pickFor = chatId
                a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*")), REQ_PICK)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** Подвійний дотик на такому повідомленні. true — оброблено тут. */
    fun onOpen(a: BaseActivity, msg: Message): Boolean {
        if (!a.m.isOnce(msg)) return false
        when {
            a.m.onceOpened(msg) -> a.info(a.getString(R.string.once_done_desc), a.getString(R.string.once_gone))
            msg.outgoing -> a.info(a.getString(R.string.once_attach), a.getString(R.string.once_sender))
            else -> a.confirm(a.getString(R.string.once_view), a.getString(R.string.once_open_q), a.getString(R.string.once_view)) {
                a.task({ a.m.downloadMedia(msg) }, { f -> a.startActivity(Intent(a, ViewOnceActivity::class.java).putExtra("chat", msg.chatId).putExtra("msg", msg.msgId).putExtra("file", f.absolutePath)) })
            }
        }
        return true
    }

    fun describe(a: BaseActivity, msg: Message, base: String): String = when {
        a.m.onceOpened(msg) -> a.getString(R.string.once_done_desc)
        else -> a.getString(R.string.once_desc, base)
    }
}

class ViewOnceActivity : BaseActivity() {
    private var msg: Message? = null
    private var player: android.media.MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Знімок екрана й запис екрана в Ластівці заборонено.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val chat = intent.getStringExtra("chat") ?: run { finish(); return }
        msg = m.store.message(chat, intent.getStringExtra("msg") ?: "") ?: run { finish(); return }
        val file = File(intent.getStringExtra("file") ?: "")
        val body = screen(getString(R.string.once_view)) {}
        val x = msg!!
        when (x.kind) {
            MsgKind.PHOTO -> body.addView(ImageView(this).apply {
                setImageBitmap(Attachments.thumb(file, resources.displayMetrics.widthPixels)); adjustViewBounds = true
                contentDescription = getString(R.string.once_photo_desc, x.text)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            MsgKind.VIDEO -> body.addView(VideoView(this).apply { setVideoURI(Uri.fromFile(file)); setOnPreparedListener { it.start() } },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(360)))
            MsgKind.VOICE -> {
                body.addView(ui.text(getString(R.string.once_voice_title), 18))
                player = try { android.media.MediaPlayer().apply { setDataSource(file.absolutePath); prepare(); start() } } catch (e: Exception) { null }
            }
        }
        if (x.text.isNotEmpty() && x.kind != MsgKind.PHOTO) body.addView(ui.text(x.text))
        body.addView(ui.button(getString(R.string.once_close)) { finish() })
    }

    override fun onDestroy() {
        try { player?.stop(); player?.release() } catch (e: Exception) { }
        // Закрили екран (кнопкою, «Назад» чи вийшли з програми) — більше не відкриється.
        msg?.let { x -> if (!isChangingConfigurations) { val mm = m; app.pool.execute { try { mm.onceViewed(x); mm.flushOutboxQuietly() } catch (e: Exception) { } } } }
        super.onDestroy()
    }
}
