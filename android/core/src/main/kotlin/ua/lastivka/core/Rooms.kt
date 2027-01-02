package ua.lastivka.core

import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.GroupMember
import ua.lastivka.core.net.ApiException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * «Вітальня». Тут лише дані й сервер; голос, екран і музика — у програмі.
 *
 * 14: у людини коридори (Hall). Свій коридор один, чужих — скільки прийняли. У коридорі до 10 кімнат (Room).
 * Спільне на коридор: назва, адміністратор, прийняті люди, псевдоніми, видалені, запити, дошка, посилання.
 * Окреме в кімнаті: назва, пароль, скільки людей, чат і файли, радіо й музика.
 *
 * На сервері коридор — той самий об'єкт, що й група, з видом «кімната». Перша кімната має той самий id, що й коридор
 * (так кімнати збірок 12 і 13 стали коридорами з однією кімнатою), інші — id коридору + "0" + 8 знаків.
 * Чат кожної кімнати шифрується Megolm окремо і йде лише тим, хто має доступ (з паролем — хто його ввів).
 * Сигнали з'єднання йдуть зашифрованими Olm через кімнату: сервер перевіряє, що обоє мають до неї доступ.
 */
class Rooms internal constructor(private val m: Messenger) {

    data class Member(val id: String, var nick: String, val role: String, var here: Boolean, var name: String = "", var handle: String = "",
                      var room: String? = null, var maker: Boolean = false) {
        val isOwner get() = role == "owner"
        companion object {
            fun of(o: JSONObject) = Member(o.getString("user"), o.optString("nick"), o.optString("role", "member"), o.optBoolean("here"),
                o.optString("name").takeIf { it != "null" } ?: "", o.optString("handle").takeIf { it != "null" } ?: "",
                o.optString("room").takeIf { it.isNotEmpty() && it != "null" }, o.optBoolean("maker"))
        }
    }

    data class BoardEntry(val id: String, val ts: Long, val text: String)

    /**
     * Кімната разом зі спільним на коридор (люди, дошка, запити), щоб екран кімнати мав усе в одному місці.
     * members[i].here — чи людина саме в цій кімнаті.
     */
    data class Room(
        val id: String,
        val hall: String,
        var hallName: String = "",
        var name: String = "",
        var owner: String = "",
        var admin: Boolean = false,
        var nick: String = "",
        var members: MutableList<Member> = mutableListOf(),
        var hereCount: Int = 0,
        var playing: JSONObject? = null,
        var board: MutableList<BoardEntry> = mutableListOf(),
        var requests: MutableList<Member> = mutableListOf(),
        var removed: MutableList<Member> = mutableListOf(),
        /** Скільки людей може бути в кімнаті одночасно. */
        var max: Int = 6,
        var locked: Boolean = false,
        /** Чи я можу зайти без пароля (і отримую чат). */
        var access: Boolean = true,
        /** Чи я керую кімнатою (адміністратор коридору або той, хто її створив і має дозвіл). */
        var manage: Boolean = false,
        var creator: String = "",
        var keygen: Int = 0,
        var accessList: List<String> = emptyList(),
    ) {
        fun member(id: String) = members.firstOrNull { it.id == id }
        fun nickOf(id: String): String = member(id)?.nick ?: requests.firstOrNull { it.id == id }?.nick ?: ""
        fun here(): List<Member> = members.filter { it.here }
        val full get() = hereCount >= max
        val boardCount get() = board.size
    }

    data class Hall(
        val id: String,
        var name: String,
        var owner: String,
        var admin: Boolean,
        var nick: String,
        var maker: Boolean,
        var members: MutableList<Member>,
        var rooms: MutableList<Room>,
        var board: MutableList<BoardEntry>,
        var requests: MutableList<Member>,
        var removed: MutableList<Member>,
        var maxRooms: Int,
        var maxPeople: Int,
        var caps: List<Int>,
    ) {
        fun room(id: String) = rooms.firstOrNull { it.id == id }
        fun member(id: String) = members.firstOrNull { it.id == id }
        fun nickOf(id: String): String = member(id)?.nick ?: requests.firstOrNull { it.id == id }?.nick ?: ""
        /** Де зараз людина: id кімнати або null (у коридорі чи не тут). */
        fun whereIs(user: String): String? = member(user)?.room
        val mine get() = admin
        val canAddRoom get() = maker && rooms.size < maxRooms
    }

