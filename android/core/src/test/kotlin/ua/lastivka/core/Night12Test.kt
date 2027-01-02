package ua.lastivka.core

import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.net.Api
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 12 (ніч), розділ 22: список справ, нотатка про людину, хештеги — проти справжнього сервера на цьому комп'ютері. */
class Night12Test {
    private val server = System.getProperty("lastivka.server").orEmpty()

    private fun phone(name: String): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        return Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files")).also { it.register(name) }
    }

    private fun friends(a: Messenger, b: Messenger) {
        val inv = a.createInvite(); b.acceptInvite(inv.code)
        a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts(); b.sync(); a.sync()
    }

    @Test fun todoMarksAreNotLost() {
        if (server.isEmpty()) return
        val a = phone("Оля"); val b = phone("Ігор"); friends(a, b)
        val sent = a.sendTodo(b.userId, "Покупки", listOf("Молоко", "Хліб", "Яйця"))
        b.sync()
        val bm = b.store.message(a.userId, sent.msgId)!!
        assertEquals(MsgKind.TODO, bm.kind); assertEquals("Покупки", bm.text)
        assertEquals(listOf("Молоко", "Хліб", "Яйця"), b.todoItems(bm).map { it.text })
        // Двоє позначили різні пункти одночасно — обидві позначки лишаються в обох.
        val am = a.store.message(b.userId, sent.msgId)!!
        a.todoMark(am, "i0", true); b.todoMark(bm, "i1", true)
        a.sync(); b.sync()
        for ((m, chat) in listOf(a to b.userId, b to a.userId)) {
            val it = m.todoItems(m.store.message(chat, sent.msgId)!!)
            assertTrue(it[0].done && it[1].done && !it[2].done, "позначки в ${m.myName}")
            assertEquals(a.userId, it[0].by); assertEquals(b.userId, it[1].by)
        }
        // Додали пункт — з'явився в обох.
        assertTrue(b.todoAdd(b.store.message(a.userId, sent.msgId)!!, "Сир"))
        a.sync()
        assertEquals("Сир", a.todoItems(a.store.message(b.userId, sent.msgId)!!).last().text)
    }

    @Test fun onlyAuthorMarks() {
        if (server.isEmpty()) return
        val a = phone("Оля"); val b = phone("Ігор"); friends(a, b)
        val sent = a.sendTodo(b.userId, "Справи", listOf("Подзвонити"), who = "author", add = false)
        b.sync()
        val bm = b.store.message(a.userId, sent.msgId)!!
        assertFalse(b.todoMayMark(bm)); assertFalse(b.todoMayAdd(bm))
        b.todoMark(bm, "i0", true)
        a.sync()
        assertFalse(a.todoItems(a.store.message(b.userId, sent.msgId)!!)[0].done)
    }

    @Test fun sameItemLaterWins() {
        val a = Messenger(MemoryStore(), Api("http://127.0.0.1:9"), Crypto.random(32), Files.createTempDirectory("l").toFile())
        val m = ua.lastivka.core.model.Message(chatId = "c", msgId = "m", sender = "x", ts = 1, kind = MsgKind.TODO, text = "t",
            extra = org.json.JSONObject().put("items", org.json.JSONArray().put(org.json.JSONObject().put("id", "i0").put("x", "Молоко"))).put("st", org.json.JSONObject()))
        val f = Messenger::class.java.getDeclaredMethod("applyTodoMark", ua.lastivka.core.model.Message::class.java, String::class.java, Boolean::class.javaPrimitiveType, String::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
        assertTrue(f.invoke(a, m, "i0", true, "u1", 200L) as Boolean)
        assertFalse(f.invoke(a, m, "i0", false, "u2", 100L) as Boolean)   // старіше — не перебиває
        assertTrue(a.todoItems(m)[0].done)
        assertTrue(f.invoke(a, m, "i0", false, "u2", 300L) as Boolean)
        assertFalse(a.todoItems(m)[0].done)
    }

    @Test fun hashtagsAndNote() {
        assertEquals(listOf("#ремонт", "#Дача_2027"), Hashtags.find("Новини #ремонт і #Дача_2027, не #ремонт ще раз; a#b ні"))
        assertTrue(Hashtags.find("колір #123").isNotEmpty())
        val a = Messenger(MemoryStore(), Api("http://127.0.0.1:9"), Crypto.random(32), Files.createTempDirectory("l").toFile())
        a.setPersonNote("u1", "  любить каву  ")
        assertEquals("любить каву", a.personNote("u1"))
        a.setPersonNote("u1", "")
        assertEquals("", a.personNote("u1"))
    }
}

class TextFormatTest {
    @Test fun cleanAndReadable() {
        val f = org.json.JSONArray().put(org.json.JSONArray().put(0).put(4).put("b")).put(org.json.JSONArray().put(10).put(15).put("h"))
            .put(org.json.JSONArray().put(3).put(99).put("b")).put(org.json.JSONArray().put(1).put(2).put("x"))
        val c = TextFormat.clean(f, 20)!!
        assertEquals(2, c.length())
        assertEquals("Привіт, я схований текст. Кінець", TextFormat.readable("Привіт, я тайна1. Кінець", org.json.JSONArray().put(org.json.JSONArray().put(10).put(16).put("h")), "схований текст"))
        assertTrue(TextFormat.hasHidden(c))
        assertEquals(listOf("Перше речення.", "Друге? Ні.").first(), TextFormat.sentences("Перше речення. Друге? Ні.").first())
        assertEquals(3, TextFormat.sentences("Перше речення. Друге? Ні.").size)
    }

