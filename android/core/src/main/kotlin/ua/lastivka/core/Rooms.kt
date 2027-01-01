package ua.lastivka.core

import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.GroupMember
import ua.lastivka.core.net.ApiException

/**
 * Завдання 12: кімнати «Вітальні». Тут лише дані й сервер; голос, екран і музика — у програмі.
 *
 * Кімната на сервері — той самий об'єкт, що й група, з видом «кімната». Чат кімнати шифрується Megolm так само,
 * як група (тому для чату є GroupInfo з псевдонімами замість імен), але в загальному списку чатів кімнати немає.
 * Сигнали з'єднання й повідомлення людині з кімнати йдуть через кімнату, зашифровані Olm: сервер сам перевіряє,
 * що обоє прийняті в цю кімнату.
 */
class Rooms internal constructor(private val m: Messenger) {

    data class Member(val id: String, var nick: String, val role: String, var here: Boolean, var name: String = "", var handle: String = "") {
        val isOwner get() = role == "owner"
        fun toJson(): JSONObject = JSONObject().put("user", id).put("nick", nick).put("role", role).put("here", here).put("name", name).put("handle", handle)
        companion object {
            fun of(o: JSONObject) = Member(o.getString("user"), o.optString("nick"), o.optString("role", "member"), o.optBoolean("here"),
                o.optString("name").takeIf { it != "null" } ?: "", o.optString("handle").takeIf { it != "null" } ?: "")
        }
    }

    data class BoardEntry(val id: String, val ts: Long, val text: String)

    data class Room(
        val id: String,
        var name: String,
        var owner: String = "",
        var admin: Boolean = false,
        var nick: String = "",
        var members: MutableList<Member> = mutableListOf(),
        var hereCount: Int = 0,
        /** Що грає: {type: radio, url, title} або {type: music, title}; null — нічого. */
        var playing: JSONObject? = null,
        var board: MutableList<BoardEntry> = mutableListOf(),
        var boardCount: Int = 0,
        var requests: MutableList<Member> = mutableListOf(),
        var removed: MutableList<Member> = mutableListOf(),
        var max: Int = 4,
    ) {
        fun member(id: String) = members.firstOrNull { it.id == id }
        fun nickOf(id: String): String = member(id)?.nick ?: requests.firstOrNull { it.id == id }?.nick ?: ""
        fun here(): List<Member> = members.filter { it.here }

        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("owner", owner).put("admin", admin).put("nick", nick)
            .put("members", JSONArray().also { a -> members.forEach { a.put(it.toJson()) } }).put("here", hereCount).put("playing", playing ?: JSONObject.NULL)
            .put("board", JSONArray().also { a -> board.forEach { a.put(JSONObject().put("id", it.id).put("ts", it.ts).put("text", it.text)) } }).put("board_n", boardCount)
            .put("requests", JSONArray().also { a -> requests.forEach { a.put(it.toJson()) } }).put("removed", JSONArray().also { a -> removed.forEach { a.put(it.toJson()) } })
            .put("max", max)

        companion object {
            fun of(o: JSONObject): Room {
                val r = Room(o.getString("id"), o.optString("name"))
                r.owner = o.optString("owner"); r.admin = o.optBoolean("admin"); r.nick = o.optString("nick")
                r.members = list(o.optJSONArray("members")).map { Member.of(it) }.toMutableList()
                r.hereCount = o.optInt("here", r.members.count { it.here })
                r.playing = o.optJSONObject("playing")
                r.board = list(o.optJSONArray("board")).map { BoardEntry(it.optString("id"), it.optLong("ts"), it.optString("text")) }.toMutableList()
                r.boardCount = o.optInt("board_n", r.board.size)
                r.requests = list(o.optJSONArray("requests")).map { Member.of(it) }.toMutableList()
                r.removed = list(o.optJSONArray("removed")).map { Member.of(it) }.toMutableList()
                r.max = o.optInt("max", 4)
                return r
            }
            private fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        }
    }

    private val store get() = m.store
    private val api get() = m.api

    // ---------------------------------------------------------------- що є на телефоні

