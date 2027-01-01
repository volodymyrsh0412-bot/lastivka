package ua.lastivka.core

import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.net.Api
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Доповнення 1 до завдання 12: межа місця на телефоні. Межу рахує програма, ядро лише питає її перед самостійним завантаженням. */
class SpaceTest {
    private val server = System.getProperty("lastivka.server").orEmpty()

    private fun phone(name: String): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        return Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files")).also { it.register(name) }
    }

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty(), "сервер не запущено") }

    @Test fun limitStopsAutoDownloadButNotMessages() {
        val a = phone("Оля"); val b = phone("Богдан")
        val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts()
        var full = true
        var saved = 0L
        b.mayAutoDownload = { m -> !full || (m.kind == MsgKind.VOICE && (m.media?.size ?: 0) < 1_000_000) }
        b.onMediaSaved = { saved += it }
        val photo = File.createTempFile("foto", ".jpg").apply { writeBytes(ByteArray(120_000) { (it * 3 % 256).toByte() }) }
        val voice = File.createTempFile("hol", ".m4a").apply { writeBytes(ByteArray(40_000) { (it % 9).toByte() }) }
        // Межу досягнуто: фото саме не завантажується, текст і підпис приходять, коротке голосове — завантажується.
        a.sendMedia(b.userId, MsgKind.PHOTO, photo, "image/jpeg", "foto.jpg", caption = "Наш сад")
        a.sendText(b.userId, "Текст приходить")
        a.sendMedia(b.userId, MsgKind.VOICE, voice, "audio/mp4", "h.m4a", durationMs = 3000)
        b.sync()
        val p1 = b.messages(a.userId).last { it.kind == MsgKind.PHOTO }
        assertEquals("Наш сад", p1.text)
        assertEquals("", p1.media!!.local)
        assertTrue(b.messages(a.userId).any { it.text == "Текст приходить" })
        val v = b.messages(a.userId).last { it.kind == MsgKind.VOICE }
        assertTrue(File(v.media!!.local).exists())
        assertEquals(40_000L, saved)
        // Людина сама натиснула «Завантажити» — файл завантажується.
        assertTrue(b.downloadMedia(p1).exists())
        // Місце звільнили — нові фото знову завантажуються самі; нічого з уже завантаженого не зникло.
        full = false
        a.sendMedia(b.userId, MsgKind.PHOTO, photo, "image/jpeg", "foto2.jpg")
        b.sync()
        val p2 = b.messages(a.userId).last { it.kind == MsgKind.PHOTO }
        assertTrue(File(p2.media!!.local).exists())
        assertTrue(File(v.media!!.local).exists() && File(b.messages(a.userId).first { it.kind == MsgKind.PHOTO }.media!!.local).exists())
    }
}
