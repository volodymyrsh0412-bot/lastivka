package ua.lastivka.core.model

import org.json.JSONArray
import org.json.JSONObject

/** Друг або інша людина, з якою є зв'язок. */
data class Contact(
    val id: String,
    var name: String,
    var state: String,          // friend, incoming, requested, blocked, deleted, none
    var ed25519: String = "",
    var curve25519: String = "",
    var verified: Boolean = false,
    var keyChanged: Boolean = false,
    var lastSeen: Long = 0,
    var about: String = "",
    var handle: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("state", state).put("ed", ed25519)
        .put("cv", curve25519).put("verified", verified).put("kc", keyChanged).put("seen", lastSeen).put("about", about).put("handle", handle)

    companion object {
        fun fromJson(o: JSONObject) = Contact(o.getString("id"), o.optString("name"), o.optString("state", "none"), o.optString("ed"),
            o.optString("cv"), o.optBoolean("verified"), o.optBoolean("kc"), o.optLong("seen"), o.optString("about"), o.optString("handle"))
    }
}

object ChatKind {
    const val DIRECT = "direct"; const val GROUP = "group"
    /** «Збережене»: чат із собою для нотаток і файлів. Живе лише на телефоні (і в копії). */
    const val SAVED = "saved"
    const val SAVED_ID = "saved"
}

/** Чат: на двох (id = id друга) або група (id = id групи). */
data class Chat(
    val id: String,
    val kind: String,
    var title: String,
    var lastText: String = "",
    var lastKind: String = "",
    var lastTs: Long = 0,
    var unread: Int = 0,
    var pinned: Boolean = false,
    var muted: Boolean = false,
    var draft: String = "",
    var lastOutgoing: Boolean = false,
    /** Звук вимкнено до цього часу (мс). Long.MAX_VALUE — назавжди. 0 — звук є. */
    var mutedUntil: Long = 0,
    /** Своя мелодія чату: "" — як для всіх, "none" — без звуку, інакше адреса звуку. */
    var sound: String = "",
    /** Автовидалення нових повідомлень через стільки секунд. 0 — вимкнено. */
    var ttl: Long = 0,
    /** Закріплені повідомлення (id через кому), найновіше в кінці. */
    var pins: String = "",
    /** Своя папка чату ("" — без папки). */
    var folder: String = "",
    /** В архіві: не показується серед усіх чатів. */
    var archived: Boolean = false,
) {
    val pinList: List<String> get() = pins.split(",").filter { it.isNotEmpty() }

    /** Звук вимкнено зараз. Після закінчення строку вмикається сам. */
    fun isMuted(now: Long = System.currentTimeMillis()): Boolean = muted || mutedUntil > now

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("title", title).put("lt", lastText).put("lk", lastKind)
        .put("ts", lastTs).put("unread", unread).put("pinned", pinned).put("muted", muted).put("draft", draft).put("lo", lastOutgoing)
        .put("mu", mutedUntil).put("snd", sound).put("ttl", ttl).put("pins", pins).put("fold", folder).put("arch", archived)

    companion object {
        /** 13: чернетка лише з пробілів і порожніх рядків — не чернетка (і та, що вже збереглася на телефоні). */
        fun cleanDraft(d: String): String = if (d.isBlank()) "" else d

        fun fromJson(o: JSONObject) = Chat(o.getString("id"), o.optString("kind", ChatKind.DIRECT), o.optString("title"), o.optString("lt"),
            o.optString("lk"), o.optLong("ts"), o.optInt("unread"), o.optBoolean("pinned"), o.optBoolean("muted"), cleanDraft(o.optString("draft")), o.optBoolean("lo"),
            o.optLong("mu"), o.optString("snd"), o.optLong("ttl"), o.optString("pins"), o.optString("fold"), o.optBoolean("arch"))
    }
}

object MsgKind {
    const val TEXT = "text"
    const val VOICE = "voice"
    const val PHOTO = "photo"
    const val FILE = "file"
    const val VIDEO = "video"
    const val SYSTEM = "system"
    const val UNDECRYPTABLE = "bad"
    const val POLL = "poll"
    const val CONTACT = "contact"
    const val LOCATION = "location"
    /** 12 (ніч), розділ 22.2: список справ. Стара програма бачить текст-заміну. */
    const val TODO = "todo"
}

object MsgStatus {
    const val SENDING = 0
    const val SENT = 1
    const val DELIVERED = 2
    const val READ = 3
    const val FAILED = -1
    const val RECEIVED = 10
}

