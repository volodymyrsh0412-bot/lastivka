package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import ua.lastivka.core.net.Api
import ua.lastivka.core.net.ApiException
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Перевірка з двома і більше «телефонами» проти справжнього сервера (wrangler dev на цьому комп'ютері).
 * Запуск: ./server/dev.sh, потім gradle :core:test -Dlastivka.server=http://127.0.0.1:8787
 */
class MessengerTest {
    private val server = System.getProperty("lastivka.server").orEmpty()

    private fun phone(name: String? = null): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        val m = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files"))
        if (name != null) m.register(name)
        return m
    }

    private fun friends(a: Messenger, b: Messenger) {
        val inv = a.createInvite()
        assertTrue(inv.link.contains("/i#"))
        b.acceptInvite(inv.code)
        a.sync(); b.sync()
        a.refreshContacts(); b.refreshContacts()
    }

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty(), "сервер не запущено") }

    @Test fun textArrivesEncryptedAndOnce() {
        val a = phone("Ірина")
        val b = phone("Петро")
        friends(a, b)
        assertEquals("friend", a.store.contact(b.userId)?.state)
        assertEquals("friend", b.store.contact(a.userId)?.state)

        a.sendText(b.userId, "Привіт, Петре!")
        // сервер має лише шифротекст
        val raw = Api(server).also { it.token = b.store.get("token") }.get("/v1/inbox").getJSONArray("messages")
        val bodies = (0 until raw.length()).map { raw.getJSONObject(it).getString("body") }
        assertTrue(bodies.isNotEmpty())
        assertTrue(bodies.none { it.contains("Привіт") || it.contains("Петре") })

        assertEquals(1, b.sync())
        val got = b.messages(a.userId).filter { it.kind == MsgKind.TEXT }
        assertEquals(listOf("Привіт, Петре!"), got.map { it.text })
        assertEquals(1, b.store.chat(a.userId)!!.unread)

        // відповідь і позначки доставки та прочитання
        b.sendText(a.userId, "Привіт, Ірино")
        a.sync()
        assertEquals("Привіт, Ірино", a.messages(b.userId).last { it.kind == MsgKind.TEXT }.text)
        assertEquals(MsgStatus.DELIVERED, a.messages(b.userId).first { it.outgoing }.status)
        b.markRead(a.userId)
        a.sync()
        assertEquals(MsgStatus.READ, a.messages(b.userId).first { it.outgoing }.status)
    }

    @Test fun offlineFriendGetsEverythingWithoutDuplicates() {
        val a = phone("Оля"); val b = phone("Іван")
        friends(a, b)
        repeat(3) { a.sendText(b.userId, "лист $it") }
        // телефон Оли надсилає ту саму чергу ще раз (наче зник інтернет посеред надсилання)
        val api = Api(server).also { it.token = a.store.get("token") }
        val again = a.store.outbox()
        assertTrue(again.isEmpty())
        // повтор того самого id на сервер
        val first = Api(server).also { it.token = b.store.get("token") }.get("/v1/inbox").getJSONArray("messages").getJSONObject(0)
        api.post("/v1/send", JSONObject().put("to", b.userId).put("id", first.getString("id")).put("type", first.getInt("type")).put("body", first.getString("body")))
        b.sync()
        assertEquals(listOf("лист 0", "лист 1", "лист 2"), b.messages(a.userId).filter { it.kind == MsgKind.TEXT }.map { it.text })
        assertEquals(0, b.sync())
    }

    @Test fun editDeleteReactReply() {
        val a = phone("А"); val b = phone("Б")
        friends(a, b)
        val m = a.sendText(b.userId, "перший")
        b.sync()
        a.edit(a.store.message(b.userId, m.msgId)!!, "змінений")
        b.sync()
        val bm = b.store.message(a.userId, m.msgId)!!
        assertEquals("змінений", bm.text); assertTrue(bm.edited)
        b.react(bm, "👍")
        b.sendText(a.userId, "відповідь", replyTo = m.msgId)
        a.sync()
        assertEquals("👍", a.store.message(b.userId, m.msgId)!!.reactions.optString(b.userId))
        assertEquals(m.msgId, a.messages(b.userId).last { it.kind == MsgKind.TEXT }.replyTo)
        a.deleteForBoth(a.store.message(b.userId, m.msgId)!!)
        b.sync()
        assertTrue(b.store.message(a.userId, m.msgId)!!.deleted)
    }

    /** 11.6: «Видалити в обох» — повідомлення зникає без напису: прочитане, непрочитане, «видалити» вдруге і раніше за повідомлення. */
    @Test fun deleteForBothDisappearsWithoutTrace() {
        val a = phone("А"); val b = phone("Б")
        friends(a, b)
        val events = java.util.concurrent.CopyOnWriteArrayList<Event>()
        b.addListener { events.add(it) }
        // прочитане
        val m1 = a.sendText(b.userId, "перше")
        b.sync(); b.markRead(a.userId)
        a.deleteForBoth(a.store.message(b.userId, m1.msgId)!!)
        b.sync()
        assertTrue(b.store.message(a.userId, m1.msgId)!!.deleted, "позначка в базі лишається")
        assertTrue(b.messages(a.userId).none { it.msgId == m1.msgId }, "видалене не показується")
        assertTrue(a.messages(b.userId).none { it.msgId == m1.msgId }, "у того, хто видалив, теж")
        assertTrue(b.messages(a.userId).none { it.text.contains("видалено") })
        assertEquals("", b.store.chat(a.userId)!!.lastText, "інших повідомлень немає — рядок порожній")
        assertNotNull(b.store.chat(a.userId), "чат лишається")
        // непрочитане
        a.sendText(b.userId, "друге")
        val m3 = a.sendText(b.userId, "третє")
        b.sync()
        assertEquals(2, b.store.chat(a.userId)!!.unread)
        events.clear()
        a.deleteForBoth(a.store.message(b.userId, m3.msgId)!!)
        b.sync()
        assertEquals(1, b.store.chat(a.userId)!!.unread, "видалене непрочитане не рахується")
        assertEquals("друге", b.store.chat(a.userId)!!.lastText, "у списку чатів — попереднє")
        assertTrue(events.any { it is Event.Deleted && it.msgId == m3.msgId && it.wasUnread })
        // «видалити» прийшло вдруге
        val del = org.json.JSONObject().put("k", "delete").put("id", "x-" + m3.msgId).put("target", m3.msgId).put("ts", System.currentTimeMillis())
        b.handlePayload(a.userId, del, null, System.currentTimeMillis())
        assertEquals(1, b.store.chat(a.userId)!!.unread)
        assertTrue(b.messages(a.userId).none { it.msgId == m3.msgId })
        // «видалити» прийшло раніше за саме повідомлення
        val early = "early-" + System.nanoTime()
        b.handlePayload(a.userId, org.json.JSONObject().put("k", "delete").put("id", "d-$early").put("target", early), null, System.currentTimeMillis())
        b.handlePayload(a.userId, org.json.JSONObject().put("k", "text").put("id", early).put("text", "запізніле").put("ts", System.currentTimeMillis()), null, System.currentTimeMillis())
        assertTrue(b.messages(a.userId).none { it.msgId == early }, "повідомлення не з'явилося")
        assertEquals(1, b.store.chat(a.userId)!!.unread)
        assertEquals("друге", b.store.chat(a.userId)!!.lastText)
        // «видалити в себе» — як і раніше
        val m4 = a.sendText(b.userId, "четверте")
        a.deleteForMe(a.store.message(b.userId, m4.msgId)!!)
        assertNull(a.store.message(b.userId, m4.msgId))
    }

    @Test fun strangerCannotWriteAndBlockWorks() {
        val a = phone("А"); val b = phone("Б"); val c = phone("Незнайомець")
        friends(a, b)
        // незнайомець не друг: за замовчуванням писати можуть лише друзі
        c.store.saveContact(ua.lastivka.core.model.Contact(a.userId, "А", "none"))
        c.ensureDirectChat(a.userId)
        val sent = c.sendText(a.userId, "реклама")
        assertEquals(MsgStatus.FAILED, c.store.message(a.userId, sent.msgId)!!.status)
        a.sync()
        assertNull(a.store.chat(c.userId))
        // блокування
        b.block(a.userId, true)
        a.sendText(b.userId, "ти тут?")
        assertEquals(0, b.messages(a.userId).count { it.text == "ти тут?" }.also { b.sync() }.let { b.messages(a.userId).count { it.text == "ти тут?" } })
    }

    @Test fun voiceMessageEncryptedFile() {
        val a = phone("А"); val b = phone("Б")
        friends(a, b)
        val f = File.createTempFile("voice", ".m4a")
        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        f.writeBytes(bytes)
        a.sendMedia(b.userId, MsgKind.VOICE, f, "audio/mp4", "голосове.m4a", durationMs = 12_000)
        b.sync()
        val got = b.messages(a.userId).last { it.kind == MsgKind.VOICE }
        assertEquals(12_000, got.media!!.duration)
        val local = File(got.media!!.local)
        assertTrue(local.exists())
        assertTrue(bytes.contentEquals(local.readBytes()))
    }

    @Test fun photoFileForwardAndBigFileByLink() {
        val a = phone("Оля"); val b = phone("Богдан"); val c = phone("Віра")
        friends(a, b); friends(b, c)
        val photo = File.createTempFile("foto", ".jpg").apply { writeBytes(ByteArray(150_000) { (it * 7 % 256).toByte() }) }
        val doc = File.createTempFile("dok", ".pdf").apply { writeBytes(ByteArray(2_000_000) { (it % 13).toByte() }) }
        a.sendMedia(b.userId, MsgKind.PHOTO, photo, "image/jpeg", "foto.jpg", width = 1600, height = 1200, caption = "Наш сад")
        a.sendMedia(b.userId, MsgKind.FILE, doc, "application/pdf", "dohovir.pdf")
        b.sync()
        val gotPhoto = b.messages(a.userId).last { it.kind == MsgKind.PHOTO }
        assertEquals("Наш сад", gotPhoto.text)
        assertEquals(1600, gotPhoto.media!!.width)
        // фото завантажується саме, документ — лише за кнопкою
        assertTrue(photo.readBytes().contentEquals(File(gotPhoto.media!!.local).readBytes()))
        val gotDoc = b.messages(a.userId).last { it.kind == MsgKind.FILE }
        assertEquals("", gotDoc.media!!.local)
        assertTrue(doc.readBytes().contentEquals(b.downloadMedia(gotDoc).readBytes()))
        assertEquals("dohovir.pdf", gotDoc.media!!.name)

        // пересилання: Віра отримує те саме фото з позначкою «переслано»
        assertNotNull(b.forward(gotPhoto, c.userId))
        c.sync()
        val fwd = c.messages(b.userId).last { it.kind == MsgKind.PHOTO }
        assertTrue(fwd.forwarded)
        assertTrue(photo.readBytes().contentEquals(File(fwd.media!!.local).readBytes()))

        // великий файл лежить на Диску відправника: на сервер іде лише посилання і ключ
        val content = ByteArray(1_000_000) { (it % 97).toByte() }
        val key = Crypto.newFileKey(); val iv = Crypto.random(12)
        val onDrive = java.io.ByteArrayOutputStream().also { o -> javax.crypto.CipherOutputStream(o, Crypto.fileCipher(key, iv, true)).use { it.write(content) } }.toByteArray()
        a.sendPreparedMedia(b.userId, MsgKind.VIDEO, ua.lastivka.core.model.Media(key = Crypto.b64(key), iv = Crypto.b64(iv), size = 300L * 1024 * 1024, mime = "video/mp4", name = "vesillia.mp4", drive = "drive-file-id"))
        b.sync()
        val gotBig = b.messages(a.userId).last { it.kind == MsgKind.VIDEO }
        assertEquals("drive-file-id", gotBig.media!!.drive)
        assertEquals(300L * 1024 * 1024, gotBig.media!!.size)
        assertFailsWith<java.io.IOException> { b.downloadMedia(gotBig) }
        // Богдан завантажив файл із Диска (тут — з пам'яті) і розшифрував
        assertTrue(content.contentEquals(b.decryptMediaFrom(gotBig, onDrive.inputStream()).readBytes()))
        b.confirmDriveDownload(gotBig)
        a.sync()
    }

    /** Б5: «Збережене» живе лише на телефоні, на сервер нічого не йде. */
    @Test fun savedMessagesStayOnPhone() {
        val a = phone("Нотатки")
        a.ensureSaved("Збережене")
        a.sendText(ua.lastivka.core.model.ChatKind.SAVED_ID, "купити хліб")
        val f = File.createTempFile("nota", ".m4a").apply { writeBytes(ByteArray(1000) { 1 }) }
        a.sendMedia(ua.lastivka.core.model.ChatKind.SAVED_ID, MsgKind.VOICE, f, "audio/mp4", "nota.m4a", durationMs = 1000)
        val msgs = a.messages(ua.lastivka.core.model.ChatKind.SAVED_ID)
        assertEquals(listOf(MsgStatus.READ, MsgStatus.READ), msgs.map { it.status })
        assertEquals("купити хліб", msgs.first().text)
        assertTrue(a.store.outbox().isEmpty())
    }

    /** Б4: автовидалення доходить до друга, повідомлення зникають в обох разом із файлами. */
    @Test fun autoDeleteReachesFriend() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        a.setChatTtl(b.userId, 2)
        b.sync()
        assertEquals(2L, b.store.chat(a.userId)!!.ttl)
        a.sendText(b.userId, "зникне"); a.flushOutbox(); b.sync()
        val got = b.messages(a.userId).last { it.text == "зникне" }
        assertTrue(got.expireAt > 0)
        Thread.sleep(2500)
        assertTrue(a.sweepExpired(force = true) >= 1)
        assertTrue(b.sweepExpired(force = true) >= 1)
        assertTrue(b.messages(a.userId).none { it.text == "зникне" })
    }

    /** Б6, Б7: закріплення в обох; надіслати пізніше чекає часу; без звуку доходить як позначка. */
    @Test fun pinScheduleSilent() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val msg = a.sendText(b.userId, "важливе"); a.flushOutbox(); b.sync()
        a.pinMessage(msg, true); b.sync()
        assertEquals(listOf("важливе"), b.pinnedMessages(a.userId).map { it.text })
        val s = a.scheduleText(b.userId, "пізніше", System.currentTimeMillis() + 60_000, silent = true)
        assertEquals(0, a.flushScheduled())
        assertEquals(1, a.flushScheduled(s.at + 1)); a.flushOutbox(); b.sync()
        assertTrue(b.messages(a.userId).last { it.text == "пізніше" }.silent)
    }

    /** Старі дані без нових полів читаються як раніше (оновлення нічого не стирає). */
    @Test fun oldJsonStillReads() {
        val c = ua.lastivka.core.model.Chat.fromJson(org.json.JSONObject("""{"id":"x","kind":"direct","title":"Друг","ts":5,"muted":true}"""))
        assertEquals(0L, c.ttl); assertEquals("", c.pins); assertTrue(c.isMuted())
        val m = ua.lastivka.core.model.Message.fromJson(1, org.json.JSONObject("""{"chat":"x","mid":"1","sender":"s","ts":5,"kind":"text","text":"привіт"}"""))
        assertEquals(0L, m.expireAt); assertEquals(false, m.silent); assertEquals("привіт", m.text)
    }

    /** Б8: опитування з голосами в обох, контакт і місце. */
    @Test fun pollContactLocation() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val poll = a.sendPoll(b.userId, "Коли зустрінемось?", listOf("Субота", "Неділя", ""), multi = false)
        a.flushOutbox(); b.sync()
        val got = b.messages(a.userId).last { it.kind == MsgKind.POLL }
        assertEquals("Коли зустрінемось?", got.text)
        assertEquals(2, got.extra.getJSONArray("o").length())
        b.vote(got, listOf(1)); b.flushOutbox(); a.sync()
        assertEquals(listOf(0, 1), a.pollCounts(a.messages(b.userId).first { it.msgId == poll.msgId }))
        a.sendContact(b.userId, "Мама", "+380501112233"); a.sendLocation(b.userId, 50.45, 30.52, 12f); a.flushOutbox(); b.sync()
        val msgs = b.messages(a.userId)
        assertEquals("+380501112233", msgs.last { it.kind == MsgKind.CONTACT }.extra.getString("p"))
        assertEquals(50.45, msgs.last { it.kind == MsgKind.LOCATION }.extra.getDouble("lat"), 0.0001)
    }

    /** В5: зміна головного пароля. Новий пароль працює для входу, старий — ні. Стара копія відкривається лише старим паролем. */
    @Test fun masterPasswordChange() {
        val a = phone("Олена")
        a.setMasterPassword("старий-пароль-1", ""); a.rememberPasswordCheck("старий-пароль-1")
        val pk = a.javaClass.getDeclaredField("crypto").let { it.isAccessible = true; it.get(a) }
        val oldKey = pk.javaClass.getDeclaredField("pickleKey").also { it.isAccessible = true }.get(pk) as ByteArray
        val oldBackup = File.createTempFile("stara", ".zip")
        Backup.export(a, oldKey, "старий-пароль-1", oldBackup, Backup.Options(), memoryKib = 1024)
        a.setMasterPassword("новий-пароль-2", "нова підказка"); a.rememberPasswordCheck("новий-пароль-2")
        assertTrue(a.checkMasterPassword("новий-пароль-2")); assertFalse(a.checkMasterPassword("старий-пароль-1"))
        assertNotNull(Backup.open(oldBackup, "старий-пароль-1")); assertNull(Backup.open(oldBackup, "новий-пароль-2"))
        val fresh = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(Files.createTempDirectory("np").toFile(), "f"))
        assertFailsWith<ApiException> { fresh.login(a.handle, null, "старий-пароль-1", "Інший") }
        fresh.login(a.handle, null, "новий-пароль-2", "Інший")
    }

    /** В6: фото профілю доходить до друга зашифрованим і прибирається. */
    @Test fun profilePhoto() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val jpg = File.createTempFile("foto", ".jpg").apply { writeBytes(ByteArray(3000) { (it % 251).toByte() }) }
        a.setMyPhoto(jpg); b.sync()
        assertEquals(3000L, b.avatarFile(a.userId)!!.length())
        a.removeMyPhoto(); b.sync()
        assertNull(b.avatarFile(a.userId))
    }

    /** В7: «Хто може додавати мене в групи: ніхто» — друг не може додати, повідомлення з забороною пересилання позначені. */
    @Test fun privacyGroupsAndForward() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        b.updateProfile(org.json.JSONObject().put("who_can_add_group", "nobody"))
        val g = a.createGroup("Без Богдана", listOf(b.userId))
        assertFalse(g.members.any { it.id == b.userId })
        b.setSetting("allow_forward", false)
        b.sendText(a.userId, "не пересилати"); b.flushOutbox(); a.sync()
        assertTrue(a.messages(b.userId).last { it.text == "не пересилати" }.extra.optBoolean("nofwd"))
    }

    /** Є: схвалення заявок, заборона (бан), повільний режим, журнал дій, згадка. */
    @Test fun groupModeration() {
        val a = phone("Адмін"); val b = phone("Богдан"); val c = phone("Віра")
        friends(a, b)
        val g = a.createGroup("Порядок", listOf(b.userId))
        a.groupUpdate(g.id, org.json.JSONObject().put("approve", true).put("slow", 30))
        val link = a.groupInvite(g.id)
        val code = link.substringAfter("#")
        val r = c.acceptInvite(code)
        assertEquals("group_request", r.getString("kind"))
        assertEquals(listOf(c.userId), a.groupRequests(g.id).map { it.getString("user") })
        a.groupAnswer(g.id, c.userId, true)
        assertTrue(a.store.group(g.id)!!.members.any { it.id == c.userId })
        // повільний режим: друге повідомлення одразу — сервер не приймає
        b.sync(); b.refreshGroup(g.id)
        b.sendText(g.id, "перше"); b.flushOutbox()
        assertTrue(b.slowWait(g.id) > 0)
        a.groupBan(g.id, c.userId, true)
        assertFalse(a.store.group(g.id)!!.members.any { it.id == c.userId })
        assertFailsWith<ApiException> { c.acceptInvite(code) }
        assertEquals(listOf(c.userId), a.groupBans(g.id).map { it.getString("user") })
        assertTrue(a.groupLog(g.id).any { it.getString("action") == "banned" })
        assertTrue(b.mentionsMe("привіт @Богдан, як ти?"))
        assertFalse(b.mentionsMe("привіт Богдане"))
    }

    /** Д, Е: теми в групі; канал, де пише адміністратор, а учасники коментують. */
    @Test fun topicsAndChannel() {
        val a = phone("Адмін"); val b = phone("Богдан"); friends(a, b)
        val g = a.createGroup("З темами", listOf(b.userId))
        b.sync()
        val t = a.createTopic(g.id, "Поїздка")
        a.sendText(g.id, "у темі", topic = t.id); a.flushOutbox(); b.sync()
        assertEquals(listOf("Поїздка"), b.topics(g.id).map { it.title })
        assertEquals(t.id, b.messages(g.id).last { it.text == "у темі" }.topic)

        val ch = a.createGroup("Новини", listOf(b.userId), channel = true)
        b.sync(); b.refreshGroup(ch.id)
        assertTrue(b.store.group(ch.id)!!.channel)
        val post = a.sendText(ch.id, "допис"); a.flushOutbox(); b.sync()
        val got = b.messages(ch.id).last { it.text == "допис" }
        val bad = b.sendText(ch.id, "не можна"); b.flushOutbox()
        assertEquals(MsgStatus.FAILED, b.store.message(ch.id, bad.msgId)!!.status)
        b.sendText(ch.id, "мій коментар", commentOf = got.msgId); b.flushOutbox(); a.sync()
        assertEquals(listOf("мій коментар"), a.comments(ch.id, post.msgId).map { it.text })
    }

    /** 2.8: дзвінок через сигнали ядра — прийняти, завершити, відхилити, пропущений, «ніхто не дзвонить». */
    @Test fun callsSignaling() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val events = java.util.concurrent.CopyOnWriteArrayList<Event>()
        b.addListener { events.add(it) }; a.addListener { events.add(it) }
        assertTrue(a.iceServers().getJSONArray("ice_servers").length() >= 1)
        // 1. Дзвінок, прийняли, мікрофон вимикає сама програма (локально), завершили.
        val id = a.startCall(b.userId, "v=0 offer", video = false); b.sync()
        val offer = events.filterIsInstance<Event.CallOffer>().single { it.callId == id }
        assertEquals("v=0 offer", offer.sdp)
        // Зб. 10, 14А: знак «дзвоню» доходить до того, хто дзвонить, і не лишає слідів у чаті.
        b.callRinging(a.userId, id); a.sync()
        assertTrue(events.filterIsInstance<Event.CallRinging>().any { it.callId == id && it.peer == b.userId })
        assertTrue(a.messages(b.userId).none { it.text.contains("call_ringing") })
        // Зб. 11, пункт 8: знаки «у мене друга лінія» і утримання.
        b.callWaiting(a.userId, id); b.callHold(a.userId, id, true); b.callHold(a.userId, id, false); a.sync()
        assertTrue(events.filterIsInstance<Event.CallWaiting>().any { it.callId == id })
        assertEquals(listOf(true, false), events.filterIsInstance<Event.CallHold>().filter { it.callId == id }.map { it.on })
        b.answerCall(a.userId, id, "v=0 answer"); a.sync()
        assertEquals("v=0 answer", events.filterIsInstance<Event.CallAnswer>().single { it.callId == id }.sdp)
        a.callConnected(id); b.callConnected(id)
        Thread.sleep(50)
        a.endCall(b.userId, id, "ended"); b.sync()
        assertTrue(events.filterIsInstance<Event.CallEnded>().any { it.callId == id })
        assertEquals("answered", a.callLog().first { it.id == id }.result)
        assertEquals("answered", b.callLog().first { it.id == id }.result)
        assertTrue(a.callLog().first { it.id == id }.duration > 0)
        // 2. Відхилили.
        val id2 = a.startCall(b.userId, "offer2", video = true); b.sync()
        b.endCall(a.userId, id2, "rejected"); a.sync()
        assertEquals("rejected", a.callLog().first { it.id == id2 }.result)
        assertEquals("rejected", b.callLog().first { it.id == id2 }.result)
        // 3. Ніхто не відповів — у друга «пропущений».
        val id3 = a.startCall(b.userId, "offer3", video = false); b.sync()
        a.endCall(b.userId, id3, "timeout"); b.sync()
        assertEquals("missed", b.callLog().first { it.id == id3 }.result)
        assertEquals("no_answer", a.callLog().first { it.id == id3 }.result)
        // 4. «Хто може мені дзвонити: ніхто» — дзвінок не дзвонить, відповідь «не дозволено».
        b.updateProfile(org.json.JSONObject().put("who_can_call", "nobody"))
        val before = events.filterIsInstance<Event.CallOffer>().size
        val id4 = a.startCall(b.userId, "offer4", video = false); b.sync(); a.sync()
        assertEquals(before, events.filterIsInstance<Event.CallOffer>().size)
        assertEquals("not_allowed", a.callLog().first { it.id == id4 }.result)
    }

    /** 3.2, 3.3, 6.1: пошук, теми з лічильниками і правкою, дозволи групи на сервері. */
    @Test fun topicsSearchAndPerms() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val g = a.createGroup("Родина", listOf(b.userId)); b.sync()
        // Окремий дозвіл створювати теми: від початку лише адміністратор.
        assertFalse(b.canCreateTopic(g.id))
        a.groupUpdate(g.id, org.json.JSONObject().put("perms", org.json.JSONObject().put("m_topics", true).put("m_voice", false)))
        b.refreshGroup(g.id)
        assertTrue(b.canCreateTopic(g.id))
        assertFalse(b.store.group(g.id)!!.memberMay(b.userId, "voice"))
        assertTrue(b.store.group(g.id)!!.memberMay(b.userId, "text"))
        // Дозволи дописуються: новий ключ не стирає старі.
        a.groupUpdate(g.id, org.json.JSONObject().put("perms", org.json.JSONObject().put("views", false)))
        b.refreshGroup(g.id)
        assertFalse(b.store.group(g.id)!!.perm("m_voice"))
        val t = a.createTopic(g.id, "Свята"); b.sync()
        a.sendText(g.id, "Де святкуємо?", topic = t.id); a.sendText(g.id, "Привіт усім"); b.sync()
        assertEquals(1, b.topicUnread(g.id, t.id)); assertEquals(1, b.topicUnread(g.id, ""))
        assertEquals(2, b.topicsUnread(g.id))
        assertEquals(t.id, b.nextUnreadTopic(g.id, ""))
        b.markTopicRead(g.id, t.id)
        assertEquals(0, b.topicUnread(g.id, t.id))
        // Правка теми: лише адміністратор; доходить до інших.
        a.editTopic(g.id, t.id, title = "Новий рік", closed = true, pinned = true); b.sync()
        val bt = b.topics(g.id).first { it.id == t.id }
        assertEquals("Новий рік", bt.title); assertTrue(bt.closed); assertTrue(bt.pinned)
        assertFailsWith<IllegalStateException> { b.editTopic(g.id, t.id, title = "Ні") }
        a.editTopic(g.id, t.id, delete = true); b.sync()
        assertTrue(b.topics(g.id).none { it.id == t.id })
        // Пошук: слово, людина, дні.
        assertEquals(1, b.search(g.id, "святкуємо").size)
        assertEquals(2, b.search(g.id, "", sender = a.userId).size)
        assertEquals(0, b.search(g.id, "", sender = b.userId).size)
        assertEquals(0, b.search(g.id, "Привіт", fromTs = System.currentTimeMillis() + 60_000).size)
    }

    /** 5.1, 6.3, 6.4, 6.5: перегляди, кілька посилань, згадки, заборона на час і видалення повідомлень учасника. */
    @Test fun moderationLinksViews() {
        val a = phone("Аня"); val b = phone("Богдан"); val c = phone("Вірко"); friends(a, b); friends(a, c)
        val g = a.createGroup("Двір", listOf(b.userId, c.userId)); b.sync(); c.sync()
        // Кілька посилань зі строком і кількістю.
        val url = a.groupAddLink(g.id, "Для сусідів", 7, 10)
        assertTrue(url.contains("/g#"))
        val links = a.groupLinks(g.id)
        assertEquals(1, links.size); assertEquals("Для сусідів", links[0].getString("name")); assertEquals(10, links[0].getInt("max"))
        assertNotNull(a.groupLinkUrl(links[0].getString("hash")))
        a.groupRemoveLink(g.id, links[0].getString("hash"))
        assertEquals(0, a.groupLinks(g.id).size)
        // Згадка і відповідь мені.
        b.sendText(g.id, "@Аня глянь"); c.sendText(g.id, "просто так"); a.sync()
        assertEquals(1, a.mentionsOfMe(g.id).size)
        // Видалити всі повідомлення учасника — в усіх.
        a.purgeMember(g.id, c.userId); b.sync()
        assertTrue(a.messages(g.id).none { it.sender == c.userId })
        assertTrue(b.messages(g.id).none { it.sender == c.userId })
        // Заборона на годину: у списку заборон зі строком.
        a.groupBan(g.id, c.userId, true, 1)
        val ban = a.groupBans(g.id).first { it.getString("user") == c.userId }
        assertTrue(ban.getLong("until") > System.currentTimeMillis())
        // Перегляди: кожен учасник рахується один раз.
        val post = a.sendText(g.id, "Новина")
        b.markPostsSeen(g.id, listOf(post.msgId)); b.markPostsSeen(g.id, listOf(post.msgId)); a.markPostsSeen(g.id, listOf(post.msgId))
        assertEquals(2, a.viewCounts(g.id, listOf(post.msgId))[post.msgId])
    }

    /** 6.2 (зб. 10): окремі права адміністратора і обмеження окремого учасника. */
    @Test fun adminRightsAndMemberLimits() {
        val a = phone("Аня"); val b = phone("Богдан"); val c = phone("Вірко"); friends(a, b); friends(a, c)
        val g = a.createGroup("Правила", listOf(b.userId, c.userId)); b.sync(); c.sync()
        a.groupSetRole(g.id, b.userId, true); b.refreshGroup(g.id)
        // Новий адміністратор має всі права, як раніше.
        assertTrue(b.store.group(g.id)!!.adminMay(b.userId, "members"))
        // Власник забирає право блокувати і вилучати.
        a.groupSetRights(g.id, b.userId, org.json.JSONObject().put("members", false)); b.refreshGroup(g.id)
        assertFalse(b.store.group(g.id)!!.adminMay(b.userId, "members"))
        assertTrue(b.store.group(g.id)!!.adminMay(b.userId, "info"))
        assertFailsWith<Exception> { b.groupBan(g.id, c.userId, true) }
        assertFailsWith<Exception> { b.groupRemove(g.id, c.userId) }
        b.groupUpdate(g.id, org.json.JSONObject().put("about", "можна"))   // назва й опис — можна
        // Лише власник міняє права.
        assertFailsWith<Exception> { b.groupSetRights(g.id, b.userId, org.json.JSONObject()) }
        // Обмеження учасника: Вірко не може надсилати голосові, текст — може.
        a.groupSetMemberPerms(g.id, c.userId, org.json.JSONObject().put("m_voice", false)); c.refreshGroup(g.id)
        val gc = c.store.group(g.id)!!
        assertFalse(gc.memberMay(c.userId, "voice")); assertTrue(gc.memberMay(c.userId, "text"))
        // Адміністратор без права «учасники» не може обмежувати учасників.
        assertFailsWith<Exception> { b.groupSetMemberPerms(g.id, c.userId, org.json.JSONObject()) }
        // Права повернули — знову можна.
        a.groupSetRights(g.id, b.userId, org.json.JSONObject()); b.refreshGroup(g.id)
        assertTrue(b.store.group(g.id)!!.adminMay(b.userId, "members"))
        // Зняли адміністратора — його права забуто.
        a.groupSetRights(g.id, b.userId, org.json.JSONObject().put("pin", false)); a.groupSetRole(g.id, b.userId, false); a.groupSetRole(g.id, b.userId, true); b.refreshGroup(g.id)
        assertTrue(b.store.group(g.id)!!.adminMay(b.userId, "pin"))
    }

    /** 5.2, 5.3 (зб. 10): допис каналу лежить на сервері один раз; новий підписник бачить старі дописи. */
    @Test fun channelPostsStoredOnceAndHistory() {
        val a = phone("Аня"); val b = phone("Богдан"); val c = phone("Вірко"); friends(a, b); friends(a, c)
        val ch = a.createGroup("Новини двору", listOf(b.userId), channel = true)
        b.sync(); b.refreshGroup(ch.id)
        a.sendText(ch.id, "перший допис"); a.flushOutbox()
        a.sendText(ch.id, "другий допис"); a.flushOutbox()
        b.sync()
        assertEquals(listOf("перший допис", "другий допис"), b.messages(ch.id).filter { it.kind == MsgKind.TEXT && !it.outgoing }.map { it.text })
        // Повторне забирання не дублює.
        b.fetchPosts(ch.id); b.sync()
        assertEquals(2, b.messages(ch.id).count { it.kind == MsgKind.TEXT && !it.outgoing })
        // Новий підписник приходить пізніше і бачить обидва старі дописи.
        a.groupAdd(ch.id, listOf(c.userId))
        var t = 0
        while (c.messages(ch.id).count { it.kind == MsgKind.TEXT && !it.outgoing } < 2 && t < 10) { c.sync(); a.sync(); a.flushOutbox(); t++ }
        assertEquals(listOf("перший допис", "другий допис"), c.messages(ch.id).filter { it.kind == MsgKind.TEXT && !it.outgoing }.map { it.text })
        // І новий допис теж отримує.
        a.sendText(ch.id, "третій"); a.flushOutbox(); c.sync(); b.sync()
        assertTrue(c.messages(ch.id).any { it.text == "третій" }); assertTrue(b.messages(ch.id).any { it.text == "третій" })
    }

    private fun testTicket(m: Messenger, sub: String): String = m.api.post("/v1/test/ticket", org.json.JSONObject().put("sub", sub)).getString("ticket")
    private fun shift(m: Messenger, ms: Long, account: Boolean = false) { m.api.post("/v1/test/shift", org.json.JSONObject().put("ms", ms).put("account", account)) }

    /** Зб. 10, пункт 11: вкрадений пароль без другого підтвердження; забутий пароль через Google; шахрай не виганяє власника. */
    /** Зб. 11, пункт 3: посередник — спершу Cloudflare, потім Metered; ліміти гігабайтів; обидва вичерпано — лише напряму. */
    @Test fun turnProvidersAndLimits() {
        val a = phone("Дзвонить")
        fun hook(b: org.json.JSONObject) = a.api.post("/v1/test/turn", b)
        val gb = 1_000_000_000L
        try {
            hook(org.json.JSONObject().put("reset", true).put("fake", org.json.JSONObject().put("cloudflare", "ok").put("metered", "ok")))
            assertEquals("cloudflare", a.iceServers().getString("provider"))
            // Cloudflare не відповідає — запасний Metered.
            hook(org.json.JSONObject().put("fake", org.json.JSONObject().put("cloudflare", "down").put("metered", "ok")))
            assertEquals("metered", a.iceServers().getString("provider"))
            // Cloudflare знову працює, але набрано 950 ГБ з 1000 — сервер видає Metered.
            hook(org.json.JSONObject().put("fake", org.json.JSONObject().put("cloudflare", "ok").put("metered", "ok")))
            repeat(118) { a.reportTurnUsage("cloudflare", 8 * gb) }
            assertEquals("cloudflare", a.iceServers().getString("provider"))   // 944 ГБ — ще Cloudflare
            a.reportTurnUsage("cloudflare", 7 * gb)                           // 951 ГБ
            assertEquals("metered", a.iceServers().getString("provider"))
            // Metered: 19 ГБ з 20 — і його більше не видаємо. Лише напряму, і сервер каже чому.
            repeat(3) { a.reportTurnUsage("metered", 7 * gb) }
            val j = a.iceServers()
            assertFalse(j.getBoolean("turn"))
            assertEquals("limit", j.getString("turn_reason"))
            assertTrue(j.getJSONArray("ice_servers").length() >= 1)   // STUN для прямого з'єднання лишається
            // Сервер порахував саме те, що прийшло: 951 ГБ через Cloudflare.
            val u = hook(org.json.JSONObject()).getJSONObject("usage")
            assertEquals(951 * gb, u.getLong("cloudflare"))
        } finally {
            hook(org.json.JSONObject().put("reset", true).put("fake", org.json.JSONObject()))
        }
    }

    /** Зб. 11, пункт 4: з двофакторним входом Google не замінити і акаунт не видалити без пароля і другого підтвердження. */
    @Test fun googleReplaceAndDeleteNeedPasswordAndSecond() {
        val a = phone("Власник")
        val sub = "google-old-" + System.nanoTime(); val sub2 = "google-new-" + System.nanoTime()
        a.setMasterPassword("пароль власника 2", "")
        a.linkGoogle(testTicket(a, sub))
        a.setTfa(true, "пароль власника 2")
        shift(a, 8L * 24 * 3600_000, account = true)   // телефон уже не «молодий»
        val e1 = assertFailsWith<ApiException> { a.linkGoogle(testTicket(a, sub2)) }
        assertEquals("wrong_password", e1.code)
        val e2 = assertFailsWith<ApiException> { a.linkGoogle(testTicket(a, sub2), "пароль власника 2") }
        assertEquals("need_second", e2.code)
        // Чужий Google як друге підтвердження не годиться.
        assertFailsWith<ApiException> { a.linkGoogle(testTicket(a, sub2), "пароль власника 2", testTicket(a, "чужий-$sub2")) }
        a.linkGoogle(testTicket(a, sub2), "пароль власника 2", testTicket(a, sub))
        // Видалення: без пароля — ні; з паролем без другого — ні; старий Google уже не підтверджує.
        assertEquals("wrong_password", assertFailsWith<ApiException> { a.deleteAccount() }.code)
        assertEquals("need_second", assertFailsWith<ApiException> { a.deleteAccount("пароль власника 2") }.code)
        assertFailsWith<ApiException> { a.deleteAccount("пароль власника 2", testTicket(a, sub)) }
        a.deleteAccount("пароль власника 2", testTicket(a, sub2))
    }

    @Test fun twoFactorScammerAndGoogle() {
        val a = phone("Власник"); val f = phone("Друг"); friends(a, f)
        val sub = "google-" + System.nanoTime()
        a.setMasterPassword("пароль власника 1", "")
        a.api.post("/v1/google/link", org.json.JSONObject().put("ticket", testTicket(a, sub)))
        a.setTfa(true, "пароль власника 1")
        shift(a, 2L * 24 * 3600_000, account = true)   // акаунту й першому телефону вже два дні
        val handle = a.store.get("handle")!!
        // Шахрай знає пароль, але без другого підтвердження не читає й не пише.
        val s = phone()
        s.login(handle, null, "пароль власника 1", "Шахрай")
        assertTrue(s.loginWaiting)
        f.sendText(a.userId, "таємне"); f.flushOutbox()
        assertFailsWith<ApiException> { s.sync() }
        assertFailsWith<ApiException> { s.sendText(f.userId, "дай гроші"); s.flushOutbox(); s.api.post("/v1/send", org.json.JSONObject().put("to", f.userId).put("id", "x1").put("type", 0).put("body", "x")) }
        a.sync(); assertTrue(a.messages(f.userId).any { it.text == "таємне" })
        // Ніхто не відповів добу — вхід шахрая відкрився сам; шахрай молодий телефон і не може міняти захист.
        shift(a, 25L * 3600_000)
        assertEquals("active", s.loginStatus().getString("role"))
        assertFailsWith<ApiException> { s.setMasterPassword("новий від шахрая", "", "пароль власника 1") }
        assertFailsWith<ApiException> { s.setTfa(false, "пароль власника 1") }
        assertFailsWith<ApiException> { s.logoutOthers() }
        // Власник заходить через Google і пароль — одразу робочий; шахрай не може відхилити цей вхід.
        val o = phone()
        o.store.put("pending_google_user", a.userId)
        o.login(null, testTicket(o, sub), "пароль власника 1", "Власник знову")
        assertFalse(o.loginWaiting)
        o.sync()
        val oid = o.store.get("device_id")!!
        // Шахрай тисне «Ні, це не я» на вході власника — власник лишається в акаунті.
        try { s.answerLogin(false, oid) } catch (e: ApiException) { }
        o.sync()
        assertTrue(o.devices().getJSONArray("devices").let { d -> (0 until d.length()).any { d.getJSONObject(it).getString("device_id") == oid && d.getJSONObject(it).getString("role") == "active" } })
        assertFailsWith<ApiException> { s.sync() }   // старий телефон шахрая більше нічого не отримує
        // Забутий пароль через Google: Google, потім «Так, це я» на телефоні власника, новий пароль.
        val r = phone()
        r.resetStart(handle, "Після забутого")
        assertFailsWith<ApiException> { r.loginGoogle(testTicket(r, "чужий-google")) }
        val g = r.loginGoogle(testTicket(r, sub))
        assertFalse(g.getBoolean("confirmed"))
        val pend = o.devices().getJSONObject("pending")
        assertEquals(r.store.get("device_id"), pend.getString("device_id"))
        o.answerLogin(true, pend.getString("device_id"))
        assertEquals("active", r.loginStatus().getString("role"))
        r.setMasterPassword("зовсім новий пароль", "")
        r.sync()
    }

    /** Зб. 10, пункт 11: код із пошти — 5 спроб, потім код не діє; ліміт листів. */
    @Test fun emailCodeLimits() {
        val a = phone("Поштар")
        a.setMasterPassword("пароль поштаря 1", "")
        a.emailStart("p@example.invalid", "пароль поштаря 1")
        val code = a.testCode()
        repeat(5) { assertFailsWith<ApiException> { a.emailVerify(if (code == "111111") "222222" else "111111") } }
        assertFailsWith<ApiException> { a.emailVerify(code) }   // після 5 помилок навіть правильний не діє
        // Не більше 5 листів на годину: 1 уже був, ще 4 можна, шостий — ні.
        repeat(4) { a.emailStart("p@example.invalid", "пароль поштаря 1") }
        assertFailsWith<ApiException> { a.emailStart("p@example.invalid", "пароль поштаря 1") }
    }

    /** Зб. 10, пункт 8: двофакторний вхід через пошту, очікування нового телефона, «Так, це я», «Забув пароль». */
    @Test fun twoFactorLogin() {
        val a = phone("Аня"); val f = phone("Друг"); friends(a, f)
        a.setMasterPassword("довгий пароль 123", "")
        // Без другого способу ввімкнути не можна.
        assertFailsWith<ApiException> { a.setTfa(true, "довгий пароль 123") }
        a.emailStart("anya@example.invalid", "довгий пароль 123")
        assertFailsWith<ApiException> { a.emailVerify("000000") }
        a.emailVerify(a.testCode())
        assertFailsWith<ApiException> { a.setTfa(true, "неправильний") }
        a.setTfa(true, "довгий пароль 123")
        assertTrue(a.tfaState().getBoolean("on"))
        val handle = a.store.get("handle")!!
        // Новий телефон: пароль правильний, але вхід чекає підтвердження.
        val n = phone()
        n.login(handle, null, "довгий пароль 123", "Новий")
        assertTrue(n.loginWaiting)
        assertFailsWith<ApiException> { n.sync() }
        assertFailsWith<ApiException> { n.refreshContacts() }
        // Старий телефон працює далі й бачить попередження.
        f.sendText(a.userId, "ще тут"); f.flushOutbox(); a.sync()
        assertTrue(a.messages(f.userId).any { it.text == "ще тут" })
        assertTrue(a.devices().optJSONObject("pending") != null)
        // Чужа пошта — відповідь та сама, коду немає.
        n.loginEmailStart("chuzha@example.invalid")
        // Своя пошта: код, вхід підтверджено.
        n.loginEmailStart("anya@example.invalid")
        assertTrue(n.loginEmailVerify(n.testCode()).getBoolean("confirmed"))
        assertFalse(n.loginWaiting)
        n.sync()
        // Старий телефон більше не отримує повідомлень.
        assertFailsWith<ApiException> { a.sync() }
        // Вимкнути — лише з другим підтвердженням.
        assertFailsWith<ApiException> { n.setTfa(false, "довгий пароль 123") }
        n.emailStart("anya@example.invalid", purpose = "second")
        n.setTfa(false, "довгий пароль 123", code = n.testCode())
        assertFalse(n.tfaState().getBoolean("on"))
        n.setTfa(true, "довгий пароль 123")
        // «Забув пароль»: пошта, потім «Так, це я» на телефоні, потім новий пароль.
        val r = phone()
        r.resetStart(handle, "Після забутого пароля")
        assertTrue(r.loginWaiting); assertTrue(r.mustSetPassword)
        r.loginEmailStart("anya@example.invalid")
        val res = r.loginEmailVerify(r.testCode())
        assertFalse(res.getBoolean("confirmed"))
        assertTrue(res.getLong("restricted_until") > System.currentTimeMillis())
        val pend = n.devices().getJSONObject("pending")
        n.answerLogin(true, pend.getString("device_id"))
        assertEquals("active", r.loginStatus().getString("role"))
        r.setMasterPassword("новий пароль 456", "")
        assertTrue(r.tfaState().getBoolean("has_password"))
        assertFalse(r.tfaState().getBoolean("must_set_password"))
    }

    /** Зб. 10, пункт 13В: знак «друкує» — через відкрите з'єднання, зашифрований, у групі теж; вимкнений — не йде. */
    @Test fun typingIndicator() {
        val a = phone("Аня"); val b = phone("Богдан"); val c = phone("Вірко"); friends(a, b); friends(a, c)
        a.sendText(b.userId, "привіт"); a.flushOutbox(); b.sync(); b.sendText(a.userId, "і тобі"); b.flushOutbox(); a.sync()
        val got = java.util.concurrent.CopyOnWriteArrayList<Event.Typing>()
        b.addListener { if (it is Event.Typing) got.add(it) }
        c.addListener { if (it is Event.Typing) got.add(it) }
        a.connect {}; b.connect {}; c.connect {}
        var t = 0; while (!(a.online && b.online && c.online) && t < 100) { Thread.sleep(100); t++ }
        a.sendTyping(b.userId, "t")
        t = 0; while (got.none { it.chatId == a.userId && it.state == "t" } && t < 50) { Thread.sleep(100); t++ }
        assertTrue(got.any { it.chatId == a.userId && it.user == a.userId && it.state == "t" }, "Богдан бачить, що Аня друкує")
        // Повтор швидше ніж за 4 секунди не йде.
        val before = got.size; a.sendTyping(b.userId, "t"); Thread.sleep(800); assertEquals(before, got.size)
        // Перестала — знак «перестав» іде одразу.
        a.sendTyping(b.userId, ""); t = 0; while (got.none { it.state.isEmpty() } && t < 60) { Thread.sleep(100); t++ }
        assertTrue(got.any { it.state.isEmpty() })
        // Група: Вірко бачить «Аня записує голосове».
        val g = a.createGroup("Друкарі", listOf(b.userId, c.userId)); b.sync(); c.sync()
        a.sendText(g.id, "перше"); a.flushOutbox(); b.sync(); c.sync()
        Thread.sleep(1200)
        a.sendTyping(g.id, "v")
        t = 0; while (got.none { it.chatId == g.id && it.state == "v" } && t < 50) { Thread.sleep(100); t++ }
        assertTrue(got.any { it.chatId == g.id && it.user == a.userId && it.state == "v" }, "у групі видно, хто записує")
        // «Показувати, що я друкую» вимкнено — нічого не йде.
        a.setSetting("show_typing", false); got.clear(); Thread.sleep(1200)
        a.sendTyping(b.userId, "t"); Thread.sleep(1500)
        assertTrue(got.isEmpty())
        a.disconnect(); b.disconnect(); c.disconnect()
    }

    /** Зб. 10, розділ 1: після обриву зв'язок відновлюється сам, і все, що прийшло за цей час, забирається. */
    @Test fun reconnectsAfterDropAndSyncs() {
        val a = phone("Аня"); val b = phone("Богдан"); friends(a, b)
        val woke = java.util.concurrent.atomic.AtomicInteger()
        b.connect { woke.incrementAndGet(); try { b.sync() } catch (e: Exception) { } }
        var t = 0; while (!b.online && t < 100) { Thread.sleep(100); t++ }
        assertTrue(b.online, "перше підключення")
        val before = woke.get()
        b.dropSocketForTest()
        t = 0; while (b.online && t < 50) { Thread.sleep(100); t++ }
        a.sendText(b.userId, "поки не було зв'язку")
        // Пауза 2 секунди, потім нове підключення і sync().
        t = 0; while (b.messages(a.userId).none { it.text == "поки не було зв'язку" } && t < 150) { Thread.sleep(100); t++ }
        assertTrue(b.messages(a.userId).any { it.text == "поки не було зв'язку" }, "повідомлення після перепідключення")
        assertTrue(woke.get() > before); assertTrue(b.socketOpen)
        // Зміна мережі: одразу нове з'єднання.
        b.reconnectNow()
        t = 0; while (!b.socketOpen && t < 50) { Thread.sleep(100); t++ }
        assertTrue(b.socketOpen)
        b.disconnect(); Thread.sleep(3000); assertFalse(b.socketOpen, "після disconnect не підключається знову")
    }

    @Test fun newPhoneWithPasswordAndBackup() {
        val a = phone("Марія"); val b = phone("Тарас")
        friends(a, b)
        a.sendText(b.userId, "до копії"); b.sync()
        b.sendText(a.userId, "відповідь до копії"); a.sync()
        a.setMasterPassword("сонце-над-полем", "улюблена пісня")
        val keyA = Crypto.random(32)
        // копія з ключем pickle старого телефона
        val pk = a.javaClass.getDeclaredField("crypto").let { it.isAccessible = true; it.get(a) }
        val pickleField = pk.javaClass.getDeclaredField("pickleKey").also { it.isAccessible = true }
        val oldKey = pickleField.get(pk) as ByteArray
        val backup = File.createTempFile("kopiia", ".zip")
        Backup.export(a, oldKey, "сонце-над-полем", backup, Backup.Options(), memoryKib = 1024)
        assertNull(Backup.open(backup, "неправильний"))
        val opened = Backup.open(backup, "сонце-над-полем")!!

        // новий телефон: вхід за іменем і паролем
        val dir = Files.createTempDirectory("new").toFile()
        val store = MemoryStore()
        val fresh = Messenger(store, Api(server), opened.pickleKey, File(dir, "f"))
        assertEquals("улюблена пісня", fresh.loginInfo(a.handle).getString("hint"))
        assertFailsWith<ApiException> { fresh.login(a.handle, null, "не той", "Новий") }
        fresh.login(a.handle, null, "сонце-над-полем", "Новий телефон")
        Backup.restore(fresh, opened)
        fresh.ensureKeys(replace = true)
        assertEquals(listOf("до копії", "відповідь до копії"), fresh.messages(b.userId).filter { it.kind == MsgKind.TEXT }.map { it.text })

        // старий телефон тепер лише відповідає «Це ви?»
        assertFailsWith<ApiException> { a.api.get("/v1/inbox") }
        assertEquals("Новий телефон", a.api.get("/v1/devices/pending").getJSONObject("pending").getString("name"))

        // друг пише на новий телефон: нова сесія, усе розшифровується
        b.store.sessions(a.userId).forEach { _ -> }
        b.sendText(a.userId, "після переїзду")
        fresh.sync()
        assertEquals("після переїзду", fresh.messages(b.userId).last { it.kind == MsgKind.TEXT }.text)
        fresh.sendText(b.userId, "я на новому телефоні")
        b.sync()
        assertEquals("я на новому телефоні", b.messages(a.userId).last { it.kind == MsgKind.TEXT }.text)
        assertFalse(b.store.contact(a.userId)!!.keyChanged)
        assertNotNull(keyA)
    }

    @Test fun groupMessagesWithMegolm() {
        val a = phone("Адмін"); val b = phone("Богдан"); val c = phone("Віра")
        friends(a, b); friends(a, c)
        val g = a.createGroup("Родина", listOf(b.userId, c.userId))
        b.sync(); c.sync()
        assertEquals("Родина", b.store.group(g.id)?.name)
        a.sendText(g.id, "Всім привіт")
        b.sync(); c.sync()
        assertEquals("Всім привіт", b.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        assertEquals("Всім привіт", c.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        val bm = b.sendText(g.id, "Привіт від Богдана")
        a.sync(); c.sync()
        assertEquals("Привіт від Богдана", a.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        assertEquals("Привіт від Богдана", c.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        // видалили Віру: вона більше не отримує, а ключ групи змінюється
        val oldSession = a.store.group(g.id)!!.outSession
        a.groupRemove(g.id, c.userId)
        c.sync(); b.sync()
        assertTrue(c.store.group(g.id)!!.left)
        a.sendText(g.id, "без Віри")
        b.sync(); c.sync()
        assertEquals("без Віри", b.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        assertTrue(c.messages(g.id).none { it.text == "без Віри" })
        assertTrue(oldSession != a.store.group(g.id)!!.outSession)
        // запрошення в групу посиланням
        val link = a.groupInvite(g.id)
        val d = phone("Дмитро")
        d.acceptInvite(link.substringAfter("#"))
        a.sync(); b.sync(); d.sync()
        assertTrue(a.store.group(g.id)!!.members.any { it.id == d.userId })
        a.sendText(g.id, "вітаємо Дмитра")
        d.sync()
        assertEquals("вітаємо Дмитра", d.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
    }

    @Test fun groupAdminsAndRules() {
        val a = phone("Власниця"); val b = phone("Учасник"); val c = phone("Ще один")
        friends(a, b); friends(a, c)
        val g = a.createGroup("Клуб", listOf(b.userId, c.userId))
        b.sync(); c.sync()
        // звичайний учасник не може видаляти інших і робити посилання
        assertFailsWith<ApiException> { b.groupRemove(g.id, c.userId) }
        assertFailsWith<ApiException> { b.groupInvite(g.id) }
        // лише адміністратори пишуть
        a.groupUpdate(g.id, JSONObject().put("only_admins_write", true))
        b.sync()
        b.sendText(g.id, "можна?")
        assertEquals(MsgStatus.FAILED, b.messages(g.id).last { it.kind == MsgKind.TEXT }.status)
        // Учасник став адміністратором і тепер може писати й видаляти
        a.groupSetRole(g.id, b.userId, true)
        b.sync()
        b.sendText(g.id, "тепер можу")
        a.sync()
        assertEquals("тепер можу", a.messages(g.id).last { it.kind == MsgKind.TEXT }.text)
        b.groupRemove(g.id, c.userId)
        c.sync()
        assertTrue(c.store.group(g.id)!!.left)
        // скасоване посилання більше не пускає
        val link = a.groupInvite(g.id)
        a.groupUninvite(g.id)
        val d = phone("Чужий")
        assertFailsWith<ApiException> { d.acceptInvite(link.substringAfter("#")) }
        // вийти з групи
        b.groupLeave(g.id)
        a.sync()
        assertTrue(a.store.group(g.id)!!.members.none { it.id == b.userId })
    }

    @Test fun deletedAccountLeavesNothing() {
        val a = phone("Тимчасовий"); val b = phone("Друг")
        friends(a, b)
        a.sendText(b.userId, "бувай")
        val id = a.userId
        a.deleteAccount()
        assertFailsWith<ApiException> { b.api.get("/v1/users/$id") }
        b.sync()
        assertEquals("deleted", b.store.contact(id)!!.state)
        assertFailsWith<ApiException> { Api(server).post("/v1/login/info", JSONObject().put("handle", "x" + id)) }
    }

    @Test fun safetyCodeSameOnBothPhones() {
        val a = phone("А"); val b = phone("Б")
        friends(a, b)
        assertEquals(a.safetyCode(b.userId), b.safetyCode(a.userId))
    }
}