    private val store get() = m.store
    private val api get() = m.api

    // ---------------------------------------------------------------- що є на телефоні

    private fun hallIds(): List<String> = store.get("halls")?.split(",")?.filter { it.isNotEmpty() } ?: emptyList()

    fun halls(): List<Hall> {
        val all = hallIds().mapNotNull { hall(it) }
        return all.filter { it.admin } + all.filter { !it.admin }
    }

    fun hall(id: String): Hall? = store.get("hall_$id")?.let { try { parse(JSONObject(it)) } catch (e: Exception) { null } }

    fun ownHall(): Hall? = halls().firstOrNull { it.admin }

    /** Усі кімнати всіх коридорів (свій коридор спершу). */
    fun list(): List<Room> = halls().flatMap { it.rooms }

    /** id коридору з id кімнати: перша кімната має id коридору, інші — коридор + "0" + 8 знаків. */
    fun hallOf(roomId: String): String = if (roomId.length == 25 && roomId[16] == '0') roomId.take(16) else roomId

    fun room(id: String): Room? = hall(hallOf(id))?.room(id)

    fun isRoom(id: String) = store.get("hall_${hallOf(id)}") != null

    private fun parse(o: JSONObject): Hall {
        val me = m.userId
        val members = list(o.optJSONArray("members")).map { Member.of(it) }.toMutableList()
        val board = list(o.optJSONArray("board")).map { BoardEntry(it.optString("id"), it.optLong("ts"), it.optString("text")) }.toMutableList()
        val requests = list(o.optJSONArray("requests")).map { Member.of(it) }.toMutableList()
        val removed = list(o.optJSONArray("removed")).map { Member.of(it) }.toMutableList()
        val lim = o.optJSONObject("limits") ?: JSONObject()
        val caps = lim.optJSONArray("caps")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: listOf(2, 3, 4, 5, 6)
        val h = Hall(o.getString("id"), o.optString("name"), o.optString("owner"), o.optBoolean("admin"), o.optString("nick"), o.optBoolean("maker"),
            members, mutableListOf(), board, requests, removed, lim.optInt("rooms", 10), lim.optInt("people", 6), caps)
        for (r in list(o.optJSONArray("rooms"))) {
            val id = r.getString("id")
            val here = r.optJSONArray("here")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            val ms = members.map { it.copy(here = it.id in here) }.toMutableList()
            h.rooms.add(Room(id, h.id, h.name, r.optString("name"), h.owner, h.owner == me, h.nick, ms, here.size,
                r.optJSONObject("playing"), board, requests, removed, r.optInt("cap", 6), r.optBoolean("locked"), r.optBoolean("access", true),
                r.optBoolean("manage"), r.optString("creator"), r.optInt("keygen"),
                r.optJSONArray("access_list")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()))
        }
        return h
    }

    private fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun save(info: JSONObject): Hall {
        val h = parse(info)
        val before = hall(h.id)
        store.put("hall_${h.id}", info.toString())
        val ids = hallIds().toMutableList()
        if (h.id !in ids) { ids.add(h.id); store.put("halls", ids.joinToString(",")) }
        for (r in h.rooms) saveRoomChat(r)
        // Кімнату видалили — її чат зникає з телефона.
        before?.rooms?.filter { o -> h.room(o.id) == null }?.forEach { forgetRoomChat(it.id) }
        return h
    }

    /** Чат кімнати: той самий Megolm, що в групах; учасники — лише ті, хто має доступ, із псевдонімами. */
    private fun saveRoomChat(r: Room) {
        val g = store.group(r.id) ?: GroupInfo(r.id, r.name)
        val before = g.members.map { it.id }.toSet()
        g.name = r.name
        g.members = r.members.filter { it.id in r.accessList }.map { GroupMember(it.id, it.nick, if (it.isOwner) "owner" else "member", 0) }.toMutableList()
        val keygen = store.get("rkg_${r.id}")?.toIntOrNull() ?: 0
        // Хтось утратив доступ або поміняли чи прибрали пароль — новий ключ чату.
        if ((before - g.members.map { it.id }.toSet()).isNotEmpty() || keygen != r.keygen) { g.outPickle = ""; g.outSession = ""; g.outMembers = "" }
        store.put("rkg_${r.id}", r.keygen.toString())
        g.left = !r.access || r.members.none { it.id == m.userId }
        store.saveGroup(g)
        val chat = store.chat(r.id) ?: Chat(r.id, KIND_ROOM, r.name)
        chat.title = r.name
        store.saveChat(chat.copy(kind = KIND_ROOM))
    }

