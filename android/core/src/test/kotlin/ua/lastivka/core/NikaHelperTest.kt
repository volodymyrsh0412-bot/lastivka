package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 12 (ніч), розділ 24: що віддається помічникові Ніка. */
class NikaHelperTest {
    private fun msg(i: Int, text: String = "m$i", expire: Long = 0, extra: JSONObject = JSONObject()) =
        Message(chatId = "c", msgId = "m$i", sender = "u", ts = i.toLong(), kind = MsgKind.TEXT, text = text, expireAt = expire, extra = extra)

    @Test
    fun disappearingAndViewOnceAreNeverShared() {
        assertTrue(NikaHelper.mayShare(msg(1), 0))
        assertFalse(NikaHelper.mayShare(msg(1, expire = 5), 0))
        assertFalse(NikaHelper.mayShare(msg(1), chatTtl = 3600_000))
        assertFalse(NikaHelper.mayShare(msg(1, extra = JSONObject().put("once", true)), 0))
    }

    @Test
    fun contextIsUnreadOrLastFifty() {
        val all = (1..80).map { msg(it) }
        val last = NikaHelper.context(all, -1, 0, { "Оля" }, { it.text })
        assertEquals(50, last.lines().size)
        assertEquals("Оля: m31", last.lines().first())
        val unread = NikaHelper.context(all, 75, 0, { "Оля" }, { it.text })
        assertEquals(5, unread.lines().size)
        assertEquals("Оля: m76", unread.lines().first())
    }

    @Test
    fun contextSkipsWhatMayNotBeShared() {
        val all = listOf(msg(1), msg(2, expire = 9), msg(3, extra = JSONObject().put("once", true)), msg(4, "рядок\nдругий"))
        assertEquals("Я: m1\nЯ: рядок другий", NikaHelper.context(all, -1, 0, { "Я" }, { it.text }))
    }

    @Test
    fun wavIs16kMono() {
        val pcm = ByteArray(48000 * 2) { (it % 7).toByte() } // секунда 48 кГц
        val wav = NikaHelper.wav16k(pcm, 48000)
        assertEquals(44 + 16000 * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4)); assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(16000, (wav[24].toInt() and 0xff) or ((wav[25].toInt() and 0xff) shl 8))
        assertEquals(44 + 10, NikaHelper.wav16k(ByteArray(10), 16000).size)
    }
}