/** Вкладення: зашифрований файл на сервері або на Google Диску. */
data class Media(
    var blob: String = "",       // id файлу на сервері
    var key: String = "",        // ключ AES (base64), лише в зашифрованому повідомленні
    var iv: String = "",
    var size: Long = 0,
    var mime: String = "",
    var name: String = "",
    var duration: Long = 0,      // мілісекунди для голосових
    var local: String = "",      // шлях до файлу на телефоні, якщо вже завантажено
    var drive: String = "",      // id файлу на Google Диску для великих файлів
    var width: Int = 0,
    var height: Int = 0,
    var onDrive: Boolean = false, // прибрано з телефона, бо є копія на Диску
) {
    fun toJson(withLocal: Boolean = true): JSONObject {
        val o = JSONObject().put("blob", blob).put("key", key).put("iv", iv).put("size", size).put("mime", mime).put("name", name)
            .put("dur", duration).put("drive", drive).put("w", width).put("h", height)
        if (withLocal) o.put("local", local).put("od", onDrive)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) null else Media(o.optString("blob"), o.optString("key"), o.optString("iv"), o.optLong("size"),
            o.optString("mime"), o.optString("name"), o.optLong("dur"), o.optString("local"), o.optString("drive"), o.optInt("w"), o.optInt("h"), o.optBoolean("od"))
    }
}

data class Message(
    var localId: Long = 0,
    val chatId: String,
    val msgId: String,
    val sender: String,
    var ts: Long,
    var kind: String,
    var text: String = "",
    var status: Int = MsgStatus.SENDING,
    var outgoing: Boolean = false,
    var media: Media? = null,
    var replyTo: String = "",
    var forwarded: Boolean = false,
    var edited: Boolean = false,
    var deleted: Boolean = false,
    var reactions: JSONObject = JSONObject(), // user -> emoji
    var readAt: Long = 0,
    /** Коли повідомлення видалиться само (мс). 0 — ніколи. */
    var expireAt: Long = 0,
    /** Надіслано без звуку: у друга сповіщення прийде тихо. */
    var silent: Boolean = false,
    /** Опитування, контакт або місце: їхні дані. */
    var extra: JSONObject = JSONObject(),
    /** Тема групи (Д): "" — «Загальна». */
    var topic: String = "",
    /** Коментар до допису каналу (Е): id допису. */
    var commentOf: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("chat", chatId).put("mid", msgId).put("sender", sender).put("ts", ts).put("kind", kind)
        .put("text", text).put("status", status).put("out", outgoing).put("media", media?.toJson()).put("reply", replyTo)
        .put("fwd", forwarded).put("edited", edited).put("deleted", deleted).put("react", reactions).put("read", readAt)
        .put("exp", expireAt).put("sil", silent).put("x", extra).put("tp", topic).put("cmt", commentOf)

    companion object {
        fun fromJson(id: Long, o: JSONObject) = Message(id, o.getString("chat"), o.getString("mid"), o.getString("sender"), o.getLong("ts"),
            o.getString("kind"), o.optString("text"), o.optInt("status"), o.optBoolean("out"), Media.fromJson(o.optJSONObject("media")),
            o.optString("reply"), o.optBoolean("fwd"), o.optBoolean("edited"), o.optBoolean("deleted"),
            o.optJSONObject("react") ?: JSONObject(), o.optLong("read"), o.optLong("exp"), o.optBoolean("sil"), o.optJSONObject("x") ?: JSONObject(), o.optString("tp"), o.optString("cmt"))
    }
}

data class GroupMember(val id: String, var name: String, var role: String, var joined: Long = 0)