    @Test fun formatAndQuoteTravel() {
        val server = System.getProperty("lastivka.server").orEmpty(); if (server.isEmpty()) return
        fun phone(n: String) = Messenger(ua.lastivka.core.store.MemoryStore(), ua.lastivka.core.net.Api(server), ua.lastivka.core.crypto.Crypto.random(32), java.nio.file.Files.createTempDirectory("l").toFile()).also { it.register(n) }
        val a = phone("А"); val b = phone("Б")
        val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts(); b.sync(); a.sync()
        val first = a.sendText(b.userId, "Перше. Друге.")
        b.sync()
        val fmt = org.json.JSONArray().put(org.json.JSONArray().put(0).put(3).put("b")).put(org.json.JSONArray().put(5).put(10).put("h"))
        val r = b.sendText(a.userId, "так, тайна", replyTo = first.msgId, fmt = fmt, quote = "Друге.")
        a.sync()
        val got = a.store.message(b.userId, r.msgId)!!
        assertEquals(2, got.extra.getJSONArray("fmt").length()); assertEquals("Друге.", got.extra.optString("rq"))
        assertEquals("так, схований текст", TextFormat.readable(got.text, got.extra.optJSONArray("fmt"), "схований текст"))
    }
}

class BirthdayTest {
    @Test fun friendsOnlyAndNobody() {
        val server = System.getProperty("lastivka.server").orEmpty(); if (server.isEmpty()) return
        fun phone(n: String) = Messenger(ua.lastivka.core.store.MemoryStore(), ua.lastivka.core.net.Api(server), ua.lastivka.core.crypto.Crypto.random(32), java.nio.file.Files.createTempDirectory("l").toFile()).also { it.register(n) }
        val a = phone("Олена"); val b = phone("Ігор")
        val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts(); b.sync(); a.sync()
        a.setMyBirthday(5, 3, 0, "nobody"); b.sync()
        assertEquals(null, b.birthdayOf(a.userId))
        a.setMyBirthday(5, 3, 0, "friends"); b.sync()
        assertEquals(Triple(5, 3, 0), b.birthdayOf(a.userId))
        assertEquals(listOf("Олена"), b.birthdaysOn(5, 3, false).map { it.name })
        a.setMyBirthday(5, 3, 0, "nobody"); b.sync()
        assertEquals(null, b.birthdayOf(a.userId))
    }
}

class ViewOnceTest {
    @Test fun goneOnBothSidesAndNotForwarded() {
        val server = System.getProperty("lastivka.server").orEmpty(); if (server.isEmpty()) return
        fun phone(n: String) = Messenger(ua.lastivka.core.store.MemoryStore(), ua.lastivka.core.net.Api(server), ua.lastivka.core.crypto.Crypto.random(32), java.nio.file.Files.createTempDirectory("l").toFile()).also { it.register(n) }
        val a = phone("А"); val b = phone("Б")
        val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts(); b.sync(); a.sync()
        val src = java.io.File.createTempFile("pic", ".jpg").apply { writeBytes(ByteArray(2000) { it.toByte() }) }
        val sent = a.sendMedia(b.userId, ua.lastivka.core.model.MsgKind.PHOTO, src, "image/jpeg", "p.jpg", once = true)
        b.sync()
        val bm = b.store.message(a.userId, sent.msgId)!!
        assertEquals(ua.lastivka.core.model.MsgKind.PHOTO, bm.kind); assertTrue(b.isOnce(bm))
        assertEquals(null, b.forward(bm, b.userId))
        val f = b.downloadMedia(bm); assertTrue(f.exists())
        b.onceViewed(b.store.message(a.userId, sent.msgId)!!)
        assertFalse(f.exists())
        assertTrue(b.onceOpened(b.store.message(a.userId, sent.msgId)!!))
        a.sync()
        val am = a.store.message(b.userId, sent.msgId)!!
        assertTrue(a.onceOpened(am)); assertEquals(null, am.media)
        // У копію не потрапляє.
        assertTrue(Backup.mediaForDrive(b, Backup.Options(true, true, true, true)).none { it.msgId == sent.msgId })
    }
}

class LiveLocationTest {
    @Test fun distance() {
        // Київ, Майдан — Софійська площа: приблизно 550 м.
        val d = Geo.meters(50.4501, 30.5234, 50.4535, 30.5165)
        assertTrue(d in 500.0..650.0, "$d")
    }

    @Test fun updatesAndStop() {
        val server = System.getProperty("lastivka.server").orEmpty(); if (server.isEmpty()) return
        fun phone(n: String) = Messenger(ua.lastivka.core.store.MemoryStore(), ua.lastivka.core.net.Api(server), ua.lastivka.core.crypto.Crypto.random(32), java.nio.file.Files.createTempDirectory("l").toFile()).also { it.register(n) }
        val a = phone("А"); val b = phone("Б")
        val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync(); a.refreshContacts(); b.refreshContacts(); b.sync(); a.sync()
        val sent = a.sendLive(b.userId, 50.45, 30.52, 10f, 15)
        b.sync()
        assertTrue(b.liveActive(b.store.message(a.userId, sent.msgId)!!))
        Thread.sleep(5)
        a.liveUpdate(a.store.message(b.userId, sent.msgId)!!, 50.46, 30.53, 8f)
        b.sync()
        assertEquals(50.46, b.store.message(a.userId, sent.msgId)!!.extra.getDouble("lat"), 1e-9)
        a.liveStop(a.store.message(b.userId, sent.msgId)!!)
        b.sync()
        assertFalse(b.liveActive(b.store.message(a.userId, sent.msgId)!!))
        assertTrue(a.myLive().isEmpty())
    }
}