    private fun forgetRoomChat(id: String) {
        store.group(id)?.let { it.left = true; store.saveGroup(it) }
        store.put("rkg_$id", null)
        try { m.clearChat(id) } catch (e: Exception) { }
    }

    /** Коридор зник з «Вітальні» (видалили, вийшов, видалили мене). Чати його кімнат стираються з телефона. */
    internal fun forget(hallId: String) {
        val h = hall(hallId)
        store.put("hall_$hallId", null)
        store.put("rinv_$hallId", null)
        store.put("halls", hallIds().filter { it != hallId }.joinToString(","))
        h?.rooms?.forEach { forgetRoomChat(it.id) }
        if (h == null) forgetRoomChat(hallId)
        m.emitRoom(Event.RoomsChanged)
    }

    /** Збірки 12 і 13 тримали кімнати під «rooms» і «room_<id>». Чат першої кімнати лишається (той самий id). */
    private fun dropOld() {
        val old = store.get("rooms") ?: return
        for (id in old.split(",").filter { it.isNotEmpty() }) store.put("room_$id", null)
        store.put("rooms", null)
    }

    // ---------------------------------------------------------------- сервер

    /** Список «Вітальні»: коридори з кімнатами, хто де сидить. */
    fun refreshList(): List<Hall> {
        val r = api.get("/v1/halls")
        val arr = r.getJSONArray("halls")
        val seen = HashSet<String>()
        // 15: що сервер зараз не зміг прочитати — лишається, як було (раніше кімната зникала разом із чатом).
        r.optJSONArray("failed")?.let { f -> for (i in 0 until f.length()) seen.add(f.getString(i)) }
        for (i in 0 until arr.length()) seen.add(save(arr.getJSONObject(i)).id)
        for (old in hallIds()) if (old !in seen) forget(old)
        dropOld()
        recoverLost(seen)
        m.emitRoom(Event.RoomsChanged)
        return halls()
    }

    /**
     * 15: сервери 12–14 могли прибрати кімнату зі списку через короткий збій. На телефоні лишився запис про її чат,
     * а на сервері людина досі прийнята. Один раз питаємо про кожну таку; сервер повертає її у список.
     */
    private fun recoverLost(seen: Set<String>) {
        if (store.get("halls_recovered") != null) return
        var all = true
        for (c in store.chats()) {
            if (c.kind != KIND_ROOM) continue
            val id = hallOf(c.id)
            if (id.length != 16 || id in seen || hall(id) != null) continue
            try { onInfo(api.get("/v1/halls/$id?restore=1").getJSONObject("info")) }
            catch (e: ApiException) { if (e.status >= 500 || e.status == 429) all = false }
            catch (e: Exception) { all = false }
        }
        if (all) store.put("halls_recovered", "1")
    }

    /** 15: сказати екранам, що список змінився. */
    fun announce() = m.emitRoom(Event.RoomsChanged)

    /**
     * 15: «Створити кімнату» одним кроком. Перша кімната створюється разом із «вітальнею» (hallId == null).
     * Повертає id кімнати, коли вона вже є і на сервері, і в списку на телефоні.
     */
    fun create(hallId: String?, hallName: String, nick: String, name: String, cap: Int, password: String?): String {
        val own = hallId ?: run { refreshList(); ownHall()?.id }
        if (own != null) return addRoom(own, name, cap, password)
        val h = createHall(hallName, nick, name)
        val id = h.rooms.first().id
        if (cap != h.rooms.first().max) setCap(id, cap)
        if (!password.isNullOrEmpty()) setPassword(id, password)
        return id
    }