    fun list(): List<Room> {
        val ids = store.get("rooms")?.split(",")?.filter { it.isNotEmpty() } ?: emptyList()
        val all = ids.mapNotNull { room(it) }
        val mine = all.filter { it.owner == m.userId }
        return mine + all.filter { it.owner != m.userId }
    }

    fun room(id: String): Room? = store.get("room_$id")?.let { try { Room.of(JSONObject(it)) } catch (e: Exception) { null } }

    fun ownRoom(): Room? = list().firstOrNull { it.owner == m.userId }

    fun isRoom(id: String) = store.get("room_$id") != null

    private fun save(r: Room) {
        store.put("room_${r.id}", r.toJson().toString())
        val ids = store.get("rooms")?.split(",")?.filter { it.isNotEmpty() }?.toMutableList() ?: mutableListOf()
        if (r.id !in ids) { ids.add(r.id); store.put("rooms", ids.joinToString(",")) }
        // Чат кімнати: той самий Megolm, що в групах, але в учасниках — псевдоніми, а в списку чатів його немає.
        val g = store.group(r.id) ?: GroupInfo(r.id, r.name)
        val before = g.members.map { it.id }.toSet()
        g.name = r.name
        g.members = r.members.map { GroupMember(it.id, it.nick, if (it.isOwner) "owner" else "member", 0) }.toMutableList()
        if ((before - g.members.map { it.id }.toSet()).isNotEmpty()) { g.outPickle = ""; g.outSession = ""; g.outMembers = "" }
        g.left = r.members.none { it.id == m.userId }
        store.saveGroup(g)
        val chat = store.chat(r.id) ?: Chat(r.id, KIND_ROOM, r.name)
        chat.title = r.name
        store.saveChat(chat.copy(kind = KIND_ROOM))
    }

    /** Кімната зникла з «Вітальні» (видалили, вийшов, видалили мене). Чат кімнати стирається з телефона. */
    internal fun forget(id: String) {
        store.put("room_$id", null)
        store.put("rinv_$id", null)
        val ids = store.get("rooms")?.split(",")?.filter { it.isNotEmpty() && it != id } ?: emptyList()
        store.put("rooms", ids.joinToString(","))
        store.group(id)?.let { it.left = true; store.saveGroup(it) }
        try { m.clearChat(id) } catch (e: Exception) { }
        m.emitRoom(Event.RoomsChanged)
    }

    // ---------------------------------------------------------------- сервер

