package ua.lastivka.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.lastivka.core.model.Media
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** 12 (ніч), розділ 22.8: архів з текстом і файлами; без «один раз» і без тих, що зникають. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatExportTest {
    @Test fun archiveHasTextAndFilesOnly() {
        val app = RuntimeEnvironment.getApplication() as LastivkaApp
        val m = app.messenger
        val chat = ua.lastivka.core.model.ChatKind.SAVED_ID
        val f = File(app.filesDir, "photo1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        fun add(id: String, ts: Long, text: String, kind: String = MsgKind.TEXT, media: Media? = null, once: Boolean = false, expire: Long = 0) {
            val x = Message(chatId = chat, msgId = id, sender = m.userId, ts = ts, kind = kind, text = text, outgoing = true, status = MsgStatus.SENT, media = media,
                extra = JSONObject().apply { if (once) put("once", true) })
            x.expireAt = expire
            m.store.addMessage(x)
        }
        add("a", 1000, "перший")
        add("b", 2000, "фото", MsgKind.PHOTO, Media(name = "кіт.jpg", local = f.absolutePath))
        add("c", 3000, "таємне", MsgKind.PHOTO, Media(name = "x.jpg", local = f.absolutePath), once = true)
        add("d", 4000, "зникне", expire = System.currentTimeMillis() + 100_000)
        val list = ChatExport.pick(m, chat, 0, Long.MAX_VALUE)
        assertEquals(listOf("a", "b"), list.map { it.msgId })
        val out = ByteArrayOutputStream()
        val r = ChatExport.write(app, m, chat, list, true, out)
        assertEquals(2, r.messages); assertEquals(1, r.files)
        val names = ArrayList<String>(); var text = ""
        ZipInputStream(out.toByteArray().inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; names.add(e.name); if (e.name.endsWith(".txt")) text = z.readBytes().toString(Charsets.UTF_8) } }
        assertEquals(listOf("розмова.txt", "files/кіт.jpg"), names)
        assertTrue(text.contains("перший")); assertTrue(text.contains("files/кіт.jpg"))
        assertFalse(text.contains("таємне")); assertFalse(text.contains("зникне"))
    }
}
