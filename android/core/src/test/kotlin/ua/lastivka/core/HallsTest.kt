package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Завдання 14: коридор із кількома кімнатами проти справжнього сервера (wrangler dev). Розділ 17 завдання. */
class HallsTest {
    private val server = System.getProperty("lastivka.server").orEmpty()

    private fun phone(name: String): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        val m = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files"))
        m.register(name)
        return m
    }

    private fun raw(m: Messenger) = Api(server).also { it.token = m.store.get("token") }

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty(), "сервер не запущено") }

    /** Володимир створює коридор «Ніка» і приймає людей одним посиланням. */
    private fun hallWith(owner: Messenger, vararg guests: Pair<Messenger, String>): Rooms.Hall {
        val h = owner.rooms.createHall("Ніка", "Володимир", "Розмови")
        val code = owner.rooms.inviteLink(h.id).substringAfter("/k#")
        for ((g, nick) in guests) {
            assertEquals("requested", g.rooms.join(code, nick).optString("state"))
            owner.sync()
            owner.rooms.answer(h.id, g.userId, true)
            g.sync()
        }
        return owner.rooms.refreshHall(h.id)!!
    }

    @Test fun tenRoomsOneOwnHall() {
        val vova = phone("Володимир")
        val h = vova.rooms.createHall("Ніка", "Володимир", "Розмови")
        assertEquals(listOf("Розмови"), h.rooms.map { it.name })
        assertEquals(h.id, h.rooms.single().id)
        for (i in 2..10) vova.rooms.addRoom(h.id, "Кімната $i", 6, null)
        assertEquals(10, vova.rooms.hall(h.id)!!.rooms.size)
        assertEquals("rooms_full", assertFailsWith<ApiException> { vova.rooms.addRoom(h.id, "Одинадцята", 6, null) }.code)
        assertEquals("own_hall_exists", assertFailsWith<ApiException> { vova.rooms.createHall("Другий", "Володимир", "Кімната") }.code)
        // Обмеження приходять із сервера.
        val hall = vova.rooms.hall(h.id)!!
        assertEquals(10, hall.maxRooms); assertEquals(6, hall.maxPeople); assertEquals(listOf(2, 3, 4, 5, 6), hall.caps)
        // Порядок: «Вище», «Нижче».
        val last = hall.rooms.last().id
        vova.rooms.moveUp(last)
        assertEquals(last, vova.rooms.hall(h.id)!!.rooms[8].id)
        // Видалити кімнату; останню теж можна.
        for (r in vova.rooms.hall(h.id)!!.rooms) vova.rooms.deleteRoom(r.id)
        assertTrue(vova.rooms.hall(h.id)!!.rooms.isEmpty())
    }

    /** 15: «Створити кімнату» одним кроком: перша разом із «вітальнею», далі — у ній самій; нічого не зникає. */
    @Test fun createRoomInOneStep() {
        val m = phone("Олена")
        val first = m.rooms.create(null, "Вітальня: Олена", "Олена", "Розмови", 3, null)
        assertEquals(listOf("Розмови"), m.rooms.refreshList().single().rooms.map { it.name })
        assertEquals("Вітальня: Олена", m.rooms.ownHall()!!.name)
        assertEquals(3, m.rooms.room(first)!!.max)
        // Телефон «забув» список (порожня «Вітальня»), а на сервері вона є: друга кімната стає в ту саму вітальню, а не дає помилку.
        m.store.put("halls", null)
        assertTrue(m.rooms.halls().isEmpty())
        val second = m.rooms.create(null, "Вітальня: Олена", "Олена", "Музика", 6, "сонце1")
        assertEquals(listOf("Розмови", "Музика"), m.rooms.refreshList().single().rooms.map { it.name })
        assertTrue(m.rooms.room(second)!!.locked)
        // Перша кімната одразу з паролем.
        val n = phone("Ігор")
        val locked = n.rooms.create(null, "Вітальня: Ігор", "Ігор", "Таємна", 2, "сонце1")
        assertTrue(n.rooms.refreshList().single().rooms.single().let { it.id == locked && it.locked && it.max == 2 })
    }

    @Test fun oneInviteOpensAllRoomsAndSixPeople() {
        val vova = phone("Володимир"); val ola = phone("Оля")
        val h = hallWith(vova, ola to "Сонечко")
        val music = vova.rooms.addRoom(h.id, "Музика", 6, null)
        ola.sync()
        // Нова кімната з'являється сама, без нового дозволу.
        assertEquals(listOf("Розмови", "Музика"), ola.rooms.hall(h.id)!!.rooms.map { it.name })
        assertEquals("ok", ola.rooms.enter(music, null).result)
        assertEquals(music, ola.rooms.hall(h.id)!!.whereIs(ola.userId))
        // Сторінка запрошення каже, у який коридор.
        val info = ola.rooms.inviteInfo(vova.rooms.inviteLink(h.id).substringAfter("/k#"))
        assertEquals("Ніка", info.getString("name"))
    }

    @Test fun capacityPerRoom() {
        val vova = phone("Володимир"); val a = phone("Андрій"); val b = phone("Богдан")
        val h = hallWith(vova, a to "Андрій", b to "Богдан")
        val small = vova.rooms.addRoom(h.id, "Удвох", 2, null)
        assertEquals("ok", vova.rooms.enter(small, null).result)
        assertEquals("ok", a.rooms.enter(small, null).result)
        assertEquals("full", b.rooms.enter(small, null).result)
        // Людина лишилася там, де була (у коридорі).
        b.rooms.refreshHall(h.id)
        assertNull(b.rooms.hall(h.id)!!.whereIs(b.userId))
        vova.rooms.setCap(small, 3)
        assertEquals("ok", b.rooms.enter(small, null).result)
        assertEquals(3, b.rooms.room(small)!!.hereCount)
    }

    @Test fun movingNeverInTwoRooms() {
        val vova = phone("Володимир"); val ola = phone("Оля")
        val h = hallWith(vova, ola to "Оля")
        val music = vova.rooms.addRoom(h.id, "Музика", 6, null)
        val help = vova.rooms.addRoom(h.id, "Допомога", 6, null)
        for (r in listOf(h.id, music, help, music, h.id)) {
            assertEquals("ok", ola.rooms.enter(r, null).result)
            vova.rooms.refreshHall(h.id)
            val hall = vova.rooms.hall(h.id)!!
            assertEquals(1, hall.rooms.sumOf { it.hereCount })
            assertEquals(r, hall.whereIs(ola.userId))
        }
        // «Назад» — у коридор.
        ola.rooms.exit(h.id)
        vova.rooms.refreshHall(h.id)
        assertEquals(0, vova.rooms.hall(h.id)!!.rooms.sumOf { it.hereCount })
        // Вхід і вихід бачать усі в коридорі (тихо, числом).
        val presence = ArrayList<Event.RoomPresence>()
        vova.addListener { if (it is Event.RoomPresence) presence.add(it) }
        ola.rooms.enter(music, null); ola.rooms.enter(help, null)
        vova.sync()
        assertTrue(presence.any { it.room == music && it.event == "enter" && it.user == ola.userId })
        assertTrue(presence.any { it.room == music && it.event == "leave" })
        assertTrue(presence.any { it.room == help && it.event == "enter" })
        assertEquals(help, vova.rooms.hall(h.id)!!.whereIs(ola.userId))
    }

    @Test fun passwordRoom() {
        val vova = phone("Володимир"); val ola = phone("Оля"); val ivan = phone("Іван")
        val h = hallWith(vova, ola to "Оля", ivan to "Іван")
        val help = vova.rooms.addRoom(h.id, "Допомога", 6, "сова1234")
        ola.sync(); ivan.sync()
        val seen = ola.rooms.room(help)!!
        assertTrue(seen.locked); assertFalse(seen.access)
        // Адміністратор заходить без пароля.
        assertEquals("ok", vova.rooms.enter(help, null).result)
        // Без пароля і з неправильним — ні.
        assertEquals("need_password", ola.rooms.enter(help, null).result)
        assertEquals("bad_password", ola.rooms.enter(help, Rooms.derive(help, "сова0000")).result)
        // В обхід програми: сигнали, ключі чату й повідомлення — ні.
        assertEquals("no_access", assertFailsWith<ApiException> { ola.rooms.signal(help, vova.userId, JSONObject().put("t", "offer")) }.code)
        assertEquals("no_access", assertFailsWith<ApiException> {
            raw(ola).post("/v1/groups/$help/send", JSONObject().put("id", "m1").put("body", "{}"))
        }.code)
        assertEquals("not_member", assertFailsWith<ApiException> {
            raw(vova).post("/v1/groups/$help/key", JSONObject().put("to", ola.userId).put("id", "k1").put("type", 0).put("body", "AAAA"))
        }.code)
        vova.sendText(help, "Таємна розмова")
        ola.sync()
        assertTrue(ola.messages(help).none { it.text == "Таємна розмова" })
        // Правильний пароль.
        assertEquals("ok", ola.rooms.enter(help, Rooms.derive(help, "сова1234")).result)
        assertTrue(ola.rooms.room(help)!!.access)
        vova.sync()
        vova.sendText(help, "Тепер чути")
        ola.sync()
        assertTrue(ola.messages(help).any { it.text == "Тепер чути" })
        // П'ять невдалих спроб — пауза 5 хвилин (рахує сервер).
        repeat(4) { assertEquals("bad_password", ivan.rooms.enter(help, Rooms.derive(help, "ні$it")).result) }
        val fifth = ivan.rooms.enter(help, Rooms.derive(help, "ні5"))
        assertEquals("wait", fifth.result); assertTrue(fifth.wait in 290..300)
        assertEquals("wait", ivan.rooms.enter(help, Rooms.derive(help, "сова1234")).result)
        // Зміна пароля: хто всередині — лишається; хто вийшов — потрібен новий.
        vova.rooms.setPassword(help, "сорока99")
        ola.rooms.refreshHall(h.id)
        assertTrue(ola.rooms.room(help)!!.access)
        ola.rooms.exit(h.id)
        assertEquals("bad_password", ola.rooms.enter(help, Rooms.derive(help, "сова1234")).result)
        assertEquals("ok", ola.rooms.enter(help, Rooms.derive(help, "сорока99")).result)
        // Ключ чату міняється разом із паролем.
        val kg = vova.rooms.room(help)!!.keygen
        vova.rooms.setPassword(help, null)
        assertNotEquals(kg, vova.rooms.room(help)!!.keygen)
        assertFalse(vova.rooms.room(help)!!.locked)
        // Самого пароля сервер не бачить: у відповіді його немає.
        val text = raw(vova).get("/v1/halls/${h.id}").toString()
        assertFalse(text.contains("сова1234")); assertFalse(text.contains("сорока99"))
    }

    @Test fun adminMovesPeople() {
        val vova = phone("Володимир"); val ola = phone("Оля"); val ivan = phone("Іван")
        val h = hallWith(vova, ola to "Оля", ivan to "Іван")
        val help = vova.rooms.addRoom(h.id, "Допомога", 2, "сова1234")
        val moved = ArrayList<Event.RoomMove>()
        ola.addListener { if (it is Event.RoomMove) moved.add(it) }
        assertEquals("ok", ola.rooms.enter(h.id, null).result)
        vova.rooms.movePerson(help, ola.userId)
        ola.sync()
        assertEquals("Допомога", moved.single().name)
        // Без пароля, але лише цей раз.
        assertEquals("ok", ola.rooms.enter(help, null).result)
        ola.rooms.exit(h.id)
        assertEquals("need_password", ola.rooms.enter(help, null).result)
        // У повну кімнату перевести не можна.
        vova.rooms.enter(help, null); ivan.rooms.enter(help, Rooms.derive(help, "сова1234"))
        assertEquals("room_full", assertFailsWith<ApiException> { vova.rooms.movePerson(help, ola.userId) }.code)
        // Звичайний учасник переводити не може.
        assertEquals("not_admin", assertFailsWith<ApiException> { ivan.rooms.movePerson(h.id, ola.userId) }.code)
    }

    @Test fun whoMayCreateAndManage() {
        val vova = phone("Володимир"); val ola = phone("Оля"); val ivan = phone("Іван")
        val h = hallWith(vova, ola to "Оля", ivan to "Іван")
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.addRoom(h.id, "Моя", 4, null) }.code)
        vova.rooms.setMaker(h.id, ola.userId, true)
        ola.sync()
        assertTrue(ola.rooms.hall(h.id)!!.maker)
        val mine = ola.rooms.addRoom(h.id, "Олина", 4, null)
        assertTrue(ola.rooms.room(mine)!!.manage)
        // Своєю керує: назва, пароль, кількість, радіо, вивести людину; чужою — ні.
        ola.rooms.renameRoom(mine, "Олина кімната")
        ola.rooms.setPlaying(mine, "radio", "Радіо", "http://radio.example/stream.mp3")
        ivan.rooms.enter(mine, null)
        ola.rooms.sendToHall(mine, ivan.userId)
        ivan.rooms.refreshHall(h.id)
        assertNull(ivan.rooms.hall(h.id)!!.whereIs(ivan.userId))
        vova.rooms.enter(mine, null)
        assertEquals("owner", assertFailsWith<ApiException> { ola.rooms.sendToHall(mine, vova.userId) }.code)
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.renameRoom(h.id, "Чуже") }.code)
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.setPlaying(h.id, "radio", "Радіо", "http://radio.example/stream.mp3") }.code)
        // Запрошувати й видаляти з коридору не може.
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.inviteLink(h.id) }.code)
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.remove(h.id, ivan.userId) }.code)
        // Дозвіл забрали — кімната лишається, керує адміністратор.
        vova.rooms.setMaker(h.id, ola.userId, false)
        assertEquals("not_admin", assertFailsWith<ApiException> { ola.rooms.renameRoom(mine, "Ще раз") }.code)
        assertEquals("Олина кімната", vova.rooms.room(mine)!!.name)
        vova.rooms.renameRoom(mine, "Кімната Олі")
    }

    @Test fun removedLeavesAnyRoomAndOldLinkFails() {
        val vova = phone("Володимир"); val ola = phone("Оля")
        val h = hallWith(vova, ola to "Оля")
        val music = vova.rooms.addRoom(h.id, "Музика", 6, null)
        val code = vova.rooms.inviteLink(h.id).substringAfter("/k#")
        ola.rooms.enter(music, null)
        vova.rooms.remove(h.id, ola.userId)
        vova.rooms.refreshHall(h.id)
        assertEquals(0, vova.rooms.room(music)!!.hereCount)
        assertEquals("banned", assertFailsWith<ApiException> { ola.rooms.join(code, "Оля") }.code)
        assertEquals("not_member", assertFailsWith<ApiException> { raw(ola).post("/v1/halls/${h.id}/rooms/$music/enter", JSONObject()) }.code)
    }

    @Test fun vanishedPhoneFreesPlace() {
        val vova = phone("Володимир"); val ola = phone("Оля"); val ivan = phone("Іван")
        val h = hallWith(vova, ola to "Оля", ivan to "Іван")
        val small = vova.rooms.addRoom(h.id, "Удвох", 2, null)
        vova.rooms.enter(small, null); ola.rooms.enter(small, null)
        assertEquals("full", ivan.rooms.enter(small, null).result)
        raw(vova).post("/v1/halls/${h.id}/testage", JSONObject().put("user", ola.userId).put("ms", 200_000))
        assertEquals("ok", ivan.rooms.enter(small, null).result)
    }

    /** Кімнати збірок 12 і 13: стара програма (шляхи /v1/rooms) і нова бачать одне й те саме. */
    @Test fun oldAppsKeepWorking() {
        val vova = phone("Володимир"); val ola = phone("Оля")
        // Стара програма створює кімнату й запрошує так, як у 12.
        val made = raw(vova).post("/v1/rooms", JSONObject().put("name", "Вітальня з каміном").put("nick", "Вова"))
        val id = made.getString("room")
        val code = Crypto.b64url(Crypto.random(24))
        raw(vova).post("/v1/rooms/$id/invite", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))))
        assertEquals("requested", raw(ola).post("/v1/rooms/join", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))).put("nick", "Оля")).getString("state"))
        raw(vova).post("/v1/rooms/$id/answer", JSONObject().put("user", ola.userId).put("ok", true))
        raw(vova).post("/v1/rooms/$id/board", JSONObject().put("op", "add").put("text", "Щовечора о восьмій"))
        // Нова програма бачить коридор з однією кімнатою з тією самою назвою; люди, псевдоніми й дошка на місці.
        val h = vova.rooms.refreshList().single()
        assertEquals("Вітальня з каміном", h.name)
        assertEquals(listOf(id), h.rooms.map { it.id }); assertEquals("Вітальня з каміном", h.rooms.single().name)
        assertEquals(setOf("Вова", "Оля"), h.members.map { it.nick }.toSet())
        assertEquals("Щовечора о восьмій", h.board.single().text)
        // Старе посилання (/k#код) веде в цей самий коридор.
        assertEquals("member", ola.rooms.join(code, "Оля").getString("state"))
        // Стара програма заходить у першу кімнату, а нова це бачить.
        raw(ola).post("/v1/rooms/$id/here", JSONObject().put("inside", true))
        vova.rooms.refreshHall(id)
        assertEquals(id, vova.rooms.hall(id)!!.whereIs(ola.userId))
        // Нові кімнати стара програма не бачить і не падає; якщо перша з паролем — бачить прохання оновитися.
        vova.rooms.addRoom(id, "Музика", 6, null)
        assertEquals("Вітальня з каміном", raw(ola).get("/v1/rooms/$id").getJSONObject("info").getString("name"))
        vova.rooms.setPassword(id, "сова1234")
        raw(ola).post("/v1/rooms/$id/here", JSONObject().put("inside", false))
        val old = raw(ola).get("/v1/rooms").getJSONArray("rooms").getJSONObject(0)
        assertTrue(old.getString("name").contains("оновіть Ластівку"))
        assertEquals("update_required", assertFailsWith<ApiException> { raw(ola).post("/v1/rooms/$id/here", JSONObject().put("inside", true)) }.code)
    }
}