    /** Повний опис коридору (адміністратор отримує ще й справжні імена). Приймає id коридору або кімнати. */
    fun refresh(id: String): Room? { refreshHall(hallOf(id)); return room(id) }

    fun refreshHall(hallId: String): Hall? = try {
        onInfo(api.get("/v1/halls/$hallId").getJSONObject("info"))
    } catch (e: ApiException) {
        if (e.code == "not_member" || e.code == "no_room") { forget(hallId); null } else throw e
    }

    private fun onInfo(info: JSONObject): Hall {
        val h = save(info)
        for (r in h.rooms) m.emitRoom(Event.RoomChanged(r.id))
        m.emitRoom(Event.RoomChanged(h.id))
        m.emitRoom(Event.RoomsChanged)
        return h
    }

    private fun hallPost(hallId: String, path: String, body: JSONObject = JSONObject()): Hall = onInfo(api.post("/v1/halls/$hallId$path", body).getJSONObject("info"))
    private fun roomPost(roomId: String, path: String, body: JSONObject = JSONObject()): Hall = onInfo(api.post("/v1/halls/${hallOf(roomId)}/rooms/$roomId$path", body).getJSONObject("info"))

    /** Створити свій коридор і першу кімнату. */
    fun createHall(name: String, nick: String, firstRoom: String): Hall =
        onInfo(api.post("/v1/halls", JSONObject().put("name", name).put("nick", nick).put("room", firstRoom)).getJSONObject("info"))

    /** Нова кімната. password — як людина його написала (на сервер іде лише відбиток), або null. Повертає id кімнати. */
    fun addRoom(hallId: String, name: String, cap: Int, password: String?): String {
        // Телефон сам вибирає кінець id кімнати, щоб одразу порахувати відбиток пароля (він залежить від id).
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        val suffix = Crypto.random(8).joinToString("") { abc[(it.toInt() and 0xFF) % abc.length].toString() }
        val b = JSONObject().put("name", name).put("cap", cap).put("suffix", suffix)
        if (!password.isNullOrEmpty()) b.put("password", derive(hallId + "0" + suffix, password))
        val r = api.post("/v1/halls/$hallId/addroom", b)
        val id = r.getString("room")
        onInfo(r.getJSONObject("info"))
        // Якщо сервер дав інший id (такий уже був), пароль ставимо окремо.
        if (!password.isNullOrEmpty() && id != hallId + "0" + suffix) setPassword(id, password)
        return id
    }

    fun renameRoom(roomId: String, name: String): Hall = roomPost(roomId, "/edit", JSONObject().put("name", name))
    fun setCap(roomId: String, cap: Int): Hall = roomPost(roomId, "/edit", JSONObject().put("cap", cap))
    /** Поставити чи змінити пароль (null — прибрати). Сам пароль з телефона не йде. */
    fun setPassword(roomId: String, password: String?): Hall =
        roomPost(roomId, "/edit", JSONObject().put("password", if (password == null) JSONObject.NULL else derive(roomId, password)))
    fun deleteRoom(roomId: String): Hall = roomPost(roomId, "/delete")
    fun moveUp(roomId: String): Hall = roomPost(roomId, "/order", JSONObject().put("dir", -1))
    fun moveDown(roomId: String): Hall = roomPost(roomId, "/order", JSONObject().put("dir", 1))
    fun movePerson(roomId: String, user: String): Hall = roomPost(roomId, "/move", JSONObject().put("user", user))
    fun sendToHall(roomId: String, user: String): Hall = roomPost(roomId, "/out", JSONObject().put("user", user))
    fun setMaker(hallId: String, user: String, on: Boolean): Hall = hallPost(hallId, "/maker", JSONObject().put("user", user).put("on", on))
    fun renameHall(hallId: String, name: String): Hall = hallPost(hallId, "/name", JSONObject().put("name", name))

    /**
     * Зайти в кімнату. derived — відбиток пароля (derive) або null. Відповідь: ok, full, need_password, bad_password, wait (секунди в wait).
     * Попередня кімната покидається сама: одночасно людина лише в одній кімнаті.
     */
    data class Enter(val result: String, val wait: Int = 0)

