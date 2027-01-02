package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.MsgKind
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

/** Завдання 12: кімнати «Вітальні» проти справжнього сервера (wrangler dev), як MessengerTest. 14: тепер через коридори (перша кімната має id коридору). */
class RoomsTest {
    private val server = System.getProperty("lastivka.server").orEmpty()

    private fun phone(name: String): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        val m = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files"))
        m.register(name)
        return m
    }

    private fun raw(m: Messenger) = Api(server).also { it.token = m.store.get("token") }

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty(), "сервер не запущено") }

    /** Катерина створює кімнату, кличе людей посиланням і один раз дозволяє. */
    private fun roomWith(owner: Messenger, vararg guests: Pair<Messenger, String>): Rooms.Room {
        val room = owner.rooms.createHall("Вітальня з каміном", "Катя", "Вітальня з каміном").rooms.single()
        val link = owner.rooms.inviteLink(room.id)
        val code = link.substringAfter("/k#")
        for ((g, nick) in guests) {
            assertEquals("requested", g.rooms.join(code, nick).optString("state"))
            owner.sync()
            owner.rooms.answer(room.id, g.userId, true)
            g.sync()
        }
        return owner.rooms.refresh(room.id)!!
    }

    @Test fun createInviteAllowDeclineAndLimits() {
        val kat = phone("Катерина"); val olena = phone("Олена"); val ihor = phone("Ігор"); val oksana = phone("Оксана"); val petro = phone("Петро")
        val room = kat.rooms.createHall("Вітальня з каміном", "Катя", "Вітальня з каміном").rooms.single()
        assertTrue(room.admin)
        assertEquals(listOf(room.id), kat.rooms.list().map { it.id })
        // Другу свою кімнату не дає.
        assertEquals("own_hall_exists", assertFailsWith<ApiException> { kat.rooms.createHall("Друга", "Катя", "Друга") }.code)

        val link = kat.rooms.inviteLink(room.id)
        assertTrue(link.contains("/k#"))
        val code = link.substringAfter("/k#")
        // Посилання кімнати окреме: сервер бачить лише відбиток, а сторінка каже, хто й куди кличе.
        val info = olena.rooms.inviteInfo(code)
        assertEquals("room", info.getString("kind")); assertEquals("Вітальня з каміном", info.getString("name")); assertEquals("Катерина", info.getString("inviter_name"))

        // Запит і сповіщення адміністраторові з обома іменами.
        val requests = ArrayList<Event.RoomRequest>()
        kat.addListener { if (it is Event.RoomRequest) requests.add(it) }
        assertEquals("requested", olena.rooms.join(code, "Сонечко").getString("state"))
        kat.sync()
        assertEquals(1, requests.size); assertEquals("Сонечко", requests[0].nick); assertEquals("Олена", requests[0].name)
        assertEquals("Сонечко", kat.rooms.room(room.id)!!.requests.single().nick)
        kat.rooms.answer(room.id, olena.userId, true)
        olena.sync()
        assertEquals(listOf(room.id), olena.rooms.list().map { it.id })

        // Однаковий псевдонім в одній кімнаті не дозволено.
        assertEquals("nick_taken", assertFailsWith<ApiException> { ihor.rooms.join(code, "сонечко") }.code)
        // Відхилити.
        ihor.rooms.join(code, "Ігор"); kat.sync()
        kat.rooms.answer(room.id, ihor.userId, false)
        ihor.sync()
        assertTrue(ihor.rooms.list().isEmpty())

        // Дозвіл потрібен один раз: удруге Олена заходить без запиту.
        assertEquals("member", olena.rooms.join(code, "Сонечко").getString("state"))
        assertEquals(listOf("Сонечко"), olena.rooms.here(room.id, true).map { id -> olena.rooms.room(room.id)!!.nickOf(id) })

        // 14: шість разом з адміністратором (Вова попросив шість), сьомого не пускає.
        val sofia = phone("Софія"); val taras = phone("Тарас")
        for ((p, n) in listOf(ihor to "Ігор", oksana to "Оля", petro to "Петро", sofia to "Софія")) { assertEquals("requested", p.rooms.join(code, n).getString("state")); kat.sync(); kat.rooms.answer(room.id, p.userId, true) }
        assertEquals(6, kat.rooms.room(room.id)!!.members.size)
        assertEquals("room_full", assertFailsWith<ApiException> { taras.rooms.join(code, "Тарас") }.code)
    }

    @Test fun removedCannotComeBackUntilAllowedAgain() {
        val kat = phone("Катерина"); val olena = phone("Олена"); val ihor = phone("Ігор")
        val room = roomWith(kat, olena to "Сонечко", ihor to "Ігор")
        val code = kat.rooms.inviteLink(room.id).substringAfter("/k#")
        val removed = ArrayList<Event>()
        ihor.addListener { if (it is Event.RoomRemoved) removed.add(it) }
        ihor.rooms.here(room.id, true)
        kat.rooms.remove(room.id, ihor.userId)
        ihor.sync()
        assertEquals(1, removed.size)
        assertTrue(ihor.rooms.list().isEmpty())
        assertTrue(kat.rooms.room(room.id)!!.removed.any { it.id == ihor.userId })
        // За старим посиланням не зайде, сигналів і повідомлень не отримує й не надсилає.
        assertEquals("banned", assertFailsWith<ApiException> { ihor.rooms.join(code, "Ігор") }.code)
        assertEquals("not_member", assertFailsWith<ApiException> { raw(ihor).get("/v1/rooms/${room.id}") }.code)
        assertEquals("no_access", assertFailsWith<ApiException> { kat.rooms.signal(room.id, ihor.userId, JSONObject().put("t", "offer")) }.code)
        assertEquals("not_member", assertFailsWith<ApiException> {
            raw(ihor).post("/v1/rooms/${room.id}/olm", JSONObject().put("to", olena.userId).put("id", "x1").put("type", 0).put("body", "AAAA"))
        }.code)
        // Чат кімнати: новий ключ, видалений його не отримує.
        kat.sendText(room.id, "Після видалення")
        olena.sync(); ihor.sync()
        assertTrue(olena.messages(room.id).any { it.text == "Після видалення" })
        assertTrue(ihor.messages(room.id).none { it.text == "Після видалення" })
        // «Дозволити знову».
        kat.rooms.allowAgain(room.id, ihor.userId)
        ihor.sync()
        assertEquals(listOf(room.id), ihor.rooms.list().map { it.id })
        assertNotNull(ihor.rooms.refresh(room.id))
    }

    @Test fun onlyAdminSeesRealNamesAndManages() {
        val kat = phone("Катерина"); val olena = phone("Олена"); val ihor = phone("Ігор")
        val room = roomWith(kat, olena to "Сонечко", ihor to "Ігорко")
        // Адміністратор бачить обидва імені та ім'я користувача.
        val sun = kat.rooms.room(room.id)!!.member(olena.userId)!!
        assertEquals("Сонечко", sun.nick); assertEquals("Олена", sun.name); assertEquals(olena.handle, sun.handle)
        // Звичайний учасник — лише псевдоніми, навіть у сирій відповіді сервера.
        val infoText = raw(ihor).get("/v1/rooms/${room.id}").toString()
        assertFalse(infoText.contains("Олена")); assertFalse(infoText.contains("Катерина")); assertFalse(infoText.contains(olena.handle))
        assertTrue(infoText.contains("Сонечко"))
        // Через шлях груп сервер теж не віддає складу кімнати.
        assertEquals("not_found", assertFailsWith<ApiException> { raw(ihor).get("/v1/groups/${room.id}") }.code)
        // В обхід кнопок: музика, видалення, дошка, назва, запрошення — ні.
        for (call in listOf<() -> Unit>(
            { ihor.rooms.setPlaying(room.id, "radio", "Радіо", "http://radio.example/stream.mp3") },
            { ihor.rooms.remove(room.id, olena.userId) },
            { ihor.rooms.boardAdd(room.id, "Моє оголошення") },
            { ihor.rooms.renameRoom(room.id, "Моя") },
            { ihor.rooms.renameHall(room.id, "Мій") },
            { ihor.rooms.addRoom(room.id, "Моя кімната", 4, null) },
            { ihor.rooms.inviteLink(room.id) },
            { ihor.rooms.callAll(room.id) },
            { ihor.rooms.deleteHall(room.id) },
        )) assertEquals("not_admin", assertFailsWith<ApiException> { call() }.code)
        // Адміністраторові можна; учасники бачать дошку й радіо.
        kat.rooms.boardAdd(room.id, "Щовечора о восьмій")
        kat.rooms.setPlaying(room.id, "radio", "Радіо Софт", "http://radio.example/stream.mp3")
        ihor.sync()
        val r = ihor.rooms.room(room.id)!!
        assertEquals("Щовечора о восьмій", r.board.first().text)
        assertEquals("radio", r.playing!!.getString("type"))
        // Псевдонім можна змінити; адміністратор позначений.
        ihor.rooms.setNick(room.id, "Ігор")
        assertEquals("owner", ihor.rooms.room(room.id)!!.member(kat.userId)!!.role)
        kat.sync()
        assertEquals("Ігор", kat.rooms.room(room.id)!!.member(ihor.userId)!!.nick)
        // «Покликати всіх» — не частіше ніж раз на 5 хвилин.
        val calls = ArrayList<Event.RoomCall>()
        olena.addListener { if (it is Event.RoomCall) calls.add(it) }
        assertEquals(2, kat.rooms.callAll(room.id))
        olena.sync()
        assertEquals(1, calls.size)
        assertEquals("too_often", assertFailsWith<ApiException> { kat.rooms.callAll(room.id) }.code)
        // Видалити кімнату: зникає в усіх.
        val deleted = ArrayList<Event.RoomDeleted>()
        olena.addListener { if (it is Event.RoomDeleted) deleted.add(it) }
        kat.rooms.deleteHall(room.id)
        olena.sync()
        assertEquals("Вітальня з каміном", deleted.single().name)
        assertTrue(olena.rooms.list().isEmpty()); assertTrue(kat.rooms.list().isEmpty())
        // Після видалення можна створити нову свою.
        assertNotNull(kat.rooms.createHall("Софт", "Катя", "Софт"))
    }

    @Test fun messagesBetweenRoomPeopleOnlyWhileBothInside() {
        val kat = phone("Катерина"); val olena = phone("Олена"); val ihor = phone("Ігор"); val stranger = phone("Чужий")
        val room = roomWith(kat, olena to "Сонечко", ihor to "Ігор")
        // Не друзі, але з однієї кімнати: доходить, отримувач бачить, з якої кімнати.
        ihor.rooms.startDirect(room.id, olena.userId)
        ihor.sendText(olena.userId, "Привіт із кімнати")
        olena.sync()
        assertEquals("Привіт із кімнати", olena.messages(ihor.userId).last { it.kind == MsgKind.TEXT }.text)
        assertTrue(olena.messages(ihor.userId).any { it.kind == MsgKind.SYSTEM && it.text.contains("Вітальня з каміном") })
        // Відповідь теж іде через кімнату.
        olena.sendText(ihor.userId, "І тобі привіт")
        ihor.sync()
        assertEquals("І тобі привіт", ihor.messages(olena.userId).last { it.kind == MsgKind.TEXT }.text)
        // Людині не з кімнати — ні (звичайне правило «лише друзі» не послаблене).
        stranger.store.put("dmroom_${olena.userId}", room.id)
        stranger.sendText(olena.userId, "Я не з кімнати")
        olena.sync()
        assertTrue(olena.messages(stranger.userId).none { it.text == "Я не з кімнати" })
        // Заблокований написати не може.
        olena.block(ihor.userId, true)
        ihor.sendText(olena.userId, "Після блокування")
        olena.sync()
        assertTrue(olena.messages(ihor.userId).none { it.text == "Після блокування" })
        // Після виходу з кімнати — ні.
        kat.rooms.startDirect(room.id, ihor.userId)
        ihor.rooms.leaveForever(room.id)
        kat.sendText(ihor.userId, "Ти вже вийшов")
        ihor.sync()
        assertTrue(ihor.messages(kat.userId).none { it.text == "Ти вже вийшов" })
        assertTrue(kat.messages(ihor.userId).any { it.kind == MsgKind.SYSTEM })
    }

    @Test fun signalsOnlyFromRoomPeopleAndPresence() {
        val kat = phone("Катерина"); val olena = phone("Олена"); val stranger = phone("Чужий")
        val room = roomWith(kat, olena to "Сонечко")
        val got = ArrayList<Event.RoomSignal>()
        olena.addListener { if (it is Event.RoomSignal) got.add(it) }
        kat.rooms.signal(room.id, olena.userId, JSONObject().put("t", "offer").put("sdp", "v=0"))
        olena.sync()
        assertEquals(1, got.size); assertEquals(kat.userId, got[0].from); assertEquals("offer", got[0].data.getString("t"))
        // Від сторонньої людини сервер не пропускає, а телефон не прийняв би й сам.
        assertEquals("not_member", assertFailsWith<ApiException> {
            raw(stranger).post("/v1/rooms/${room.id}/olm", JSONObject().put("to", olena.userId).put("id", "s1").put("type", 0).put("body", "AAAA"))
        }.code)
        // Хто всередині: зайшли двоє, корідор бачить число; телефон, що зник, зникає зі списку.
        val presence = ArrayList<Event.RoomPresence>()
        kat.addListener { if (it is Event.RoomPresence) presence.add(it) }
        olena.rooms.here(room.id, true)
        kat.rooms.here(room.id, true)
        kat.sync()
        assertEquals(2, kat.rooms.room(room.id)!!.hereCount)
        assertTrue(presence.any { it.user == olena.userId && it.event == "enter" && it.nick == "Сонечко" })
        raw(kat).post("/v1/rooms/${room.id}/testage", JSONObject().put("user", olena.userId).put("ms", 200_000))
        kat.sync()
        assertEquals(1, kat.rooms.room(room.id)!!.hereCount)
        assertTrue(presence.any { it.user == olena.userId && it.event == "gone" })
        kat.rooms.refreshList(); assertEquals(1, kat.rooms.list().first().hereCount)
        // Чат кімнати — у кімнаті, а не в загальному списку чатів; адміністратор видаляє будь-яке повідомлення.
        olena.sendText(room.id, "Повідомлення в кімнаті")
        kat.sync()
        val msg = kat.messages(room.id).first { it.text == "Повідомлення в кімнаті" }
        assertNull(kat.chatList().firstOrNull { it.id == room.id })
        kat.deleteForBoth(msg)
        olena.sync()
        assertTrue(olena.messages(room.id).none { it.text == "Повідомлення в кімнаті" })
    }
}