    /** Список «Вітальні»: назви, скільки людей усередині, що грає. */
    fun refreshList(): List<Room> {
        val r = api.get("/v1/rooms")
        val arr = r.getJSONArray("rooms")
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("id"); seen.add(id)
            val room = room(id) ?: Room(id, o.optString("name"))
            room.name = o.optString("name", room.name); room.owner = o.optString("owner", room.owner)
            room.admin = room.owner == m.userId; room.nick = o.optString("nick", room.nick)
            room.hereCount = o.optInt("here"); room.playing = o.optJSONObject("playing"); room.boardCount = o.optInt("board")
            save(room)
            if (room.members.isEmpty()) try { refresh(id) } catch (e: Exception) { }
        }
        for (old in list()) if (old.id !in seen) forget(old.id)
        m.emitRoom(Event.RoomsChanged)
        return list()
    }

    /** Повний опис кімнати (адміністратор отримує ще й справжні імена). */
    fun refresh(id: String): Room? = try {
        onInfo(api.get("/v1/rooms/$id").getJSONObject("info"))
    } catch (e: ApiException) {
        if (e.code == "not_member" || e.code == "no_room") { forget(id); null } else throw e
    }

    private fun onInfo(info: JSONObject): Room {
        val r = Room.of(info)
        r.hereCount = r.members.count { it.here }
        save(r)
        m.emitRoom(Event.RoomChanged(r.id))
        m.emitRoom(Event.RoomsChanged)
        return r
    }

    fun create(name: String, nick: String): Room {
        val r = api.post("/v1/rooms", JSONObject().put("name", name).put("nick", nick))
        return onInfo(r.getJSONObject("info"))
    }

    /** Посилання-запрошення: таємна частина лишається після #, на сервер іде лише відбиток. */
    fun inviteLink(id: String, renew: Boolean = false): String {
        var code = store.get("rinv_$id")
        if (code == null || renew) {
            code = Crypto.b64url(Crypto.random(24))
            api.post("/v1/rooms/$id/invite", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))))
            store.put("rinv_$id", code)
        }
        return linkFor(code)
    }

    fun linkFor(code: String) = "${m.inviteBase.trimEnd('/')}/k#$code"

    fun cancelInvite(id: String) { api.post("/v1/rooms/$id/uninvite", JSONObject()); store.put("rinv_$id", null) }

    fun hasInvite(id: String) = store.get("rinv_$id") != null

    /** Хто й куди запрошує (без входу). */
    fun inviteInfo(code: String): JSONObject = api.get("/v1/invites/" + Crypto.b64url(Crypto.sha256(code.toByteArray())))

    /** «Приєднатися»: або одразу учасник (дозвіл уже був), або запит адміністраторові. Повертає state: member | requested. */
    fun join(code: String, nick: String): JSONObject {
        val r = api.post("/v1/rooms/join", JSONObject().put("hash", Crypto.b64url(Crypto.sha256(code.toByteArray()))).put("nick", nick))
        if (r.optString("state") == "member") r.optJSONObject("info")?.let { onInfo(it) }
        return r
    }

    fun answer(id: String, user: String, ok: Boolean): Room = onInfo(api.post("/v1/rooms/$id/answer", JSONObject().put("user", user).put("ok", ok)).getJSONObject("info"))
    fun remove(id: String, user: String): Room = onInfo(api.post("/v1/rooms/$id/remove", JSONObject().put("user", user)).getJSONObject("info"))
    fun allowAgain(id: String, user: String): Room = onInfo(api.post("/v1/rooms/$id/unban", JSONObject().put("user", user)).getJSONObject("info"))
    fun setNick(id: String, nick: String): Room = onInfo(api.post("/v1/rooms/$id/nick", JSONObject().put("nick", nick)).getJSONObject("info"))
    fun rename(id: String, name: String): Room = onInfo(api.post("/v1/rooms/$id/name", JSONObject().put("name", name)).getJSONObject("info"))

    fun leaveForever(id: String) { api.post("/v1/rooms/$id/leave", JSONObject()); forget(id) }
    fun delete(id: String) { api.post("/v1/rooms/$id/delete", JSONObject()); forget(id) }

    /** Радіо (url і назва), музика (назва) або нічого. Лише адміністратор; сервер перевіряє. */
    fun setPlaying(id: String, type: String?, title: String = "", url: String = ""): Room {
        val p = JSONObject().put("type", type ?: JSONObject.NULL).put("title", title).put("url", url)
        return onInfo(api.post("/v1/rooms/$id/playing", p).getJSONObject("info"))
    }

    fun boardAdd(id: String, text: String): Room = onInfo(api.post("/v1/rooms/$id/board", JSONObject().put("op", "add").put("text", text)).getJSONObject("info"))
    fun boardEdit(id: String, entry: String, text: String): Room = onInfo(api.post("/v1/rooms/$id/board", JSONObject().put("op", "edit").put("id", entry).put("text", text)).getJSONObject("info"))
    fun boardDelete(id: String, entry: String): Room = onInfo(api.post("/v1/rooms/$id/board", JSONObject().put("op", "delete").put("id", entry)).getJSONObject("info"))

    /** «Покликати всіх». Скільки людей покликано. */
    fun callAll(id: String): Int = api.post("/v1/rooms/$id/callall", JSONObject()).optInt("called")

    /** «Я тут» раз на хвилину поки в кімнаті; inside = false — вийшов. Повертає, хто зараз усередині. */
    fun here(id: String, inside: Boolean): List<String> {
        val arr = api.post("/v1/rooms/$id/here", JSONObject().put("inside", inside)).getJSONArray("here")
        val ids = (0 until arr.length()).map { arr.getString(it) }
        room(id)?.let { r -> r.members.forEach { it.here = it.id in ids }; r.hereCount = ids.size; save(r) }
        m.emitRoom(Event.RoomsChanged)
        return ids
    }

    // ---------------------------------------------------------------- сигнали з'єднання

    /**
     * Сигнал з'єднання людині з кімнати (пропозиція, відповідь тощо). Зашифровано Olm, як дзвінки:
     * відбиток DTLS усередині, тож голос шифрується з кінця в кінець.
     */
    fun signal(id: String, to: String, data: JSONObject) {
        val p = m.payload("rsig").put("room", id).put("d", data)
        val enc = m.encryptForPeer(to, p.toString())
        api.post("/v1/rooms/$id/olm", JSONObject().put("to", to).put("id", p.getString("id")).put("type", enc.type).put("body", enc.body))
    }

    /** Прийшло через кімнату, розшифровано Olm. Приймаємо лише від прийнятих учасників цієї кімнати. */
    internal fun onOlm(room: String, sender: String, p: JSONObject, serverTs: Long): Boolean {
        val r = room(room) ?: return false
        if (r.member(sender) == null) { try { refresh(room) } catch (e: Exception) { }; if (room(room)?.member(sender) == null) return false }
        return when (p.optString("k")) {
            "rsig" -> { if (p.optString("room") == room) m.emitRoom(Event.RoomSignal(room, sender, p.optJSONObject("d") ?: JSONObject())); true }
            else -> {
                // Повідомлення людині з кімнати: далі як звичайний лист від неї, але відповідь піде теж через кімнату.
                m.store.put("dmroom_$sender", room)
                val first = m.store.chat(sender) == null
                m.ensureRoomDirectChat(sender, r.nickOf(sender), r.name, first)
                false
            }
        }
    }

    /** Написати людині з кімнати. Перше повідомлення попереджає в програмі, що людина побачить справжнє ім'я. */
    fun startDirect(room: String, peer: String): Chat {
        val r = room(room) ?: throw IllegalStateException("no_room")
        store.put("dmroom_$peer", room)
        return m.ensureRoomDirectChat(peer, r.nickOf(peer), r.name, false)
    }

    // ---------------------------------------------------------------- службові знаки сервера

    internal fun onSystem(e: JSONObject) {
        val id = e.optString("room")
        when (e.optString("kind")) {
            "room_request" -> { try { refresh(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomRequest(id, e.optString("user"), e.optString("nick"), e.optString("user_name"), e.optString("name"))) }
            "room_added" -> { try { refresh(id) } catch (x: Exception) { }; m.emitRoom(Event.RoomAdded(id, e.optString("name"))) }
            "room_removed" -> { forget(id); m.emitRoom(Event.RoomRemoved(id)) }
            "room_deleted" -> { val name = room(id)?.name ?: e.optString("name"); forget(id); m.emitRoom(Event.RoomDeleted(id, name)) }
            "room_changed" -> {
                val before = room(id)
                val r = try { refresh(id) } catch (x: Exception) { null }
                // «Нове оголошення» — лише коли оголошень стало більше (не на виправлення чи видалення).
                if (r != null && e.optString("event") == "board" && before != null && r.board.size > before.board.size)
                    m.emitRoom(Event.RoomBoard(id, r.board.maxByOrNull { it.ts }?.text ?: ""))
            }
            "room_presence" -> {
                val here = e.optJSONArray("here")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                room(id)?.let { r ->
                    r.members.forEach { it.here = it.id in here }; r.hereCount = here.size
                    // Адміністратор вийшов — його музика зупинилася (сервер теж її прибрав).
                    val ev = e.optString("event")
                    if ((ev == "leave" || ev == "gone") && e.optString("user") == r.owner && r.playing?.optString("type") == "music") { r.playing = null; save(r); m.emitRoom(Event.RoomChanged(id)) }
                    else save(r)
                }
                m.emitRoom(Event.RoomsChanged)
                m.emitRoom(Event.RoomPresence(id, e.optString("user"), e.optString("nick").ifEmpty { room(id)?.nickOf(e.optString("user")) ?: "" }, e.optString("event")))
            }
            "room_call" -> m.emitRoom(Event.RoomCall(id, e.optString("name").ifEmpty { room(id)?.name ?: "" }, e.optString("nick")))
        }
    }

    companion object {
        /** Вид чату для чату кімнати: у загальному списку чатів його немає. */
        const val KIND_ROOM = "room"
    }
}