data class GroupInfo(
    val id: String,
    var name: String,
    var about: String = "",
    var members: MutableList<GroupMember> = mutableListOf(),
    var onlyAdminsWrite: Boolean = false,
    var outPickle: String = "",       // наш вихідний ключ Megolm
    var outSession: String = "",
    var outMembers: String = "",      // кому вже надіслано наш ключ (через кому)
    var outCount: Int = 0,
    var left: Boolean = false,
    var inviteCode: String = "",
    /** Повільний режим: секунд між повідомленнями учасника (0 — вимкнено). */
    var slow: Int = 0,
    /** Нових учасників за посиланням схвалює адміністратор. */
    var approve: Boolean = false,
    var membersAdd: Boolean = false,
    var membersPin: Boolean = false,
    /** Скільки заявок чекає (бачать адміністратори). */
    var requests: Int = 0,
    /** Канал: пише лише адміністратор, учасники — коментарі. */
    var channel: Boolean = false,
    var comments: Boolean = true,
    /** Дозволи учасникам і в коментарях (розділи 4–6). Ключі: m_text, m_voice, … c_who, views, sign, new_links_h, history. */
    var perms: JSONObject = JSONObject(),
    /** 6.2 (зб. 10): права адміністраторів {користувач: {info, members, links, admins, delete, pin: false}}. Чого немає — дозволено. */
    var rights: JSONObject = JSONObject(),
    /** 6.2: обмеження окремих учасників {користувач: {m_text, m_voice, …: false}}. */
    var mperms: JSONObject = JSONObject(),
) {
    /** Чи має адміністратор це право. Власник — усі права, учасник — жодного. */
    fun adminMay(user: String, right: String): Boolean = when (role(user)) {
        "owner" -> true
        "admin" -> rights.optJSONObject(user)?.optBoolean(right, true) ?: true
        else -> false
    }
    /** Обмеження одного учасника: false — не можна, навіть якщо в групі можна. */
    fun memberLimit(user: String, key: String): Boolean = mperms.optJSONObject(user)?.optBoolean(key, true) ?: true

    /** Дозвіл: якщо ключа немає — значення від початку. */
    fun perm(key: String, def: Boolean = true): Boolean = perms.optBoolean(key, def)
    fun permNum(key: String, def: Int): Int = if (perms.has(key)) perms.optInt(key, def) else def
    fun permStr(key: String, def: String): String = perms.optString(key, def).ifEmpty { def }

    /** Чи може учасник user надіслати таке в групу (адміністраторам можна все). kind: text, voice, media, files, links, polls, react, share. */
    fun memberMay(user: String, kind: String): Boolean = isAdmin(user) || (perm("m_$kind") && memberLimit(user, "m_$kind"))

    /** Новачок (6.6): перші new_links_h годин (від початку 24) після вступу не може надсилати посилання. */
    fun linksBlocked(user: String, now: Long): Boolean {
        if (isAdmin(user) || !perm("m_links")) return !isAdmin(user) && !perm("m_links")
        val h = permNum("new_links_h", 24)
        val j = members.firstOrNull { it.id == user }?.joined ?: 0
        return h > 0 && j > 0 && now - j < h * 3_600_000L
    }
    fun role(user: String) = members.firstOrNull { it.id == user }?.role
    fun isAdmin(user: String) = role(user).let { it == "owner" || it == "admin" }

    fun toJson(): JSONObject {
        val arr = JSONArray()
        for (m in members) arr.put(JSONObject().put("id", m.id).put("name", m.name).put("role", m.role).put("j", m.joined))
        return JSONObject().put("id", id).put("name", name).put("about", about).put("members", arr).put("oaw", onlyAdminsWrite)
            .put("op", outPickle).put("os", outSession).put("om", outMembers).put("oc", outCount).put("left", left).put("inv", inviteCode)
            .put("slow", slow).put("appr", approve).put("madd", membersAdd).put("mpin", membersPin).put("req", requests).put("chan", channel).put("cmts", comments)
            .put("perms", perms).put("rights", rights).put("mperms", mperms)
    }

    companion object {
        fun fromJson(o: JSONObject): GroupInfo {
            val g = GroupInfo(o.getString("id"), o.optString("name"), o.optString("about"))
            val arr = o.optJSONArray("members") ?: JSONArray()
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { g.members.add(GroupMember(it.getString("id"), it.optString("name"), it.optString("role", "member"), it.optLong("j"))) }
            g.onlyAdminsWrite = o.optBoolean("oaw"); g.outPickle = o.optString("op"); g.outSession = o.optString("os")
            g.outMembers = o.optString("om"); g.outCount = o.optInt("oc"); g.left = o.optBoolean("left"); g.inviteCode = o.optString("inv")
            g.slow = o.optInt("slow"); g.approve = o.optBoolean("appr"); g.membersAdd = o.optBoolean("madd"); g.membersPin = o.optBoolean("mpin"); g.requests = o.optInt("req")
            g.channel = o.optBoolean("chan"); g.comments = o.optBoolean("cmts", true)
            g.perms = o.optJSONObject("perms") ?: JSONObject()
            g.rights = o.optJSONObject("rights") ?: JSONObject()
            g.mperms = o.optJSONObject("mperms") ?: JSONObject()
            return g
        }

        /** З відповіді сервера. */
        fun fromServer(o: JSONObject, old: GroupInfo?): GroupInfo {
            val g = old ?: GroupInfo(o.getString("id"), o.optString("name"))
            g.name = o.optString("name", g.name)
            g.about = o.optString("about", g.about)
            g.onlyAdminsWrite = o.optBoolean("only_admins_write", g.onlyAdminsWrite)
            g.slow = o.optInt("slow", g.slow); g.approve = o.optBoolean("approve", g.approve)
            g.membersAdd = o.optBoolean("members_add", g.membersAdd); g.membersPin = o.optBoolean("members_pin", g.membersPin)
            g.requests = o.optInt("requests", g.requests)
            g.channel = o.optBoolean("channel", g.channel); g.comments = o.optBoolean("comments", g.comments)
            // Старий сервер дозволів не надсилає: лишаємо, що було. Новий — текст JSON.
            when (val pv = o.opt("perms")) { is String -> try { g.perms = JSONObject(pv) } catch (e: Exception) { }; is JSONObject -> g.perms = pv }
            when (val pv = o.opt("rights")) { is String -> try { g.rights = JSONObject(pv) } catch (e: Exception) { }; is JSONObject -> g.rights = pv }
            when (val pv = o.opt("mperms")) { is String -> try { g.mperms = JSONObject(pv) } catch (e: Exception) { }; is JSONObject -> g.mperms = pv }
            g.members.clear()
            val arr = o.optJSONArray("members") ?: JSONArray()
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { g.members.add(GroupMember(it.getString("user"), it.optString("name"), it.optString("role", "member"), it.optLong("joined"))) }
            return g
        }
    }
}