    fun enter(roomId: String, derived: String?): Enter {
        val b = JSONObject().put("password", derived ?: JSONObject.NULL)
        val r = api.post("/v1/halls/${hallOf(roomId)}/rooms/$roomId/enter", b)
        r.optJSONObject("info")?.let { onInfo(it) }
        return Enter(r.optString("result"), r.optInt("wait"))
    }

    /** Вийти в коридор. */
    fun exit(hallId: String) { api.post("/v1/halls/$hallId/exit", JSONObject()); applyWhere(hallId, null, JSONObject().put("exit", m.userId)) }

    /** «Я тут» раз на хвилину поки в кімнаті. Повертає, хто зараз у тій самій кімнаті, що й я. */
    fun ping(hallId: String): List<String> {
        val r = api.post("/v1/halls/$hallId/ping", JSONObject())
        applyWhere(hallId, r.optJSONObject("where") ?: JSONObject(), null)
        val mine = r.optString("room").takeIf { it.isNotEmpty() && it != "null" } ?: return emptyList()
        return room(mine)?.here()?.map { it.id } ?: emptyList()
    }

    /** Для екрана кімнати: хто в цій кімнаті (оновлює й «Вітальню»). */
    fun here(roomId: String, inside: Boolean): List<String> {
        if (!inside) { exit(hallOf(roomId)); return emptyList() }
        if (hall(hallOf(roomId))?.whereIs(m.userId) != roomId) enter(roomId, null) else ping(hallOf(roomId))
        return room(roomId)?.here()?.map { it.id } ?: emptyList()
    }

    /** Хто в якій кімнаті — тихо оновити збережений коридор, без запиту повного опису. */
    private fun applyWhere(hallId: String, where: JSONObject?, extra: JSONObject?) {
        val raw = store.get("hall_$hallId")?.let { JSONObject(it) } ?: return
        val members = raw.optJSONArray("members") ?: return
        val map = HashMap<String, String>()
        if (where != null) for (k in where.keys()) map[k] = where.getString(k)
        for (i in 0 until members.length()) {
            val mo = members.getJSONObject(i)
            val u = mo.getString("user")
            if (where != null) { val r = map[u]; mo.put("room", r ?: JSONObject.NULL); mo.put("here", r != null) }
            if (extra?.optString("exit") == u) { mo.put("room", JSONObject.NULL); mo.put("here", false) }
        }
        val rooms = raw.optJSONArray("rooms") ?: JSONArray()
        for (i in 0 until rooms.length()) {
            val ro = rooms.getJSONObject(i)
            val id = ro.getString("id")
            val here = JSONArray()
            for (j in 0 until members.length()) { val mo = members.getJSONObject(j); if (mo.optString("room") == id) here.put(mo.getString("user")) }
            ro.put("here", here)
        }
        store.put("hall_$hallId", raw.toString())
        m.emitRoom(Event.RoomsChanged)
    }

    /** Посилання-запрошення в коридор: таємна частина лишається після #, на сервер іде лише відбиток. */
    fun inviteLink(hallId: String, renew: Boolean = false): String {
        val h = hallOf(hallId)
        var code = store.get("rinv_$h")
        if (code == null || renew) {
            code = Crypto.b64url(Crypto.random(24))
            api.post("/v1/halls/$h/invite", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))))
            store.put("rinv_$h", code)
        }
        return linkFor(code)
    }

    fun linkFor(code: String) = "${m.inviteBase.trimEnd('/')}/k#$code"

    fun cancelInvite(hallId: String) { val h = hallOf(hallId); api.post("/v1/halls/$h/uninvite", JSONObject()); store.put("rinv_$h", null) }

    fun hasInvite(hallId: String) = store.get("rinv_${hallOf(hallId)}") != null

    /** Хто й куди запрошує (без входу). */
    fun inviteInfo(code: String): JSONObject = api.get("/v1/invites/" + Crypto.b64url(Crypto.sha256(code.toByteArray())))

    /** «Приєднатися»: або одразу прийнятий (дозвіл уже був), або запит адміністраторові. state: member | requested; room — id коридору. */
    fun join(code: String, nick: String): JSONObject {
        val r = api.post("/v1/halls/join", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))).put("nick", nick))
        if (r.optString("state") == "member") r.optJSONObject("info")?.let { onInfo(it) }
        return r
    }

    fun answer(hallId: String, user: String, ok: Boolean): Hall = hallPost(hallOf(hallId), "/answer", JSONObject().put("user", user).put("ok", ok))
    fun remove(hallId: String, user: String): Hall = hallPost(hallOf(hallId), "/remove", JSONObject().put("user", user))
    fun allowAgain(hallId: String, user: String): Hall = hallPost(hallOf(hallId), "/unban", JSONObject().put("user", user))
    fun setNick(hallId: String, nick: String): Hall = hallPost(hallOf(hallId), "/nick", JSONObject().put("nick", nick))

    fun leaveForever(hallId: String) { val h = hallOf(hallId); api.post("/v1/halls/$h/leave", JSONObject()); forget(h) }
    fun deleteHall(hallId: String) { val h = hallOf(hallId); api.post("/v1/halls/$h/delete", JSONObject()); forget(h) }

    /** Радіо (url і назва), музика (назва) або нічого. Адміністратор коридору або той, хто створив кімнату; сервер перевіряє. */
    fun setPlaying(roomId: String, type: String?, title: String = "", url: String = ""): Hall {
        val p = JSONObject().put("type", type ?: JSONObject.NULL).put("title", title).put("url", url)
        return roomPost(roomId, "/playing", p)
    }

    fun boardAdd(hallId: String, text: String): Hall = hallPost(hallOf(hallId), "/board", JSONObject().put("op", "add").put("text", text))
    fun boardEdit(hallId: String, entry: String, text: String): Hall = hallPost(hallOf(hallId), "/board", JSONObject().put("op", "edit").put("id", entry).put("text", text))
    fun boardDelete(hallId: String, entry: String): Hall = hallPost(hallOf(hallId), "/board", JSONObject().put("op", "delete").put("id", entry))

    /** «Покликати всіх» у кімнату. Скільки людей покликано. */
    fun callAll(roomId: String): Int = api.post("/v1/halls/${hallOf(roomId)}/rooms/$roomId/callall", JSONObject()).optInt("called")

    // ---------------------------------------------------------------- сигнали з'єднання

    /**
     * Сигнал з'єднання людині з кімнати (пропозиція, відповідь тощо). Зашифровано Olm, як дзвінки:
     * відбиток DTLS усередині, тож голос шифрується з кінця в кінець.
     */
    fun signal(roomId: String, to: String, data: JSONObject) {
        val p = m.payload("rsig").put("room", roomId).put("d", data)
        val enc = m.encryptForPeer(to, p.toString())
        api.post("/v1/halls/${hallOf(roomId)}/rooms/$roomId/olm", JSONObject().put("to", to).put("id", p.getString("id")).put("type", enc.type).put("body", enc.body))
    }

    /**
     * Прийшло через кімнату чи коридор, розшифровано Olm. Сигнал приймаємо лише від того, хто прийнятий і має доступ до цієї кімнати
     * (телефон перевіряє ще раз після сервера). Повідомлення людині — від будь-кого з коридору.
     */
    internal fun onOlm(via: String, sender: String, p: JSONObject, serverTs: Long): Boolean {
        val hallId = hallOf(via)
        var h = hall(hallId) ?: return false
        if (h.member(sender) == null) { try { refreshHall(hallId) } catch (e: Exception) { }; h = hall(hallId) ?: return false; if (h.member(sender) == null) return false }
        return when (p.optString("k")) {
            "rsig" -> {
                val roomId = p.optString("room")
                // Старі програми (12, 13) надсилають сигнали через коридор для першої кімнати.
                val r = h.room(roomId) ?: return true
                if (hallOf(roomId) != hallId || (via != roomId && via != hallId)) return true
                if (r.locked && sender !in r.accessList) { try { refreshHall(hallId) } catch (e: Exception) { }; if (room(roomId)?.accessList?.contains(sender) != true) return true }
                m.emitRoom(Event.RoomSignal(roomId, sender, p.optJSONObject("d") ?: JSONObject()))
                true
            }
            else -> {
                // Повідомлення людині з коридору: далі як звичайний лист від неї, але відповідь піде теж через коридор.
                m.store.put("dmroom_$sender", hallId)
                val first = m.store.chat(sender) == null
                m.ensureRoomDirectChat(sender, h.nickOf(sender), h.name, first)
                false
            }
        }
    }

    /** Написати людині з коридору. Перше повідомлення попереджає в програмі, що людина побачить справжнє ім'я. */
    fun startDirect(roomOrHall: String, peer: String): Chat {
        val h = hall(hallOf(roomOrHall)) ?: throw IllegalStateException("no_room")
        store.put("dmroom_$peer", h.id)
        return m.ensureRoomDirectChat(peer, h.nickOf(peer), h.name, false)
    }

    // ---------------------------------------------------------------- службові знаки сервера

    internal fun onSystem(e: JSONObject) {
        val id = e.optString("room")
        val sub = e.optString("sub").takeIf { it.isNotEmpty() && it != "null" }
        when (e.optString("kind")) {
            "room_request" -> {
                try { refreshHall(id) } catch (x: Exception) { }
                m.emitRoom(Event.RoomRequest(id, e.optString("user"), e.optString("nick"), e.optString("user_name"), e.optString("hall").ifEmpty { hall(id)?.name ?: e.optString("name") }))
            }
            "room_added" -> { try { refreshHall(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomAdded(id, e.optString("hall").ifEmpty { hall(id)?.name ?: e.optString("name") })) }
            "room_removed" -> { forget(id); m.emitRoom(Event.RoomRemoved(id)) }
            "room_deleted" -> { val name = hall(id)?.name ?: e.optString("name"); forget(id); m.emitRoom(Event.RoomDeleted(id, name)) }
            "room_gone" -> { try { refreshHall(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomGone(id, sub ?: "", e.optString("name"))) }
            "room_out" -> { try { refreshHall(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomOut(id, sub ?: "", e.optString("name"))) }
            "room_move" -> { try { refreshHall(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomMove(id, sub ?: "", e.optString("name"))) }
            "room_changed" -> {
                val before = hall(id)
                val h = try { refreshHall(id) } catch (x: Exception) { null }
                // «Нове оголошення» — лише коли оголошень стало більше (не на виправлення чи видалення).
                if (h != null && e.optString("event") == "board" && before != null && h.board.size > before.board.size)
                    m.emitRoom(Event.RoomBoard(id, h.board.maxByOrNull { it.ts }?.text ?: ""))
            }
            "room_presence" -> {
                val where = e.optJSONObject("where")
                if (where != null) applyWhere(id, where, null)
                else {
                    // Стара форма (сервер 12): here — хто в першій кімнаті.
                    val here = e.optJSONArray("here")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                    val w = JSONObject(); for (u in here) w.put(u, id); applyWhere(id, w, null)
                }
                val roomId = sub ?: id
                val user = e.optString("user")
                m.emitRoom(Event.RoomsChanged)
                m.emitRoom(Event.RoomPresence(roomId, user, e.optString("nick").ifEmpty { hall(id)?.nickOf(user) ?: "" }, e.optString("event")))
                // Музика з телефона людини замовкає, коли вона вийшла (сервер теж її прибрав).
                val ev = e.optString("event")
                val r = room(roomId)
                if ((ev == "leave" || ev == "gone") && r?.playing?.optString("type") == "music" && (r.playing?.optString("by")?.ifEmpty { null } ?: r.owner) == user) {
                    try { refreshHall(id) } catch (x: Exception) { }
                }
            }
            "room_call" -> m.emitRoom(Event.RoomCall(sub ?: id, e.optString("name").ifEmpty { room(sub ?: id)?.name ?: "" }, e.optString("nick")))
        }
    }

    companion object {
        /** Вид чату для чату кімнати: у загальному списку чатів його немає. */
        const val KIND_ROOM = "room"

        /**
         * Відбиток пароля кімнати: PBKDF2-HMAC-SHA256, 100 000 кроків, сіль — id кімнати.
         * На сервер іде лише він; сервер додає свою сіль і зберігає SHA-256. Самого пароля ніхто, крім людей, не знає.
         */
        fun derive(roomId: String, password: String): String {
            val spec = PBEKeySpec(password.toCharArray(), ("lastivka-room:$roomId").toByteArray(), 100_000, 256)
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            spec.clearPassword()
            return Crypto.b64url(key)
        }
    }
}
