package ua.lastivka.core

import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.crypto.CryptoException
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.ChatKind
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.Media
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import ua.lastivka.core.net.Api
import ua.lastivka.core.net.ApiException
import ua.lastivka.core.store.OlmSession
import ua.lastivka.core.store.Store
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Події для екранів і сповіщень. */
/** 12: що можна отримати від людини з кімнати, яка не друг (звичайні листи, позначки, зміни, реакції, «друкує»). */
internal val ROOM_DIRECT_KINDS = setOf("text", "voice", "photo", "file", "video", "edit", "delete", "react", "receipt", "ping", "typing")

sealed class Event {
    object ChatsChanged : Event()
    object ContactsChanged : Event()
    data class MessagesChanged(val chatId: String) : Event()
    data class Incoming(val chat: Chat, val message: Message, val senderName: String) : Event()
    data class FriendRequest(val user: String, val name: String) : Event()
    data class FriendAdded(val user: String, val name: String, val via: String) : Event()
    data class LoginAlert(val deviceName: String, val deviceId: String = "") : Event()
    object DeviceReplaced : Event()
    /** Зб. 10: змінено захист акаунта (пароль, пошта, Google, двофакторний вхід, вихід на інших). */
    data class Security(val what: String) : Event()
    /** Зб. 11: попередження власникові сервера (трафік посередника для дзвінків). */
    data class OwnerNotice(val what: String, val provider: String, val gb: Int, val quota: Int) : Event()
    /** Зб. 10, пункт 13В: хтось друкує (t) чи записує голосове (v) у чаті; порожньо — перестав. */
    data class Typing(val chatId: String, val user: String, val state: String) : Event()
    data class KeyChanged(val user: String, val name: String) : Event()
    data class GroupChanged(val group: String) : Event()
    object Connection : Event()
    /** Дзвінки (розділ 2). Опис з'єднання (SDP) іде зашифрованим, як звичайне повідомлення. */
    data class CallOffer(val peer: String, val callId: String, val sdp: String, val video: Boolean) : Event()
    data class CallAnswer(val peer: String, val callId: String, val sdp: String) : Event()
    data class CallEnded(val peer: String, val callId: String, val reason: String) : Event()
    /** Зб. 10, пункт 14: телефон співрозмовника справді задзвонив. */
    data class CallRinging(val peer: String, val callId: String) : Event()
    /** Зб. 11, пункт 8: у того, кому дзвоню, уже триває розмова — мій дзвінок у нього другий. */
    data class CallWaiting(val peer: String, val callId: String) : Event()
    /** Зб. 11, пункт 8: співрозмовник поставив мене на утримання (on=true) або повернувся (false). */
    data class CallHold(val peer: String, val callId: String, val on: Boolean) : Event()
    object CallsChanged : Event()
    /** 11.6: повідомлення видалили в обох — воно зникає без напису. wasUnread — його ще не прочитали (прибрати сповіщення). */
    data class Deleted(val chatId: String, val msgId: String, val wasUnread: Boolean) : Event()
    // 12: кімнати «Вітальні»
    object RoomsChanged : Event()
    data class RoomChanged(val room: String) : Event()
    /** Сигнал з'єднання від людини з кімнати (уже розшифрований і перевірений: вона прийнята в цю кімнату). */
    data class RoomSignal(val room: String, val from: String, val data: JSONObject) : Event()
    data class RoomRequest(val room: String, val user: String, val nick: String, val name: String, val roomName: String) : Event()
    data class RoomAdded(val room: String, val name: String) : Event()
    data class RoomRemoved(val room: String) : Event()
    data class RoomDeleted(val room: String, val name: String) : Event()
    /** event: enter, leave, gone (зник без «вийшов»). */
    data class RoomPresence(val room: String, val user: String, val nick: String, val event: String) : Event()
    data class RoomCall(val room: String, val name: String, val nick: String) : Event()
    data class RoomBoard(val room: String, val text: String) : Event()
    // 14: коридори. room — id коридору, sub — id кімнати.
    /** Кімнату, де людина сиділа, видалили: вона тепер у коридорі. */
    data class RoomGone(val room: String, val sub: String, val name: String) : Event()
    /** Той, хто керує кімнатою, вивів людину в коридор. */
    data class RoomOut(val room: String, val sub: String, val name: String) : Event()
    /** Адміністратор перевів людину в іншу кімнату (пароль на цей раз не потрібен). */
    data class RoomMove(val room: String, val sub: String, val name: String) : Event()
}

/**
 * Ядро «Ластівки»: акаунт, друзі, шифрування, надсилання й отримання.
 * Не залежить від Android, тому перевіряється тестами на комп'ютері.
 */
class Messenger(
    val store: Store,
    val api: Api,
    pickleKey: ByteArray,
    val filesDir: File,
    val inviteBase: String = api.baseUrl,
) {
    val crypto = Crypto(pickleKey)
    private val listeners = CopyOnWriteArrayList<(Event) -> Unit>()
    private val lock = Any()
    @Volatile var online = false
        private set

    init {
        api.token = store.get("token")
        filesDir.mkdirs()
    }

    fun addListener(l: (Event) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Event) -> Unit) { listeners.remove(l) }
    private fun emit(e: Event) { for (l in listeners) try { l(e) } catch (x: Exception) { /* екран закрито */ } }

    /** 12: кімнати «Вітальні». */
    val rooms = Rooms(this)
    internal fun emitRoom(e: Event) = emit(e)
    internal fun payload(kind: String) = basePayload(kind, newMsgId(), System.currentTimeMillis())
    internal fun encryptForPeer(peer: String, plaintext: String) = synchronized(lock) { encryptFor(peer, plaintext) }

    /** Чат з людиною з кімнати. Назва — її псевдонім; отримувач першого повідомлення бачить, з якої воно кімнати. */
    internal fun ensureRoomDirectChat(peer: String, nick: String, roomName: String, incomingFirst: Boolean): Chat {
        val existed = store.chat(peer)
        val c = existed ?: Chat(peer, ChatKind.DIRECT, store.contact(peer)?.name?.takeIf { store.contact(peer)?.state == "friend" } ?: nick)
        if (existed == null) store.saveChat(c)
        if (incomingFirst) addSystemMessage(peer, w("room_dm_from", "room" to roomName))
        emit(Event.ChatsChanged)
        return c
    }

    // ---------------------------------------------------------------- акаунт

    val userId: String get() = store.get("user_id") ?: ""
    val myName: String get() = store.get("name") ?: ""
    val handle: String get() = store.get("handle") ?: ""
    val isRegistered: Boolean get() = store.get("token") != null
    val myEd25519: String get() = store.get("ed25519") ?: ""
    var replaced: Boolean
        get() = store.get("replaced") == "1"
        private set(v) = store.put("replaced", if (v) "1" else null)

    fun setting(key: String, def: String): String = settings().optString(key, def)
    fun settingBool(key: String, def: Boolean): Boolean = settings().optBoolean(key, def)
    fun settings(): JSONObject = store.get("settings")?.let { JSONObject(it) } ?: JSONObject()
    fun setSetting(key: String, value: Any) { val s = settings(); s.put(key, value); store.put("settings", s.toString()) }

    /** Кнопка «Почати»: акаунт створюється на телефоні, без пошти й номера. */
    fun register(name: String, deviceName: String = "Телефон") {
        val ch = api.get("/v1/register/challenge")
        val challenge = ch.getString("challenge")
        val nonce = Crypto.proofOfWork(challenge, ch.getInt("bits"))
        val acc = crypto.newAccount()
        val sig = crypto.sign(acc.pickle, "lastivka-register:$challenge:${acc.curve25519}")
        val r = api.post("/v1/register", JSONObject().put("name", name).put("ed25519", acc.ed25519).put("curve25519", acc.curve25519)
            .put("challenge", challenge).put("nonce", nonce).put("sig", sig).put("device", deviceName))
        store.transaction {
            store.put("account", acc.pickle)
            store.put("ed25519", acc.ed25519)
            store.put("curve25519", acc.curve25519)
            store.put("user_id", r.getString("user_id"))
            store.put("handle", r.getString("handle"))
            store.put("device_id", r.getString("device_id"))
            store.put("name", name)
            store.put("token", r.getString("token"))
        }
        api.token = r.getString("token")
        ensureKeys(force = true)
    }

    /** Тримає на сервері запас одноразових ключів, щоб друзі могли почати розмову. */
    fun ensureKeys(force: Boolean = false, replace: Boolean = false) {
        synchronized(lock) {
            val count = if (force || replace) 0 else api.get("/v1/keys/count").getInt("count")
            if (count >= 20 && !replace) return
            val keys = crypto.oneTimeKeys(store.get("account")!!, 50, newFallback = replace)
            api.post("/v1/keys", JSONObject().put("otks", keys.otks).put("fallback", keys.fallback).put("replace", replace))
            store.put("account", keys.pickle)
        }
    }

    fun refreshMe(): JSONObject {
        val r = api.get("/v1/me")
        val s = r.getJSONObject("settings")
        store.put("name", s.optString("name", myName))
        store.put("handle", s.optString("handle", handle))
        store.put("server_settings", s.toString())
        return r
    }

    fun serverSettings(): JSONObject = store.get("server_settings")?.let { JSONObject(it) } ?: JSONObject()

    fun updateProfile(p: JSONObject): JSONObject {
        val r = api.put("/v1/me", p).getJSONObject("settings")
        store.put("server_settings", r.toString())
        if (p.has("name")) store.put("name", p.getString("name"))
        if (p.has("handle")) store.put("handle", r.optString("handle"))
        return r
    }

    // ---------------------------------------------------------------- головний пароль

    /** oldPassword, ticket, code — лише коли ввімкнено двофакторний вхід: старий пароль і друге підтвердження (зб. 10). */
    fun setMasterPassword(password: String, hint: String, oldPassword: String? = null, ticket: String? = null, code: String? = null) {
        val v = Crypto.loginVerifier(userId, password)
        val b = JSONObject().put("verifier", v).put("hint", hint)
        if (oldPassword != null) b.put("old_verifier", Crypto.loginVerifier(userId, oldPassword))
        if (ticket != null) b.put("ticket", ticket); if (code != null) b.put("code", code)
        api.post("/v1/password", b)
        store.put("has_password", "1")
        store.put("password_hint", hint)
        store.put("password_check", v)
        store.put("must_set_password", null)
    }

    // ---------------------------------------------------------------- зб. 10, пункт 8: двофакторний вхід

    /** Стан: on, has_password, google, email, young (телефон доданий менш ніж 7 днів тому), email_on (пошта налаштована на сервері). */
    fun tfaState(): JSONObject = api.get("/v1/tfa")

    /** Підключити або замінити Google. Зб. 11: з двофакторним входом — пароль і друге підтвердження старим Google чи поштою. */
    fun linkGoogle(ticket: String, password: String? = null, secondTicket: String? = null, code: String? = null) {
        val b = JSONObject().put("ticket", ticket)
        if (password != null) b.put("verifier", Crypto.loginVerifier(userId, password))
        if (secondTicket != null) b.put("second_ticket", secondTicket); if (code != null) b.put("code", code)
        api.post("/v1/google/link", b)
    }
    fun setTfa(on: Boolean, password: String, ticket: String? = null, code: String? = null): JSONObject {
        val b = JSONObject().put("on", on).put("verifier", Crypto.loginVerifier(userId, password))
        if (ticket != null) b.put("ticket", ticket); if (code != null) b.put("code", code)
        return api.post("/v1/tfa", b)
    }
    /** Нова пошта: лист із кодом іде на неї. purpose second — код для другого підтвердження на збережену пошту. */
    fun emailStart(email: String, password: String? = null, purpose: String = "set", ticket: String? = null, code: String? = null): JSONObject {
        val b = JSONObject().put("email", email).put("purpose", purpose)
        if (password != null) b.put("verifier", Crypto.loginVerifier(userId, password))
        if (ticket != null) b.put("ticket", ticket); if (code != null) b.put("code", code)
        return api.post("/v1/email/start", b)
    }
    fun emailVerify(code: String): JSONObject = api.post("/v1/email/verify", JSONObject().put("code", code))
    fun emailRemove(password: String, ticket: String? = null, code: String? = null): JSONObject {
        val b = JSONObject().put("verifier", Crypto.loginVerifier(userId, password))
        if (ticket != null) b.put("ticket", ticket); if (code != null) b.put("code", code)
        return api.post("/v1/email/remove", b)
    }
    /** Новий телефон чекає підтвердження входу. */
    val loginWaiting: Boolean get() = store.get("login_wait") == "1"
    fun loginStatus(): JSONObject {
        val r = api.get("/v1/login/status")
        if (r.optString("role") == "active") finishWaitingLogin()
        return r
    }
    fun loginEmailStart(email: String): JSONObject = api.post("/v1/login/email/start", JSONObject().put("email", email))
    fun loginEmailVerify(code: String): JSONObject = api.post("/v1/login/email/verify", JSONObject().put("code", code)).also { if (it.optBoolean("confirmed")) finishWaitingLogin() }
    fun loginGoogle(ticket: String): JSONObject = api.post("/v1/login/google", JSONObject().put("ticket", ticket)).also { if (it.optBoolean("confirmed")) finishWaitingLogin() }
    private fun finishWaitingLogin() {
        if (store.get("login_wait") != "1") return
        store.put("login_wait", null)
        try { val me = api.get("/v1/me"); me.optJSONObject("profile")?.let { store.put("name", it.optString("name")); store.put("handle", it.optString("handle")) } } catch (e: Exception) { }
    }

    /** «Забув пароль»: вхід без пароля, далі Google чи пошта і «Так, це я» на старому телефоні або 24 години. */
    fun resetStart(handle: String, deviceName: String): JSONObject {
        val r = api.post("/v1/login/reset", JSONObject().put("handle", handle).put("device", deviceName))
        store.transaction {
            store.put("user_id", r.getString("user_id")); store.put("token", r.getString("token")); store.put("device_id", r.getString("device_id"))
            store.put("login_wait", "1"); store.put("must_set_password", "1"); store.put("has_password", null)
        }
        api.token = r.getString("token"); replaced = false
        return r
    }
    val mustSetPassword: Boolean get() = store.get("must_set_password") == "1"

    fun logoutOthers(): JSONObject = api.post("/v1/devices/logout_others")
    /** Вийти на цьому пристрої: сервер забуває пристрій. Листування на телефоні стирає програма. */
    fun logoutHere(): JSONObject = api.post("/v1/devices/logout")
    /** Лише для перевірок на комп'ютері. */
    fun testCode(): String = api.get("/v1/test/code").optString("code")

    val hasMasterPassword: Boolean get() = store.get("has_password") == "1"

    /** Перевірка пароля на цьому телефоні: телефон не знає пароля, тож перевіряє через копію ключа. */
    fun checkMasterPassword(password: String): Boolean {
        val stored = store.get("password_check") ?: return false
        return Crypto.loginVerifier(userId, password) == stored
    }

    fun rememberPasswordCheck(password: String) { store.put("password_check", Crypto.loginVerifier(userId, password)) }

    /**
     * Вхід на новому телефоні: ім'я в Ластівці + головний пароль.
     * Після цього треба відновити копію, інакше листування не повернеться (нові ключі).
     */
    fun loginInfo(handle: String): JSONObject = api.post("/v1/login/info", JSONObject().put("handle", handle))

    fun login(handle: String?, googleTicket: String?, password: String, deviceName: String, googleUser: String? = null): JSONObject {
        val userIdForKey = if (handle != null) loginInfo(handle).getString("user_id") else store.get("pending_google_user") ?: throw IOException("no_user")
        val verifier = Crypto.loginVerifier(userIdForKey, password)
        val body = JSONObject().put("verifier", verifier).put("device", deviceName)
        if (handle != null) body.put("handle", handle) else { body.put("google_ticket", googleTicket); if (googleUser != null) body.put("user", googleUser) }
        val r = api.post("/v1/login", body)
        store.transaction {
            store.put("user_id", r.getString("user_id"))
            store.put("token", r.getString("token"))
            store.put("device_id", r.getString("device_id"))
            store.put("has_password", "1")
            store.put("password_check", verifier)
            store.put("restricted_until", r.optLong("restricted_until").toString())
            // Зб. 10: двофакторний вхід — новий телефон чекає підтвердження.
            store.put("login_wait", if (r.optBoolean("tfa")) "1" else null)
            val p = r.optJSONObject("profile")
            if (p != null) { store.put("name", p.optString("name")); store.put("handle", p.optString("handle")) }
        }
        api.token = r.getString("token")
        replaced = false
        return r
    }

    /** Після входу без копії: нові ключі. Друзі побачать, що ключ безпеки змінився. */
    fun startFreshKeys() {
        val acc = crypto.newAccount()
        store.put("account", acc.pickle)
        store.put("ed25519", acc.ed25519)
        store.put("curve25519", acc.curve25519)
        api.put("/v1/me/keys", JSONObject().put("ed25519", acc.ed25519).put("curve25519", acc.curve25519))
        ensureKeys(replace = true)
        refreshContacts()
    }

    fun devices(): JSONObject = api.get("/v1/devices").also { store.put("restricted_until", it.optLong("restricted_until").toString()) }
    /** Відповідь старого телефона «Це ви?» про конкретний новий пристрій. */
    fun answerLogin(allow: Boolean, deviceId: String = ""): JSONObject = api.post("/v1/devices/answer", JSONObject().put("allow", allow).put("device_id", deviceId))
    /** Довірений телефон знімає блокування й сповільнення входу. */
    fun unlockLogin(): JSONObject = api.post("/v1/login/unlock")
    /** Цей телефон увійшов нещодавно, і старий ще не підтвердив вхід: змінювати акаунт не можна. */
    val loginUnconfirmed: Boolean get() = (store.get("restricted_until")?.toLongOrNull() ?: 0L) > System.currentTimeMillis()

    // ---------------------------------------------------------------- запрошення та друзі

    data class Invite(val code: String, val link: String)

    /** Особисте посилання: для однієї людини, діє 7 днів. Сервер бачить лише відбиток. */
    fun createInvite(): Invite {
        // 12 байтів (96 біт) — коротке посилання, щоб SMS вийшла коротшою.
        val code = Crypto.b64url(Crypto.random(12))
        val hash = Crypto.b64url(Crypto.sha256(code.toByteArray()))
        api.post("/v1/invites", JSONObject().put("hash", hash))
        return Invite(code, "${inviteBase.trimEnd('/')}/i#$code")
    }

    fun acceptInvite(code: String): JSONObject {
        val hash = Crypto.b64url(Crypto.sha256(code.toByteArray()))
        val r = api.post("/v1/invites/accept", JSONObject().put("hash", hash))
        if (r.optString("kind") == "group_request") return r // заявка; учасником стане після схвалення
        if (r.optString("kind") == "group") onGroupInfo(r.getString("group"), r.getJSONObject("info"), null)
        else refreshContacts()
        return r
    }

    fun inviteInfo(code: String): JSONObject = api.get("/v1/invites/" + Crypto.b64url(Crypto.sha256(code.toByteArray())))

    fun refreshContacts() {
        val list = api.get("/v1/friends").getJSONArray("contacts")
        val seen = HashSet<String>()
        for (i in 0 until list.length()) {
            val c = list.getJSONObject(i)
            val id = c.getString("user")
            seen.add(id)
            val existing = store.contact(id)
            val contact = existing ?: Contact(id, c.optString("name"), c.optString("state"))
            contact.state = c.optString("state")
            if (c.optString("name").isNotEmpty()) contact.name = c.optString("name")
            store.saveContact(contact)
            if (contact.state == "friend") {
                try { fetchProfile(id) } catch (e: IOException) { /* пізніше */ }
                ensureDirectChat(id)
            }
        }
        for (c in store.contacts()) if (c.id !in seen && c.state != "deleted" && c.state != "none") { c.state = "none"; store.saveContact(c) }
        emit(Event.ContactsChanged)
    }

    /** Профіль друга з сервера. Якщо ключ змінився, програма про це каже. */
    fun fetchProfile(id: String): Contact {
        val p = api.get("/v1/users/$id").getJSONObject("profile")
        val c = store.contact(id) ?: Contact(id, p.optString("name"), "none")
        val ed = p.optString("ed25519")
        val cv = p.optString("curve25519")
        if (c.ed25519.isNotEmpty() && (c.ed25519 != ed || c.curve25519 != cv)) {
            c.keyChanged = true
            c.verified = false
            addSystemMessage(id, w("key_changed", "name" to c.name))
            emit(Event.KeyChanged(id, c.name))
        }
        c.ed25519 = ed
        c.curve25519 = cv
        c.name = p.optString("name", c.name)
        c.about = p.optString("about")
        c.handle = p.optString("handle", "")
        c.lastSeen = p.optLong("last_seen", 0)
        store.saveContact(c)
        store.chat(id)?.let { if (it.title != c.name) { it.title = c.name; store.saveChat(it) } }
        return c
    }

    fun search(q: String): JSONArray = api.get("/v1/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")).getJSONArray("results")

    fun requestFriend(user: String) { api.post("/v1/friends/request", JSONObject().put("user", user)); refreshContacts() }
    fun respondFriend(user: String, accept: Boolean) { api.post("/v1/friends/respond", JSONObject().put("user", user).put("accept", accept)); refreshContacts() }
    fun removeFriend(user: String) { api.post("/v1/friends/remove", JSONObject().put("user", user)); refreshContacts() }

    fun block(user: String, blocked: Boolean) {
        api.post("/v1/block", JSONObject().put("user", user).put("blocked", blocked))
        val c = store.contact(user) ?: Contact(user, "", "none")
        c.state = if (blocked) "blocked" else "none"
        store.saveContact(c)
        emit(Event.ContactsChanged)
    }

    fun report(user: String, reason: String) { api.post("/v1/report", JSONObject().put("user", user).put("reason", reason)) }

    fun markVerified(user: String, verified: Boolean) {
        val c = store.contact(user) ?: return
        c.verified = verified
        if (verified) c.keyChanged = false
        store.saveContact(c)
        emit(Event.ContactsChanged)
    }

    fun safetyCode(user: String): String {
        val c = store.contact(user) ?: throw IOException("no_contact")
        if (c.ed25519.isEmpty()) fetchProfile(user)
        return Crypto.safetyCode(myEd25519, store.contact(user)!!.ed25519)
    }

    // ---------------------------------------------------------------- чати

    fun ensureDirectChat(user: String): Chat {
        store.chat(user)?.let { return it }
        val c = Chat(user, ChatKind.DIRECT, store.contact(user)?.name ?: "")
        store.saveChat(c)
        emit(Event.ChatsChanged)
        return c
    }

    /** Список чатів: закріплені перші, далі за часом останнього повідомлення. */
    /**
     * 11.6: назва «Збереженого» мовою програми (ставить програма). У базі лишається та, з якою його створили,
     * але показується завжди ця: у списку чатів, заголовку, виборі «Переслати», пошуку, відповідях Ніці.
     */
    @Volatile var savedTitle: String = ""

    fun chatList(): List<Chat> = store.chats().filter { it.kind != Rooms.KIND_ROOM }.onEach { if (it.id == ChatKind.SAVED_ID && savedTitle.isNotEmpty()) it.title = savedTitle }
        .sortedWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.lastTs })

    /**
     * 11.6: останнє повідомлення в списку чатів для голосового, фото, файлу тощо записане словом тієї мови, яка була тоді.
     * Після зміни мови перераховуємо всі рядки. Старі записи про події (текстом) не змінюються.
     */
    fun relocalize(force: Boolean = false): Boolean {
        if (!force && store.get("words_lang") == Words.lang) return false
        for (c in store.chats()) if (c.lastText.isNotEmpty() || c.lastKind.isNotEmpty()) refreshChatPreview(c.id)
        store.put("words_lang", Words.lang)
        emit(Event.ChatsChanged)
        return true
    }

    fun chatTitle(chatId: String): String {
        if (chatId == ChatKind.SAVED_ID && savedTitle.isNotEmpty()) return savedTitle
        store.chat(chatId)?.title?.takeIf { it.isNotEmpty() }?.let { return it }
        return store.contact(chatId)?.name ?: store.group(chatId)?.name ?: ""
    }

    /** 12: у чаті кімнати «Вітальні» люди бачать лише псевдоніми (навіть друзів). */
    fun senderName(chatId: String, user: String): String =
        if (user != userId && rooms.isRoom(chatId)) rooms.room(chatId)?.nickOf(user)?.takeIf { it.isNotEmpty() } ?: w("unknown") else nameOf(user)

    fun nameOf(user: String): String = when (user) {
        userId -> myName
        else -> store.contact(user)?.name?.takeIf { it.isNotEmpty() }
            ?: store.groups().asSequence().flatMap { it.members.asSequence() }.firstOrNull { it.id == user }?.name ?: w("unknown")
    }

    fun setArchived(chatId: String, on: Boolean) { store.chat(chatId)?.let { it.archived = on; if (on) it.pinned = false; store.saveChat(it); emit(Event.ChatsChanged) } }
    fun setFolder(chatId: String, folder: String) { store.chat(chatId)?.let { it.folder = folder; store.saveChat(it); emit(Event.ChatsChanged) } }
    fun folders(): List<String> = setting("folders", "").split("|").map { it.trim() }.filter { it.isNotEmpty() }
    fun addFolder(name: String) { val n = name.replace("|", "/").trim(); if (n.isNotEmpty() && n !in folders()) setSetting("folders", (folders() + n).joinToString("|")) }
    fun removeFolder(name: String) {
        setSetting("folders", folders().filter { it != name }.joinToString("|"))
        store.chats().filter { it.folder == name }.forEach { it.folder = ""; store.saveChat(it) }
        emit(Event.ChatsChanged)
    }
    fun setPinned(chatId: String, pinned: Boolean) { store.chat(chatId)?.let { it.pinned = pinned; store.saveChat(it); emit(Event.ChatsChanged) } }
    fun setMuted(chatId: String, muted: Boolean) = muteUntil(chatId, if (muted) Long.MAX_VALUE else 0)
    /** Вимкнути звук чату до часу until (мс). 0 — увімкнути, Long.MAX_VALUE — назавжди. */
    fun muteUntil(chatId: String, until: Long) { store.chat(chatId)?.let { it.muted = false; it.mutedUntil = until; store.saveChat(it); emit(Event.ChatsChanged) } }
    fun setChatSound(chatId: String, sound: String) { store.chat(chatId)?.let { it.sound = sound; store.saveChat(it); emit(Event.ChatsChanged) } }
    fun setDraft(chatId: String, draft: String) { val d = Chat.cleanDraft(draft); store.chat(chatId)?.let { if (it.draft != d) { it.draft = d; store.saveChat(it) } } }

    fun clearChat(chatId: String) {
        store.clearChat(chatId)
        store.chat(chatId)?.let { it.lastText = ""; it.lastKind = ""; it.unread = 0; store.saveChat(it) }
        emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged)
    }

    /**
     * Повідомлення для показу. 11.6: видалене в обох не показується ніде (позначка в базі лишається, щоб повторна доставка
     * чи відновлення з копії його не повернули). Коментарі до видаленого запису каналу теж не показуються.
     */
    fun messages(chatId: String): List<Message> {
        val all = store.messages(chatId)
        val gone = all.filter { it.deleted }.map { it.msgId }.toHashSet()
        return all.filter { !it.deleted && (it.commentOf.isEmpty() || it.commentOf !in gone) }
    }

    private fun touchChat(m: Message, incoming: Boolean) {
        val chat = store.chat(m.chatId) ?: Chat(m.chatId, if (store.group(m.chatId) != null) ChatKind.GROUP else ChatKind.DIRECT, chatTitle(m.chatId))
        if (m.ts >= chat.lastTs || chat.lastText.isEmpty()) {
            chat.lastText = previewText(m)
            chat.lastKind = m.kind
            chat.lastTs = maxOf(m.ts, chat.lastTs)
            chat.lastOutgoing = m.outgoing
        }
        if (incoming && m.kind != MsgKind.SYSTEM) {
            chat.unread++
            // Нове повідомлення повертає чат з архіву, якщо звук у нього не вимкнено.
            if (chat.archived && !chat.isMuted()) chat.archived = false
        }
        store.saveChat(chat)
    }

    fun previewText(m: Message): String = when {
        m.deleted -> ""
        m.extra.optBoolean("once_done") -> w("once_done")
        m.extra.optBoolean("once") -> w("once_kind")
        m.kind == MsgKind.VOICE -> w("kind_voice")
        m.kind == MsgKind.PHOTO -> if (m.text.isNotEmpty()) w("kind_photo") + ", ${m.text}" else w("kind_photo")
        m.kind == MsgKind.VIDEO -> w("kind_video")
        m.kind == MsgKind.FILE -> (w("kind_file") + " ${m.media?.name ?: ""}").trim()
        m.kind == MsgKind.UNDECRYPTABLE -> w("kind_undecryptable")
        m.kind == MsgKind.POLL -> w("kind_poll") + ": ${m.text}"
        m.kind == MsgKind.TODO -> w("kind_todo") + ": ${m.text}"
        m.kind == MsgKind.LOCATION -> w("kind_location")
        m.kind == MsgKind.CONTACT -> w("kind_contact") + ": ${m.extra.optString("n")}"
        // 12 (ніч), 22.7: схований текст не видно ні в сповіщенні, ні в списку чатів.
        else -> if (TextFormat.hasHidden(m.extra.optJSONArray("fmt"))) TextFormat.readable(m.text, m.extra.optJSONArray("fmt"), w("hidden_text")) else m.text
    }

    fun addSystemMessage(chatId: String, text: String, ts: Long = System.currentTimeMillis()) {
        if (store.chat(chatId) == null && store.contact(chatId) == null && store.group(chatId) == null) return
        val m = Message(chatId = chatId, msgId = "sys-" + UUID.randomUUID(), sender = "system", ts = ts, kind = MsgKind.SYSTEM, text = text, status = MsgStatus.RECEIVED)
        store.addMessage(m)
        touchChat(m, false)
        emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged)
    }

    // ---------------------------------------------------------------- надсилання

    private fun newMsgId() = UUID.randomUUID().toString()

    /** Автовидалення чату і «без звуку» — у самому зашифрованому повідомленні, сервер їх не бачить. */
    /** Що зараз відкрито в чаті: тема і «коментарі до». Голосові, фото, файли й опитування йдуть туди ж, куди й текст. */
    private val composeContext = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    fun setComposeContext(chatId: String, topic: String?, commentOf: String?) {
        if (topic.isNullOrEmpty() && commentOf.isNullOrEmpty()) composeContext.remove(chatId) else composeContext[chatId] = (topic ?: "") to (commentOf ?: "")
    }

    private fun decorate(chatId: String, m: Message, p: JSONObject, silent: Boolean): JSONObject {
        composeContext[chatId]?.let { (tp, cmt) ->
            if (m.topic.isEmpty() && tp.isNotEmpty()) m.topic = tp
            if (m.commentOf.isEmpty() && cmt.isNotEmpty()) m.commentOf = cmt
        }
        if (m.topic.isNotEmpty()) p.put("tp", m.topic)
        if (m.commentOf.isNotEmpty()) p.put("cmt", m.commentOf)
        val ttl = store.chat(chatId)?.ttl ?: 0
        if (ttl > 0) { p.put("ttl", ttl); m.expireAt = m.ts + ttl * 1000 }
        if (silent) { p.put("sil", true); m.silent = true }
        // «Не дозволяти пересилати мої повідомлення» (В7): програма друга сховає «Переслати» й «Поділитися».
        if (!settingBool("allow_forward", true)) p.put("nofwd", true)
        return p
    }

    private fun basePayload(kind: String, id: String, ts: Long) = JSONObject().put("v", 1).put("k", kind).put("id", id).put("ts", ts)

    /** Текстове повідомлення. Повертається одразу, а надсилання йде у фоні через чергу. */
    fun sendText(chatId: String, text: String, replyTo: String = "", forwarded: Boolean = false, silent: Boolean = false, topic: String = "", commentOf: String = "",
                 fmt: JSONArray? = null, quote: String = ""): Message {
        val id = newMsgId()
        val ts = System.currentTimeMillis()
        val m = Message(chatId = chatId, msgId = id, sender = userId, ts = ts, kind = MsgKind.TEXT, text = text, outgoing = true,
            status = MsgStatus.SENDING, replyTo = replyTo, forwarded = forwarded, topic = topic, commentOf = commentOf)
        val p = decorate(chatId, m, basePayload("text", id, ts).put("text", text), silent)
        // 12 (ніч), розділ 22.7: оформлення і цитата уривка. Стара програма їх не знає й покаже звичайний текст.
        TextFormat.clean(fmt, text.length)?.let { f -> p.put("fmt", f); m.extra.put("fmt", JSONArray(f.toString())) }
        if (quote.isNotBlank() && replyTo.isNotEmpty()) { val q = quote.trim().take(500); p.put("rq", q); m.extra.put("rq", q) }
        if (topic.isNotEmpty()) p.put("tp", topic)
        if (commentOf.isNotEmpty()) p.put("cmt", commentOf)
        if (replyTo.isNotEmpty()) p.put("reply", replyTo)
        if (forwarded) p.put("fwd", true)
        queueChatMessage(m, p)
        return m
    }

    /** Голосове, фото, файл: файл шифрується на телефоні, на сервер іде лише шифротекст. */
    fun sendMedia(chatId: String, kind: String, source: File, mime: String, name: String, durationMs: Long = 0, width: Int = 0, height: Int = 0, caption: String = "", forwarded: Boolean = false, silent: Boolean = false,
                  once: Boolean = false): Message {
        val id = newMsgId()
        val ts = System.currentTimeMillis()
        val local = File(filesDir, "media/$id-${safeName(name)}")
        local.parentFile.mkdirs()
        if (source.absolutePath != local.absolutePath) source.copyTo(local, overwrite = true)
        val media = Media(size = local.length(), mime = mime, name = name, duration = durationMs, local = local.absolutePath, width = width, height = height)
        val m = Message(chatId = chatId, msgId = id, sender = userId, ts = ts, kind = kind, text = caption, outgoing = true, status = MsgStatus.SENDING, media = media, forwarded = forwarded)
        // 12 (ніч), 22.3: «Переглянути один раз» — лише в розмові двох, для фото, відео й голосового.
        val isOnce = once && store.group(chatId) == null && chatId != ChatKind.SAVED_ID && kind in ONCE_KINDS
        if (isOnce) m.extra.put("once", true)
        val extra = decorate(chatId, m, JSONObject(), silent)
        store.addMessage(m)
        touchChat(m, false)
        emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged)
        if (chatId == ChatKind.SAVED_ID) { m.status = MsgStatus.READ; store.updateMessage(m); emit(Event.MessagesChanged(chatId)); return m }
        try {
            uploadMedia(media)
            store.updateMessage(m)
            // «Один раз» іде як текст: стара програма покаже лише напис і не збереже файл.
            val p = if (isOnce) basePayload("text", id, ts).put("text", w("once_update")).put("once", JSONObject().put("kind", kind).put("media", media.toJson(withLocal = false)).put("text", caption))
                else basePayload(kind, id, ts).put("media", media.toJson(withLocal = false)).put("text", caption)
            for (k in extra.keys()) p.put(k, extra.get(k))
            if (forwarded) p.put("fwd", true)
            queueChatMessage(m, p, alreadyStored = true)
        } catch (e: Exception) {
            m.status = MsgStatus.FAILED
            store.updateMessage(m)
            emit(Event.MessagesChanged(chatId))
        }
        return m
    }

    /** Файл уже зашифровано й покладено деінде (великий файл на Google Диску). */
    fun sendPreparedMedia(chatId: String, kind: String, media: Media, caption: String = ""): Message {
        val id = newMsgId()
        val ts = System.currentTimeMillis()
        val m = Message(chatId = chatId, msgId = id, sender = userId, ts = ts, kind = kind, text = caption, outgoing = true, status = MsgStatus.SENDING, media = media)
        val p = basePayload(kind, id, ts).put("media", media.toJson(withLocal = false)).put("text", caption)
        queueChatMessage(m, p)
        return m
    }

    /** Розшифрувати завантажене деінде (з Диска) вкладення. */
    fun decryptMediaFrom(m: Message, input: java.io.InputStream): File {
        val media = m.media ?: throw IOException("no_media")
        val out = File(filesDir, "media/${m.msgId}-${safeName(media.name.ifEmpty { m.kind })}")
        out.parentFile.mkdirs()
        input.use { i ->
            javax.crypto.CipherInputStream(i, Crypto.fileCipher(Crypto.unb64(media.key), Crypto.unb64(media.iv), false)).use { ci -> out.outputStream().use { ci.copyTo(it) } }
        }
        media.local = out.absolutePath
        media.onDrive = false
        store.updateMessage(m)
        emit(Event.MessagesChanged(m.chatId))
        try { onMediaSaved?.invoke(out.length()) } catch (e: Exception) { }
        return out
    }

    /** Другові: файл завантажено, можна стерти з Диска. */
    fun confirmDriveDownload(m: Message) {
        val d = m.media?.drive ?: return
        if (store.group(m.chatId) == null) sendControl(m.sender, basePayload("drive_done", newMsgId(), System.currentTimeMillis()).put("drive", d))
    }

    /** Викликається, коли друг завантажив наш великий файл з Диска. */
    var onDriveDone: ((String) -> Unit)? = null

    private fun safeName(n: String) = n.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(60).ifEmpty { "file" }

    /** Шифрує файл AES-256-GCM і кладе на сервер. */
    fun uploadMedia(media: Media) {
        val key = Crypto.newFileKey()
        val iv = Crypto.random(12)
        val enc = File(filesDir, "tmp/${UUID.randomUUID()}.enc")
        enc.parentFile.mkdirs()
        try {
            File(media.local).inputStream().use { input ->
                javax.crypto.CipherOutputStream(enc.outputStream(), Crypto.fileCipher(key, iv, true)).use { input.copyTo(it) }
            }
            val r = api.uploadBlob(enc)
            media.blob = r.getString("id")
            media.key = Crypto.b64(key)
            media.iv = Crypto.b64(iv)
        } finally {
            enc.delete()
        }
    }

    /** Завантажує і розшифровує вкладення. Повертає файл на телефоні. */
    fun downloadMedia(m: Message): File = downloadMedia(m, null)

    /** Те саме, з ходом завантаження: progress(завантажено байтів, усього). */
    fun downloadMedia(m: Message, progress: ((Long, Long) -> Unit)?): File {
        val media = m.media ?: throw IOException("no_media")
        if (media.local.isNotEmpty() && File(media.local).exists()) return File(media.local)
        val out = File(filesDir, "media/${m.msgId}-${safeName(media.name.ifEmpty { m.kind })}")
        out.parentFile.mkdirs()
        val tmp = File(out.path + ".part")
        if (media.blob.isEmpty()) throw IOException("drive_needed")
        val input = try { api.downloadBlob(media.blob) } catch (e: ApiException) {
            if (e.code == "no_blob" && (media.onDrive || media.drive.isNotEmpty())) throw IOException("drive_needed") else throw e
        }
        input.use { i ->
            javax.crypto.CipherInputStream(i, Crypto.fileCipher(Crypto.unb64(media.key), Crypto.unb64(media.iv), false)).use { ci ->
                tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var last = 0L
                    while (true) {
                        val n = ci.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (progress != null && done - last > 256 * 1024) { last = done; progress(done, media.size) }
                    }
                    progress?.invoke(done, media.size)
                }
            }
        }
        if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
        media.local = out.absolutePath
        media.onDrive = false
        store.updateMessage(m)
        emit(Event.MessagesChanged(m.chatId))
        try { onMediaSaved?.invoke(out.length()) } catch (e: Exception) { }
        return out
    }

    private fun queueChatMessage(m: Message, payload: JSONObject, alreadyStored: Boolean = false) {
        if (!alreadyStored) {
            store.addMessage(m)
            touchChat(m, false)
            emit(Event.MessagesChanged(m.chatId)); emit(Event.ChatsChanged)
        }
        if (m.chatId == ChatKind.SAVED_ID) { m.status = MsgStatus.READ; store.updateMessage(m); emit(Event.MessagesChanged(m.chatId)); return }
        val group = store.group(m.chatId)
        try {
            if (group != null) queueGroup(group, m.msgId, payload) else queueDirect(m.chatId, m.msgId, payload)
        } catch (e: Exception) {
            m.status = MsgStatus.FAILED
            store.updateMessage(m)
            emit(Event.MessagesChanged(m.chatId))
            return
        }
        flushOutboxQuietly()
    }

    /** Шифрує для друга і кладе в чергу. Шифрування один раз, тож повтор не створить дубля. */
    private fun queueDirect(peer: String, msgId: String, payload: JSONObject) {
        synchronized(lock) {
            val enc = encryptFor(peer, payload.toString())
            store.addOutgoing(peer, msgId, JSONObject().put("type", enc.type).put("body", enc.body).toString())
        }
    }

    private fun sendControl(peer: String, payload: JSONObject) {
        try { queueDirect(peer, newMsgId(), payload); flushOutboxQuietly() } catch (e: Exception) { /* не критично */ }
    }

    private fun encryptFor(peer: String, plaintext: String): Crypto.Encrypted {
        var session = store.sessions(peer).firstOrNull()
        if (session == null) {
            val c = store.contact(peer)?.takeIf { it.ed25519.isNotEmpty() } ?: fetchProfile(peer)
            val claim = api.post("/v1/keys/claim", JSONObject().put("user", peer))
            val otk = claim.getJSONObject("otk")
            if (claim.optString("ed25519") != c.ed25519 && c.ed25519.isNotEmpty()) fetchProfile(peer)
            val contact = store.contact(peer)!!
            if (!crypto.verify(contact.ed25519, "lastivka-otk:" + otk.getString("key"), otk.getString("sig"))) throw CryptoException("bad_otk_signature")
            val (sid, pickle) = crypto.outbound(store.get("account")!!, contact.curve25519, otk.getString("key"))
            session = OlmSession(peer, sid, pickle, System.currentTimeMillis())
        }
        val enc = crypto.encrypt(session.pickle, plaintext)
        session.pickle = enc.pickle
        session.lastUsed = System.currentTimeMillis()
        store.saveSession(session)
        return enc
    }

    fun flushOutboxQuietly() { try { flushOutbox() } catch (e: Exception) { /* спробуємо пізніше */ } }

    /** Надсилає все з черги. Сервер не дублює повідомлення з тим самим id. */
    fun flushOutbox() {
        synchronized(lock) {
            for (o in store.outbox()) {
                val payload = JSONObject(o.payload)
                try {
                    val res = if (o.group.isNotEmpty() && o.to.isNotEmpty()) {
                        api.post("/v1/groups/${o.group}/key", JSONObject().put("to", o.to).put("id", o.msgId).put("type", payload.getInt("type")).put("body", payload.getString("body")))
                    } else if (o.group.isNotEmpty()) {
                        val chan = store.group(o.group)?.channel == true && !payload.optBoolean("comment")
                        api.post("/v1/groups/${o.group}/send", JSONObject().put("id", o.msgId).put("body", payload.getString("body")).put("comment", payload.optBoolean("comment")).put("store", chan))
                        JSONObject().put("stored", true)
                    } else if (store.contact(o.to)?.state != "friend" && store.get("dmroom_${o.to}") != null) {
                        // 12: людина з кімнати, не друг. Сервер пропустить, лише поки ми обоє прийняті в цю кімнату.
                        try {
                            api.post("/v1/rooms/${store.get("dmroom_${o.to}")}/olm", JSONObject().put("to", o.to).put("id", o.msgId).put("type", payload.getInt("type")).put("body", payload.getString("body")))
                        } catch (e: ApiException) {
                            if (e.code == "not_member" || e.code == "no_room") { store.put("dmroom_${o.to}", null); JSONObject().put("stored", false).put("reason", "room_gone") } else throw e
                        }
                    } else {
                        api.post("/v1/send", JSONObject().put("to", o.to).put("id", o.msgId).put("type", payload.getInt("type")).put("body", payload.getString("body")))
                            .getJSONArray("results").getJSONObject(0)
                    }
                    store.removeOutgoing(o.id)
                    val chatId = if (o.group.isNotEmpty() && o.to.isEmpty()) o.group else o.to
                    val m = store.message(chatId, o.msgId)
                    if (m != null && m.status == MsgStatus.SENDING) {
                        m.status = if (res.optBoolean("stored")) MsgStatus.SENT else MsgStatus.FAILED
                        store.updateMessage(m)
                        if (!res.optBoolean("stored") && res.optString("reason") == "not_allowed") {
                            addSystemMessage(chatId, w("not_sent_friends"))
                        }
                        if (!res.optBoolean("stored") && res.optString("reason") == "room_gone") addSystemMessage(chatId, w("room_dm_gone"))
                        emit(Event.MessagesChanged(chatId))
                    }
                } catch (e: ApiException) {
                    // Повільний режим групи: повідомлення чекає в черзі й піде пізніше, решта черги йде далі.
                    if (e.code == "slow_mode" || e.code == "too_fast") continue
                    if (e.status in 400..499 && e.status != 429) {
                        store.removeOutgoing(o.id)
                        val chatId = if (o.group.isNotEmpty()) o.group else o.to
                        store.message(chatId, o.msgId)?.let { it.status = MsgStatus.FAILED; store.updateMessage(it); emit(Event.MessagesChanged(chatId)) }
                    } else throw e
                }
            }
        }
    }

    /** Повторити невдале повідомлення. */
    fun retry(m: Message) {
        if (m.status != MsgStatus.FAILED || !m.outgoing) return
        store.deleteMessage(m)
        if (m.media != null && m.kind != MsgKind.TEXT) {
            val f = File(m.media!!.local)
            if (f.exists()) sendMedia(m.chatId, m.kind, f, m.media!!.mime, m.media!!.name, m.media!!.duration, m.media!!.width, m.media!!.height, m.text)
        } else sendText(m.chatId, m.text, m.replyTo, m.forwarded)
    }

    // ---------------------------------------------------------------- дії з повідомленнями

    fun edit(m: Message, newText: String) {
        if (!m.outgoing || m.deleted) return
        m.text = newText; m.edited = true
        store.updateMessage(m)
        emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("edit", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("text", newText))
    }

    /** Видаляє з телефона лише сам файл; повідомлення лишається, файл можна завантажити знову, поки він є на сервері. */
    fun deleteLocalMedia(m: Message) {
        val media = m.media ?: return
        if (media.local.isNotEmpty()) File(media.local).delete()
        media.local = ""; store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
    }

    fun deleteForMe(m: Message) {
        store.deleteMessage(m)
        refreshChatPreview(m.chatId)
        emit(Event.MessagesChanged(m.chatId)); emit(Event.ChatsChanged)
    }

    fun deleteForBoth(m: Message) {
        if (!m.outgoing && rooms.room(m.chatId)?.owner != userId) return deleteForMe(m)
        // 11.6: зникає без напису; текст і файл стираються, у тому числі завантажений файл у мене.
        markDeleted(m)
        sendToChat(m.chatId, basePayload("delete", newMsgId(), System.currentTimeMillis()).put("target", m.msgId))
    }

    /** Позначити видаленим: стерти текст і файл, прибрати з лічильника нових, оновити рядок у списку чатів. */
    private fun markDeleted(m: Message) {
        if (m.deleted) return  // «видалити» прийшло вдруге — нічого не робимо
        val wasUnread = !m.outgoing && m.readAt == 0L && m.kind != MsgKind.SYSTEM
        m.deleted = true; m.text = ""
        m.media?.local?.let { f -> if (f.isNotEmpty()) try { File(f).delete() } catch (e: Exception) { } }
        m.media = null
        store.updateMessage(m)
        if (wasUnread) store.chat(m.chatId)?.let { if (it.unread > 0) { it.unread--; store.saveChat(it) } }
        refreshChatPreview(m.chatId)
        emit(Event.Deleted(m.chatId, m.msgId, wasUnread))
        emit(Event.MessagesChanged(m.chatId)); emit(Event.ChatsChanged)
    }

    fun react(m: Message, emoji: String) {
        if (emoji.isEmpty()) m.reactions.remove(userId) else m.reactions.put(userId, emoji)
        store.updateMessage(m)
        emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("react", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("target_sender", m.sender).put("emoji", emoji))
    }

    fun forward(m: Message, toChat: String): Message? = if (isOnce(m)) null else when {
        m.kind == MsgKind.TEXT -> sendText(toChat, m.text, forwarded = true)
        m.media != null -> {
            val f = try { downloadMedia(m) } catch (e: Exception) { null }
            if (f == null) null else sendMedia(toChat, m.kind, f, m.media!!.mime, m.media!!.name, m.media!!.duration, m.media!!.width, m.media!!.height, m.text, forwarded = true)
        }
        else -> null
    }

    private fun sendToChat(chatId: String, payload: JSONObject) {
        if (chatId == ChatKind.SAVED_ID) return // «Збережене» нікуди не надсилається
        val group = store.group(chatId)
        try {
            if (group != null) queueGroup(group, payload.getString("id"), payload) else queueDirect(chatId, payload.getString("id"), payload)
            flushOutboxQuietly()
        } catch (e: Exception) { /* без мережі: дія лишиться лише в мене */ }
    }

    private fun tombKey(chatId: String, msgId: String) = "tomb_${chatId}_$msgId"

    private fun refreshChatPreview(chatId: String) {
        val chat = store.chat(chatId) ?: return
        // 11.6: видалене не показується — у списку чатів попереднє повідомлення; якщо інших немає, рядок порожній.
        val last = store.messages(chatId, 50).lastOrNull { !it.deleted }
        chat.lastText = last?.let { previewText(it) } ?: ""
        chat.lastKind = last?.kind ?: ""
        chat.lastOutgoing = last?.outgoing ?: false
        store.saveChat(chat)
    }

    // ---------------------------------------------------------------- опитування, контакт, місце (Б8)

    private fun sendSpecial(chatId: String, kind: String, localText: String, fallback: String, key: String, data: JSONObject): Message {
        val id = newMsgId(); val ts = System.currentTimeMillis()
        val m = Message(chatId = chatId, msgId = id, sender = userId, ts = ts, kind = kind, text = localText, outgoing = true, status = MsgStatus.SENDING,
            extra = JSONObject(data.toString()))
        val p = decorate(chatId, m, basePayload("text", id, ts).put("text", fallback).put(key, data), false)
        queueChatMessage(m, p)
        return m
    }

    fun sendPoll(chatId: String, question: String, options: List<String>, multi: Boolean): Message {
        val opts = options.map { it.trim() }.filter { it.isNotEmpty() }.take(10)
        require(question.isNotBlank() && opts.size >= 2)
        val fallback = "Опитування: $question\n" + opts.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n") + "\n(Щоб проголосувати, оновіть Ластівку.)"
        val data = JSONObject().put("q", question.trim()).put("o", JSONArray(opts)).put("multi", multi)
        return sendSpecial(chatId, MsgKind.POLL, question.trim(), fallback, "poll", data).also { it.extra.put("votes", JSONObject()); store.updateMessage(it) }
    }

    /** Голос в опитуванні. Порожній список — забрати голос. */
    fun vote(m: Message, choices: List<Int>) {
        val votes = m.extra.optJSONObject("votes") ?: JSONObject()
        if (choices.isEmpty()) votes.remove(userId) else votes.put(userId, JSONArray(choices))
        m.extra.put("votes", votes); store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("vote", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("c", JSONArray(choices)))
    }

    /** Підсумок опитування: для кожного варіанта — скільки голосів. */
    fun pollCounts(m: Message): List<Int> {
        val n = m.extra.optJSONArray("o")?.length() ?: 0
        val counts = IntArray(n)
        val votes = m.extra.optJSONObject("votes") ?: return counts.toList()
        for (k in votes.keys()) { val a = votes.optJSONArray(k) ?: continue; for (i in 0 until a.length()) a.optInt(i, -1).takeIf { it in 0 until n }?.let { counts[it]++ } }
        return counts.toList()
    }

    fun myVote(m: Message): List<Int> = m.extra.optJSONObject("votes")?.optJSONArray(userId)?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: emptyList()

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.2: список справ

    /**
     * Список справ: назва і до 50 пунктів. who = "all" — позначати можуть усі, "author" — лише автор; add — чи можна додавати пункти.
     * Позначки зберігаються окремо для кожного пункту з часом: двоє позначили різні пункти — обидва лишаються;
     * той самий пункт — перемагає пізніший (при однаковому часі — більший id людини), тож на всіх телефонах однаково.
     */
    fun sendTodo(chatId: String, title: String, items: List<String>, who: String = "all", add: Boolean = true): Message {
        val list = items.map { it.trim() }.filter { it.isNotEmpty() }.take(TODO_MAX)
        require(title.isNotBlank() && list.isNotEmpty())
        val arr = JSONArray(); list.forEachIndexed { i, x -> arr.put(JSONObject().put("id", "i$i").put("x", x)) }
        val fallback = w("kind_todo").replaceFirstChar { it.uppercase() } + ": ${title.trim()}\n" + list.joinToString("\n") { "– $it" } + "\n" + w("todo_update")
        val data = JSONObject().put("t", title.trim()).put("items", arr).put("who", if (who == "author") "author" else "all").put("add", add)
        return sendSpecial(chatId, MsgKind.TODO, title.trim(), fallback, "todo", data).also { it.extra.put("st", JSONObject()); store.updateMessage(it) }
    }

    /** Хто може позначати цей список. */
    fun todoMayMark(m: Message, who: String = userId): Boolean = m.extra.optString("who", "all") != "author" || m.sender == who
    fun todoMayAdd(m: Message, who: String = userId): Boolean = m.extra.optBoolean("add", true) && todoMayMark(m, who) && (m.extra.optJSONArray("items")?.length() ?: 0) < TODO_MAX

    /** Пункти: id, текст, позначено, хто позначив. */
    fun todoItems(m: Message): List<TodoItem> {
        val items = m.extra.optJSONArray("items") ?: return emptyList()
        val st = m.extra.optJSONObject("st") ?: JSONObject()
        return (0 until items.length()).mapNotNull { i -> items.optJSONObject(i) }.map { o ->
            val s = st.optJSONObject(o.optString("id"))
            TodoItem(o.optString("id"), o.optString("x"), s?.optBoolean("on") == true, s?.optString("by") ?: "")
        }
    }

    fun todoMark(m: Message, item: String, on: Boolean) {
        if (!todoMayMark(m)) return
        val at = System.currentTimeMillis()
        if (!applyTodoMark(m, item, on, userId, at)) return
        store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("todo_mark", newMsgId(), at).put("target", m.msgId).put("item", item).put("on", on).put("at", at))
    }

    fun todoAdd(m: Message, text: String): Boolean {
        val x = text.trim().take(200)
        if (x.isEmpty() || !todoMayAdd(m)) return false
        val id = "a" + UUID.randomUUID().toString().take(8)
        if (!applyTodoAdd(m, id, x)) return false
        store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("todo_add", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("item", id).put("x", x))
        return true
    }

    private fun applyTodoMark(m: Message, item: String, on: Boolean, by: String, at: Long): Boolean {
        val items = m.extra.optJSONArray("items") ?: return false
        if ((0 until items.length()).none { items.optJSONObject(it)?.optString("id") == item }) return false
        val st = m.extra.optJSONObject("st") ?: JSONObject().also { m.extra.put("st", it) }
        val old = st.optJSONObject(item)
        if (old != null) { val oa = old.optLong("at"); if (oa > at || (oa == at && old.optString("by") >= by)) return false }
        st.put(item, JSONObject().put("on", on).put("by", by).put("at", at))
        return true
    }

    private fun applyTodoAdd(m: Message, id: String, x: String): Boolean {
        val items = m.extra.optJSONArray("items") ?: return false
        if (items.length() >= TODO_MAX || (0 until items.length()).any { items.optJSONObject(it)?.optString("id") == id }) return false
        items.put(JSONObject().put("id", id).put("x", x))
        return true
    }

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.3: переглянути один раз

    fun isOnce(m: Message) = m.extra.optBoolean("once")
    fun onceOpened(m: Message) = m.extra.optBoolean("once_done")

    /** Переглянули: файл зникає з цього телефона, відправнику йде знак — у нього теж зникає. */
    fun onceViewed(m: Message) {
        if (!isOnce(m) || onceOpened(m)) return
        forgetOnce(m)
        if (!m.outgoing) sendToChat(m.chatId, basePayload("once_open", newMsgId(), System.currentTimeMillis()).put("target", m.msgId))
    }

    private fun forgetOnce(m: Message) {
        m.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it).delete() }
        m.media = null; m.text = ""; m.extra.put("once_done", true)
        store.updateMessage(m); emit(Event.MessagesChanged(m.chatId)); emit(Event.ChatsChanged)
    }

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.4: нотатка про людину (лише на моїх телефонах)

    fun personNote(userId: String): String = store.get("pnote_$userId") ?: ""
    fun setPersonNote(userId: String, text: String) = store.put("pnote_$userId", text.trim().take(2000).ifEmpty { null })

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.6: хештеги (шукаємо на телефоні)

    fun hashtagSearch(tag: String, chatId: String?): List<Message> {
        val t = tag.trimStart('#').lowercase(); if (t.isEmpty()) return emptyList()
        val src = if (chatId != null) store.allMessages().filter { it.chatId == chatId } else store.allMessages()
        return src.filter { !it.deleted && it.kind != MsgKind.SYSTEM && Hashtags.find(it.text).any { h -> h.lowercase() == t } }.sortedBy { it.ts }
    }

    fun sendContact(chatId: String, name: String, phone: String): Message {
        val data = JSONObject().put("n", name).put("p", phone)
        return sendSpecial(chatId, MsgKind.CONTACT, "$name, $phone", "Контакт: $name, $phone", "contact", data)
    }

    fun mapLink(lat: Double, lon: Double): String = "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=17/%.6f/%.6f".format(java.util.Locale.US, lat, lon, lat, lon)

    fun sendLocation(chatId: String, lat: Double, lon: Double, accuracy: Float): Message {
        val data = JSONObject().put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble())
        val link = mapLink(lat, lon)
        return sendSpecial(chatId, MsgKind.LOCATION, link, "Моє місце: $link", "loc", data)
    }

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.9: де я зараз (місце наживо)

    /** Почати: звичайне «місце» (стара програма побачить його й посилання), плюс до якого часу воно оновлюється. */
    fun sendLive(chatId: String, lat: Double, lon: Double, accuracy: Float, minutes: Int): Message {
        val now = System.currentTimeMillis()
        val until = now + minutes * 60_000L
        val data = JSONObject().put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble()).put("live", until).put("upd", now)
        val link = mapLink(lat, lon)
        return sendSpecial(chatId, MsgKind.LOCATION, link, w("live_fallback") + " " + link, "loc", data)
    }

    fun liveUntil(m: Message): Long = m.extra.optLong("live")
    fun liveActive(m: Message, now: Long = System.currentTimeMillis()) = m.kind == MsgKind.LOCATION && liveUntil(m) > now && !m.extra.optBoolean("stopped")

    /** Нове місце. Надсилає лише телефон, що показує (служба сама стежить: не частіше ніж раз на хвилину і лише коли рухається). */
    fun liveUpdate(m: Message, lat: Double, lon: Double, accuracy: Float) {
        if (!m.outgoing || !liveActive(m)) return
        val now = System.currentTimeMillis()
        m.extra.put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble()).put("upd", now)
        m.text = mapLink(lat, lon); store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("loc_upd", newMsgId(), now).put("target", m.msgId).put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble()).put("at", now))
    }

    fun liveStop(m: Message) {
        if (!m.outgoing || m.kind != MsgKind.LOCATION || liveUntil(m) == 0L) return
        m.extra.put("stopped", true); store.updateMessage(m); emit(Event.MessagesChanged(m.chatId))
        sendToChat(m.chatId, basePayload("loc_upd", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("stop", true))
    }

    /** Мої місця наживо, що ще тривають (для служби після перезапуску). */
    fun myLive(): List<Message> = store.allMessages().filter { it.outgoing && liveActive(it) }

    // ---------------------------------------------------------------- автовидалення (Б4), закріплення (Б7), пізніше (Б6)

    fun ttlText(ttl: Long): String = when {
        ttl <= 0 -> w("ttl_off")
        ttl % 86400 == 0L && ttl / 86400 == 30L -> w("ttl_month")
        ttl % (7 * 86400) == 0L -> wn("ttl_weeks", (ttl / (7 * 86400)).toInt())
        ttl % 86400 == 0L -> wn("ttl_days", (ttl / 86400).toInt())
        ttl % 3600 == 0L -> wn("ttl_hours", (ttl / 3600).toInt())
        else -> wn("ttl_min", (ttl / 60).toInt())
    }

    private fun ttlLine(who: String, ttl: Long) =
        if (ttl <= 0) w("ttl_line_off", "who" to who) else w("ttl_line_on", "who" to who, "ttl" to ttlText(ttl))

    /** Вмикає або вимикає автовидалення для чату. У групі — лише адміністратор. */
    fun setChatTtl(chatId: String, ttl: Long) {
        val g = store.group(chatId)
        if (g != null && !g.adminMay(userId, "info")) throw IllegalStateException("not_admin")
        val chat = store.chat(chatId) ?: return
        chat.ttl = ttl.coerceAtLeast(0); store.saveChat(chat)
        addSystemMessage(chatId, if (chat.ttl <= 0) w("ttl_me_off") else w("ttl_me_on", "ttl" to ttlText(chat.ttl)))
        emit(Event.ChatsChanged)
        sendToChat(chatId, basePayload("ttl_set", newMsgId(), System.currentTimeMillis()).put("ttl", chat.ttl))
    }

    private var lastSweep = 0L

    /** Видаляє прострочені повідомлення разом із файлами. Повертає, скільки видалено. */
    fun sweepExpired(force: Boolean = false): Int {
        val now = System.currentTimeMillis()
        if (!force && now - lastSweep < 30_000) return 0
        lastSweep = now
        val gone = store.allMessages().filter { it.expireAt in 1..now }
        val chats = HashSet<String>()
        for (msg in gone) {
            msg.media?.local?.let { f -> if (f.isNotEmpty()) File(f).delete() }
            store.deleteMessage(msg); chats.add(msg.chatId)
        }
        for (c in chats) { refreshChatPreview(c); emit(Event.MessagesChanged(c)) }
        if (chats.isNotEmpty()) emit(Event.ChatsChanged)
        return gone.size
    }

    private fun applyPin(chatId: String, msgId: String, on: Boolean) {
        val chat = store.chat(chatId) ?: return
        val list = chat.pinList.filter { it != msgId }.toMutableList()
        if (on) list.add(msgId)
        chat.pins = list.takeLast(20).joinToString(","); store.saveChat(chat)
        emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged)
    }

    /** Закріпити або відкріпити повідомлення в чаті. У групі — лише адміністратор. */
    fun pinMessage(m: Message, on: Boolean) {
        val g = store.group(m.chatId)
        if (g != null && !g.adminMay(userId, "pin") && !g.membersPin) throw IllegalStateException("not_admin")
        applyPin(m.chatId, m.msgId, on)
        sendToChat(m.chatId, basePayload("pin", newMsgId(), System.currentTimeMillis()).put("target", m.msgId).put("on", on))
    }

    fun pinnedMessages(chatId: String): List<Message> = store.chat(chatId)?.pinList?.mapNotNull { store.message(chatId, it) }?.filter { !it.deleted } ?: emptyList()

    data class Scheduled(val id: String, val chatId: String, val text: String, val at: Long, val silent: Boolean)

    private fun loadScheduled(): MutableList<Scheduled> {
        val a = store.get("scheduled")?.let { JSONArray(it) } ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Scheduled(it.getString("id"), it.getString("chat"), it.getString("text"), it.getLong("at"), it.optBoolean("sil")) }.toMutableList()
    }

    private fun saveScheduled(l: List<Scheduled>) {
        store.put("scheduled", JSONArray(l.map { JSONObject().put("id", it.id).put("chat", it.chatId).put("text", it.text).put("at", it.at).put("sil", it.silent) }).toString())
    }

    /** Надіслати пізніше: лежить лише на телефоні, доки не настане час. */
    fun scheduleText(chatId: String, text: String, at: Long, silent: Boolean = false): Scheduled = synchronized(this) {
        val s = Scheduled(newMsgId(), chatId, text, at, silent)
        saveScheduled(loadScheduled().apply { add(s) }); emit(Event.MessagesChanged(chatId)); s
    }

    fun scheduled(chatId: String? = null): List<Scheduled> = synchronized(this) { loadScheduled().filter { chatId == null || it.chatId == chatId }.sortedBy { it.at } }

    fun cancelScheduled(id: String) = synchronized(this) {
        val l = loadScheduled(); val s = l.firstOrNull { it.id == id } ?: return@synchronized
        saveScheduled(l - s); emit(Event.MessagesChanged(s.chatId))
    }

    /** Надсилає все, чий час настав. Повертає, скільки надіслано. */
    fun flushScheduled(now: Long = System.currentTimeMillis()): Int {
        val due = synchronized(this) {
            val l = loadScheduled(); val d = l.filter { it.at <= now }
            if (d.isNotEmpty()) saveScheduled(l - d.toSet()); d
        }
        for (s in due) sendText(s.chatId, s.text, silent = s.silent)
        return due.size
    }

    // ---------------------------------------------------------------- фото профілю (В6): зашифроване, лише для друзів

    fun avatarFile(userId: String): File? = (if (userId == this.userId) store.get("my_photo_local") else store.get("avatar_$userId"))?.let { File(it) }?.takeIf { it.exists() }

    /** Нове фото профілю (вже зменшене, JPEG). Друзі отримують його зашифрованим. */
    fun setMyPhoto(jpeg: File) {
        val f = File(filesDir, "avatar/me.jpg"); f.parentFile?.mkdirs()
        if (jpeg.absolutePath != f.absolutePath) jpeg.copyTo(f, overwrite = true)
        val media = Media(size = f.length(), mime = "image/jpeg", name = "photo.jpg", local = f.absolutePath)
        uploadMedia(media)
        store.put("my_photo_local", f.absolutePath)
        store.put("my_photo_media", media.toJson(withLocal = false).toString())
        for (c in store.contacts().filter { it.state == "friend" }) try { sendMyPhotoTo(c.id) } catch (e: Exception) { }
        flushOutboxQuietly()
        emit(Event.ContactsChanged)
    }

    fun removeMyPhoto() {
        store.get("my_photo_local")?.let { File(it).delete() }
        store.put("my_photo_local", null); store.put("my_photo_media", null)
        for (c in store.contacts().filter { it.state == "friend" }) try { sendMyPhotoTo(c.id) } catch (e: Exception) { }
        flushOutboxQuietly()
        emit(Event.ContactsChanged)
    }

    // ---------------------------------------------------------------- 12 (ніч), розділ 22.5: день народження

    /** Мій день народження: день, місяць, рік (0 — без року). null — не вказано. */
    fun myBirthday(): Triple<Int, Int, Int>? = store.get("my_bday")?.let { JSONObject(it) }?.let { Triple(it.optInt("d"), it.optInt("m"), it.optInt("y")) }
    /** Хто бачить: "friends" або "nobody" (від початку). */
    fun myBirthdayWho(): String = store.get("my_bday_who") ?: "nobody"

    fun setMyBirthday(day: Int, month: Int, year: Int, who: String) {
        require(month in 1..12 && day in 1..31)
        store.put("my_bday", JSONObject().put("d", day).put("m", month).put("y", if (year in 1900..2100) year else 0).toString())
        store.put("my_bday_who", if (who == "friends") "friends" else "nobody")
        sendBirthdayToFriends()
    }

    fun clearMyBirthday() { store.put("my_bday", null); sendBirthdayToFriends() }

    private fun sendBirthdayToFriends() {
        for (c in store.contacts().filter { it.state == "friend" }) try { sendBirthdayTo(c.id) } catch (e: Exception) { }
        flushOutboxQuietly()
    }

    /** Дата йде друзям зашифрованою, як фото профілю. «Ніхто» — друзям іде порожньо, і вони її забувають. */
    private fun sendBirthdayTo(user: String) {
        val b = myBirthday()
        val p = basePayload("bday", newMsgId(), System.currentTimeMillis())
        if (b != null && myBirthdayWho() == "friends") p.put("d", b.first).put("m", b.second).put("y", b.third)
        else if (store.get("bday_sent_empty_$user") == "1") return
        queueDirect(user, p.getString("id"), p)
        store.put("bday_sent_empty_$user", if (p.has("d")) null else "1")
    }

    fun birthdayOf(user: String): Triple<Int, Int, Int>? = store.get("bday_$user")?.let { JSONObject(it) }?.let { Triple(it.optInt("d"), it.optInt("m"), it.optInt("y")) }

    /** Друзі, у кого сьогодні день народження. 29 лютого в невисокосний рік — 28 лютого. */
    fun birthdaysOn(day: Int, month: Int, leap: Boolean): List<Contact> = store.contacts().filter { c ->
        c.state == "friend" && birthdayOf(c.id)?.let { (d, m) -> (d == day && m == month) || (!leap && d == 29 && m == 2 && day == 28 && month == 2) } == true
    }

    private fun sendMyPhotoTo(user: String) {
        val p = basePayload("avatar", newMsgId(), System.currentTimeMillis())
        store.get("my_photo_media")?.let { p.put("media", JSONObject(it)) }
        if (!p.has("media") && store.get("my_photo_sent_empty_$user") == "1") return
        queueDirect(user, p.getString("id"), p)
        if (!p.has("media")) store.put("my_photo_sent_empty_$user", "1") else store.put("my_photo_sent_empty_$user", null)
    }

    // ---------------------------------------------------------------- теми (Д) і коментарі (Е)

    data class Topic(val id: String, val title: String, val closed: Boolean = false, val pinned: Boolean = false)

    /** Теми групи: закріплені спершу, видалені не показуються. */
    fun topics(groupId: String): List<Topic> {
        val a = store.get("topics_$groupId")?.let { JSONArray(it) } ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("del") }
            .map { Topic(it.getString("id"), it.getString("title"), it.optBoolean("closed"), it.optBoolean("pin")) }
            .sortedBy { if (it.pinned) 0 else 1 }
    }

    /** Чи може людина створювати теми (3.3): адміністратор або всі, якщо це дозволено окремо. */
    fun canCreateTopic(groupId: String): Boolean = store.group(groupId)?.let { it.isAdmin(userId) || it.perm("m_topics", false) } == true

    private fun editTopicLocal(groupId: String, id: String, change: (JSONObject) -> Unit) {
        val a = store.get("topics_$groupId")?.let { JSONArray(it) } ?: return
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) change(a.getJSONObject(i))
        store.put("topics_$groupId", a.toString())
        emit(Event.GroupChanged(groupId))
    }

    /** Змінити тему (лише адміністратор): назва, закрита, закріплена, видалена. Іде зашифрованим повідомленням. */
    fun editTopic(groupId: String, id: String, title: String? = null, closed: Boolean? = null, pinned: Boolean? = null, delete: Boolean = false) {
        val g = store.group(groupId) ?: throw IllegalStateException("no_group")
        if (!g.isAdmin(userId)) throw IllegalStateException("not_admin")
        val p = basePayload("topic_edit", newMsgId(), System.currentTimeMillis()).put("tid", id)
        title?.let { p.put("title", it.trim().take(60)) }; closed?.let { p.put("closed", it) }; pinned?.let { p.put("pin", it) }; if (delete) p.put("del", true)
        applyTopicEdit(groupId, p)
        sendToChat(groupId, p)
    }

    private fun applyTopicEdit(groupId: String, p: JSONObject) = editTopicLocal(groupId, p.getString("tid")) { o ->
        p.optString("title").takeIf { it.isNotBlank() }?.let { o.put("title", it.take(60)) }
        if (p.has("closed")) o.put("closed", p.optBoolean("closed"))
        if (p.has("pin")) o.put("pin", p.optBoolean("pin"))
        if (p.optBoolean("del")) o.put("del", true)
    }

    /** Скільки нових у темі ("" — «Загальна»). */
    fun topicUnread(groupId: String, topicId: String): Int {
        val since = store.get("tread_${groupId}_$topicId")?.toLongOrNull() ?: 0L
        return messages(groupId).count { !it.outgoing && it.topic == topicId && it.ts > since && it.commentOf.isEmpty() && it.kind != MsgKind.SYSTEM }
    }

    fun topicsUnread(groupId: String): Int = (listOf("") + topics(groupId).map { it.id }).sumOf { topicUnread(groupId, it) }

    fun markTopicRead(groupId: String, topicId: String?) {
        val now = System.currentTimeMillis().toString()
        if (topicId == null) (listOf("") + topics(groupId).map { it.id }).forEach { store.put("tread_${groupId}_$it", now) }
        else store.put("tread_${groupId}_$topicId", now)
        emit(Event.GroupChanged(groupId))
    }

    /** Наступна тема з новими після поточної (по колу). */
    fun nextUnreadTopic(groupId: String, after: String?): String? {
        val keys = listOf("") + topics(groupId).map { it.id }
        val start = keys.indexOf(after ?: "").coerceAtLeast(0)
        for (k in 1..keys.size) { val t = keys[(start + k) % keys.size]; if (t != after && topicUnread(groupId, t) > 0) return t }
        return null
    }

    fun topicMuted(groupId: String, topicId: String) = store.get("tmute_${groupId}_$topicId") == "1"
    fun setTopicMuted(groupId: String, topicId: String, on: Boolean) { store.put("tmute_${groupId}_$topicId", if (on) "1" else null); emit(Event.GroupChanged(groupId)) }

    private fun saveTopic(groupId: String, id: String, title: String) {
        if (title.isBlank() || topics(groupId).any { it.id == id }) return
        val a = store.get("topics_$groupId")?.let { JSONArray(it) } ?: JSONArray()
        a.put(JSONObject().put("id", id).put("title", title))
        store.put("topics_$groupId", a.toString())
        addSystemMessage(groupId, w("new_topic", "title" to title))
        emit(Event.GroupChanged(groupId))
    }

    /** Нова тема в групі. Створює адміністратор (або учасник, якщо їм дозволено додавати). Назва йде зашифрованою. */
    fun createTopic(groupId: String, title: String): Topic {
        val g = store.group(groupId) ?: throw IllegalStateException("no_group")
        if (!g.isAdmin(userId) && !g.perm("m_topics", false)) throw IllegalStateException("not_admin")
        val t = Topic(newMsgId(), title.trim().take(60))
        saveTopic(groupId, t.id, t.title)
        sendToChat(groupId, basePayload("topic_new", newMsgId(), System.currentTimeMillis()).put("tid", t.id).put("title", t.title))
        return t
    }

    /** Пошук у чаті (3.2): за словом, людиною і проміжком днів. Порожнє слово — усі повідомлення людини або за дні. */
    fun search(chatId: String, text: String, sender: String? = null, fromTs: Long = 0, toTs: Long = Long.MAX_VALUE): List<Message> =
        messages(chatId).filter { m ->
            !m.deleted && m.kind != MsgKind.SYSTEM && m.ts in fromTs..toTs &&
                (sender == null || m.sender == sender || (sender == userId && m.outgoing)) &&
                (text.isBlank() || m.text.contains(text.trim(), true) || (m.media?.name ?: "").contains(text.trim(), true))
        }

    fun comments(chatId: String, postId: String): List<Message> = messages(chatId).filter { it.commentOf == postId }

    /** 4.2: скільки нових коментарів під дописом (ще не відкритих). */
    fun commentsUnread(chatId: String, postId: String): Int {
        val since = store.get("cread_${chatId}_$postId")?.toLongOrNull() ?: 0L
        return comments(chatId, postId).count { !it.outgoing && it.ts > since }
    }
    fun markCommentsRead(chatId: String, postId: String) { store.put("cread_${chatId}_$postId", System.currentTimeMillis().toString()) }

    /** 4.7: коментарі до окремого допису вимкнено (адміністратор). */
    fun commentsClosed(chatId: String, postId: String) = store.get("cmtoff_${chatId}_$postId") == "1"

    fun setPostComments(chatId: String, postId: String, on: Boolean) {
        val g = store.group(chatId) ?: throw IllegalStateException("no_group")
        if (!g.isAdmin(userId)) throw IllegalStateException("not_admin")
        store.put("cmtoff_${chatId}_$postId", if (on) null else "1")
        sendToChat(chatId, basePayload("cmt_off", newMsgId(), System.currentTimeMillis()).put("target", postId).put("off", !on))
        emit(Event.MessagesChanged(chatId))
    }

    /** Чи можна мені коментувати цей допис (4.5–4.7): коментарі ввімкнено, допис не закрито, «хто може» дозволяє. */
    fun canComment(chatId: String, postId: String): Boolean {
        val g = store.group(chatId) ?: return true
        if (g.isAdmin(userId)) return true
        if (g.channel && (!g.comments || g.permStr("c_who", "all") == "admins")) return false
        return !commentsClosed(chatId, postId)
    }

    // ---------------------------------------------------------------- дзвінки (розділ 2)

    data class CallRecord(val id: String, val peer: String, val outgoing: Boolean, val video: Boolean, val ts: Long, var duration: Long, var result: String) {
        fun toJson() = JSONObject().put("id", id).put("peer", peer).put("out", outgoing).put("video", video).put("ts", ts).put("dur", duration).put("res", result)
        companion object { fun of(o: JSONObject) = CallRecord(o.getString("id"), o.getString("peer"), o.optBoolean("out"), o.optBoolean("video"), o.getLong("ts"), o.optLong("dur"), o.optString("res")) }
    }

    /** Журнал дзвінків лише на телефоні. result: answered, missed, rejected, busy, failed, not_allowed, cancelled. */
    fun callLog(): List<CallRecord> = synchronized(callLock) {
        val a = store.get("calls")?.let { JSONArray(it) } ?: JSONArray()
        (0 until a.length()).map { CallRecord.of(a.getJSONObject(it)) }.sortedByDescending { it.ts }
    }

    private val callLock = Any()
    private val activeCalls = HashMap<String, Long>() // id -> коли почався (для тривалості)

    private fun saveCall(r: CallRecord) = synchronized(callLock) {
        val list = callLog().filter { it.id != r.id }.toMutableList()
        list.add(0, r)
        store.put("calls", JSONArray(list.take(200).map { it.toJson() }).toString())
        emit(Event.CallsChanged)
    }

    private fun updateCall(id: String, block: (CallRecord) -> Unit) = synchronized(callLock) {
        callLog().firstOrNull { it.id == id }?.let { block(it); saveCall(it) }
    }

    fun clearCallLog() { store.put("calls", null); emit(Event.CallsChanged) }

    private fun sendCall(peer: String, kind: String, callId: String, extra: JSONObject.() -> Unit) {
        val p = basePayload(kind, newMsgId(), System.currentTimeMillis()).put("cid", callId)
        p.extra()
        queueDirect(peer, p.getString("id"), p)
        flushOutboxQuietly()
    }

    /** Почати дзвінок: SDP з усіма кандидатами вже в описі (без окремих повідомлень про кандидатів). */
    fun startCall(peer: String, sdp: String, video: Boolean): String {
        val id = newMsgId()
        saveCall(CallRecord(id, peer, true, video, System.currentTimeMillis(), 0, "calling"))
        sendCall(peer, "call_offer", id) { put("sdp", sdp).put("video", video) }
        return id
    }

    fun answerCall(peer: String, callId: String, sdp: String) {
        activeCalls[callId] = System.currentTimeMillis()
        updateCall(callId) { it.result = "answered" }
        sendCall(peer, "call_answer", callId) { put("sdp", sdp) }
    }

    /** Зб. 10, пункт 14: знак «дзвоню» — наш телефон показав вхідний дзвінок. Стара програма цей знак мовчки пропускає. */
    fun callRinging(peer: String, callId: String) = sendCall(peer, "call_ringing", callId) {}
    /** Зб. 11: «я розмовляю, твій дзвінок у мене другий». Стара програма пропускає цей знак. */
    fun callWaiting(peer: String, callId: String) = sendCall(peer, "call_waiting", callId) {}
    /** Зб. 11: утримання. Стара програма цей знак пропускає — тоді лише ми самі вимикаємо свій мікрофон і звук. */
    fun callHold(peer: String, callId: String, on: Boolean) = sendCall(peer, "call_hold", callId) { put("on", on) }

    /** З'єднання встановлено: з цього моменту рахується тривалість. */
    fun callConnected(callId: String) { if (callId !in activeCalls) activeCalls[callId] = System.currentTimeMillis(); updateCall(callId) { it.result = "answered" } }

    /** Завершити, відхилити або скасувати. reason: ended, rejected, busy, timeout, failed, not_allowed. */
    fun endCall(peer: String, callId: String, reason: String) {
        val started = activeCalls.remove(callId)
        updateCall(callId) { r ->
            if (started != null) { r.duration = System.currentTimeMillis() - started; if (r.result == "calling") r.result = "answered" }
            else if (r.result == "calling" || r.result == "ringing") r.result = when (reason) { "rejected" -> "rejected"; "timeout" -> if (r.outgoing) "no_answer" else "missed"; "busy" -> "busy"; "failed" -> "failed"; else -> if (r.outgoing) "cancelled" else "rejected" }
        }
        sendCall(peer, "call_end", callId) { put("reason", reason) }
    }

    /** Чи може ця людина мені дзвонити: друг і в налаштуваннях не «ніхто». */
    fun canCallMe(user: String): Boolean = store.contact(user)?.state == "friend" && serverSettings().optString("who_can_call", "friends") != "nobody"

    private fun handleCall(sender: String, kind: String, p: JSONObject, serverTs: Long) {
        val id = p.optString("cid").ifEmpty { return }
        when (kind) {
            "call_offer" -> {
                val video = p.optBoolean("video")
                val ts = p.optLong("ts", serverTs)
                if (callLog().any { it.id == id }) return
                saveCall(CallRecord(id, sender, false, video, ts, 0, "ringing"))
                when {
                    !canCallMe(sender) -> { updateCall(id) { it.result = "not_allowed" }; sendCall(sender, "call_end", id) { put("reason", "not_allowed") } }
                    // Дзвінок дійшов запізно (телефон був без зв'язку): лише «пропущений».
                    System.currentTimeMillis() - ts > 60_000 -> updateCall(id) { it.result = "missed" }
                    else -> emit(Event.CallOffer(sender, id, p.optString("sdp"), video))
                }
            }
            "call_ringing" -> emit(Event.CallRinging(sender, id))
            "call_waiting" -> emit(Event.CallWaiting(sender, id))
            "call_hold" -> emit(Event.CallHold(sender, id, p.optBoolean("on")))
            "call_answer" -> {
                updateCall(id) { it.result = "answered" }
                emit(Event.CallAnswer(sender, id, p.optString("sdp")))
            }
            "call_end" -> {
                val reason = p.optString("reason", "ended")
                val started = activeCalls.remove(id)
                updateCall(id) { r ->
                    if (started != null) r.duration = System.currentTimeMillis() - started
                    else if (r.result == "ringing") r.result = "missed"
                    else if (r.result == "calling") r.result = when (reason) { "rejected" -> "rejected"; "busy" -> "busy"; "not_allowed" -> "not_allowed"; else -> "no_answer" }
                }
                emit(Event.CallEnded(sender, id, reason))
            }
        }
    }

    /** Зб. 11: скільки пройшло через посередника за дзвінок (приблизно) — сервер рахує гігабайти за місяць. */
    fun reportTurnUsage(provider: String, bytes: Long) { if (provider.isNotEmpty() && bytes > 0) try { api.post("/v1/turn/usage", JSONObject().put("provider", provider).put("bytes", bytes)) } catch (e: Exception) { } }

    /** Сервери для з'єднання: STUN, а якщо власник налаштував Cloudflare TURN — і тимчасовий доступ до TURN. */
    fun iceServers(voice: Boolean = true): JSONObject = try { api.get(if (voice) "/v1/turn?kind=voice" else "/v1/turn") } catch (e: Exception) { JSONObject().put("ice_servers", JSONArray().put(JSONObject().put("urls", JSONArray().put("stun:stun.cloudflare.com:3478")))).put("turn", false) }

    /** Створює чат «Збережене», якщо його ще немає. */
    fun ensureSaved(title: String) {
        val c = store.chat(ChatKind.SAVED_ID)
        if (c == null) store.saveChat(Chat(ChatKind.SAVED_ID, ChatKind.SAVED, title))
        // 11.6: назва «Збереженого» — мовою програми (раніше лишалася тією, якою його створили).
        else if (title.isNotEmpty() && c.title != title) { c.title = title; store.saveChat(c) }
    }

    /** 11.6: чи є у «Збереженому» хоч один запис (саме запис, а не лише час останнього — після видалення всього час лишається). */
    fun savedHasContent(): Boolean = store.messages(ChatKind.SAVED_ID, 50).any { !it.deleted }

    /** 11.6: куди переслати чи поділитися: «Збережене» завжди є й стоїть першим, навіть порожнє. */
    fun forwardTargets(exclude: String): List<Chat> {
        val all = chatList().filter { it.id != exclude }
        return all.filter { it.id == ChatKind.SAVED_ID } + all.filter { it.id != ChatKind.SAVED_ID }
    }

    /** Голосові, які вже прослухали (для запису біля вуха: спершу непрослухане). */
    private val heard: MutableSet<String> by lazy { (store.get("heard")?.let { org.json.JSONArray(it) }?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()).toMutableSet() }
    fun isHeard(m: Message): Boolean = synchronized(heard) { "${m.chatId}:${m.msgId}" in heard }
    fun markHeard(m: Message) = synchronized(heard) {
        if (heard.add("${m.chatId}:${m.msgId}")) store.put("heard", org.json.JSONArray(heard.toList().takeLast(2000)).toString())
    }

    /** Відкрили чат: усе прочитано. Позначку «прочитано» друг побачить, якщо вона увімкнена. */
    fun markRead(chatId: String) {
        val chat = store.chat(chatId) ?: return
        val unreadMsgs = store.messages(chatId).filter { !it.outgoing && it.readAt == 0L && it.kind != MsgKind.SYSTEM }
        if (chat.unread == 0 && unreadMsgs.isEmpty()) return
        chat.unread = 0
        store.saveChat(chat)
        val now = System.currentTimeMillis()
        for (m in unreadMsgs) { m.readAt = now; store.updateMessage(m) }
        emit(Event.ChatsChanged)
        if (store.group(chatId) == null && settingBool("read_receipts", true) && unreadMsgs.isNotEmpty()) {
            val ids = JSONArray(); unreadMsgs.forEach { ids.put(it.msgId) }
            sendControl(chatId, basePayload("receipt", newMsgId(), now).put("ids", ids).put("s", "read"))
        }
    }

    /** Перше непрочитане повідомлення: з нього починається відкритий чат. */
    fun firstUnread(chatId: String): Message? = store.messages(chatId).firstOrNull { !it.outgoing && it.readAt == 0L && it.kind != MsgKind.SYSTEM }

    // ---------------------------------------------------------------- отримання

    private val pendingReceipts = HashMap<String, JSONArray>()

    /** Забирає все з сервера, розшифровує, зберігає і лише тоді підтверджує. */
    fun sync(): Int {
        if (!isRegistered || replaced) return 0
        var total = 0
        synchronized(lock) {
            // 7.4: між сторінками підтвердження отриманого йде разом із запитом наступної сторінки (один запит замість двох).
            // Уже оброблене, але ще не підтверджене (зв'язок обірвався), лежить у pending_ack: удруге не обробляємо.
            val pending = store.get("pending_ack")?.let { JSONArray(it) } ?: JSONArray()
            val done = HashSet<Long>().apply { for (i in 0 until pending.length()) add(pending.getLong(i)) }
            var ack = pending
            while (true) {
                val list = try {
                    if (combinedInbox) try { api.post("/v1/inbox", JSONObject().put("ack", ack).put("limit", 100).put("caps", JSONArray().put("posts"))).getJSONArray("messages") }
                        catch (e: ApiException) { if (e.status == 404 || e.status == 405) { combinedInbox = false; if (ack.length() > 0) api.post("/v1/ack", JSONObject().put("seqs", ack)); api.get("/v1/inbox?limit=100").getJSONArray("messages") } else throw e }
                    else { if (ack.length() > 0) api.post("/v1/ack", JSONObject().put("seqs", ack)); api.get("/v1/inbox?limit=100").getJSONArray("messages") }
                } catch (e: ApiException) {
                    if (e.code == "device_replaced") { replaced = true; emit(Event.DeviceReplaced) }
                    throw e
                }
                done.clear(); store.put("pending_ack", null)
                if (list.length() == 0) break
                val seqs = JSONArray()
                for (i in 0 until list.length()) {
                    val raw = list.getJSONObject(i)
                    val seq = raw.getLong("seq")
                    if (seq !in done) try { processIncoming(raw) } catch (e: Exception) { /* збережено як «не вдалося розшифрувати» */ }
                    seqs.put(seq); done.add(seq)
                }
                store.put("pending_ack", seqs.toString())
                ack = seqs
                total += list.length()
                if (list.length() < 100) break
            }
            // Останню сторінку підтверджуємо одразу: якщо чекати до наступного разу, після переїзду на новий телефон
            // сервер віддав би ці повідомлення ще раз. Так підтвердження йде разом із запитом лише між сторінками.
            if (ack.length() > 0 && store.get("pending_ack") != null) {
                api.post("/v1/ack", JSONObject().put("seqs", ack))
                store.put("pending_ack", null)
            }
            sendPendingReceipts()
        }
        flushOutboxQuietly()
        try { if (total > 0) ensureKeys() } catch (e: Exception) { /* пізніше */ }
        try { flushScheduled() } catch (e: Exception) { }
        try { sweepExpired() } catch (e: Exception) { }
        return total
    }

    /** Чат, відкритий зараз на екрані: там повідомлення одразу прочитане, тож окремого «доставлено» не треба (7.4). */
    @Volatile var openChatId: String? = null
    @Volatile private var combinedInbox = true

    private fun sendPendingReceipts() {
        if (pendingReceipts.isEmpty()) return
        val copy = HashMap(pendingReceipts)
        pendingReceipts.clear()
        for ((peer, ids) in copy) if (peer != openChatId) sendControl(peer, basePayload("receipt", newMsgId(), System.currentTimeMillis()).put("ids", ids).put("s", "delivered"))
    }

    private fun processIncoming(raw: JSONObject) {
        val sender = raw.getString("sender")
        val type = raw.getInt("type")
        when (type) {
            100 -> handleSystem(JSONObject(raw.getString("body")), raw.optLong("ts", System.currentTimeMillis()))
            0, 1 -> {
                val viaGroup = raw.optString("group")
                val plaintext = try { decryptOlm(sender, type, raw.getString("body")) } catch (e: Exception) {
                    if (viaGroup.isEmpty()) storeUndecryptable(sender, null, raw)
                    // Нова сесія, щоб наступні повідомлення розшифровувалися.
                    if (viaGroup.isEmpty() && store.contact(sender)?.state == "friend") {
                        try { store.dropSessions(sender); sendControl(sender, basePayload("ping", newMsgId(), System.currentTimeMillis())) } catch (x: Exception) { }
                    }
                    return
                }
                val p = JSONObject(plaintext)
                // 12: через кімнату — сигнали з'єднання й повідомлення людині з кімнати (сервер перевірив, що обоє в кімнаті).
                if (viaGroup.isNotEmpty() && p.optString("k") != "room_key" && rooms.isRoom(viaGroup)) {
                    if (store.contact(sender)?.state == "blocked") return
                    if (p.optString("k") in ROOM_DIRECT_KINDS) { if (!rooms.onOlm(viaGroup, sender, p, raw.optLong("ts"))) handlePayload(sender, p, null, raw.optLong("ts")) }
                    else if (p.optString("k") == "rsig") rooms.onOlm(viaGroup, sender, p, raw.optLong("ts"))
                    return
                }
                // Через групу дозволено лише ключі групи.
                if (viaGroup.isNotEmpty() && p.optString("k") != "room_key") return
                handlePayload(sender, p, null, raw.optLong("ts"))
            }
            // 5.2 (зб. 10): короткий знак «у каналі новий допис» — сам допис лежить на сервері один раз.
            11 -> { val group = raw.optString("group"); if (group.isNotEmpty()) fetchPosts(group) }
            10 -> {
                val group = raw.optString("group")
                val outer = JSONObject(raw.getString("body"))
                val igs = store.inboundGroupSession(outer.getString("s"))
                if (igs == null || igs.first != sender) {
                    savePendingGroup(raw)
                    return
                }
                val d = try { crypto.groupDecrypt(igs.second, outer.getString("b")) } catch (e: CryptoException) { storeUndecryptable(sender, group, raw); return }
                store.saveInboundGroupSession(outer.getString("s"), sender, group, d.pickle)
                handlePayload(sender, JSONObject(d.plaintext), group, raw.optLong("ts"))
            }
        }
    }

    /**
     * 5.2, 5.3: забрати дописи каналу з сервера після останнього забраного номера.
     * Новий підписник забирає з початку, тож бачить і старі дописи (ключі до них надсилає адміністратор).
     */
    fun fetchPosts(group: String) {
        var after = store.get("posts_after_$group")?.toLongOrNull() ?: 0L
        for (page in 0 until 20) {
            val arr = try { api.get("/v1/groups/$group/posts?after=$after&limit=100").getJSONArray("posts") } catch (e: Exception) { return }
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                after = maxOf(after, p.getLong("seq"))
                if (p.getString("sender") == userId) continue
                if (store.message(group, p.getString("id")) != null) continue
                try { processIncoming(JSONObject().put("sender", p.getString("sender")).put("type", 10).put("body", p.getString("body")).put("group", group).put("ts", p.optLong("ts")).put("id", p.getString("id"))) } catch (e: Exception) { }
            }
            store.put("posts_after_$group", after.toString())
            if (arr.length() < 100) break
        }
    }

    private fun decryptOlm(sender: String, type: Int, body: String): String {
        val sessions = store.sessions(sender)
        if (type == 0) {
            val (sid, curve) = crypto.preKeyInfo(body)
            sessions.firstOrNull { it.sessionId == sid }?.let { s ->
                val d = crypto.decrypt(s.pickle, type, body)
                s.pickle = d.pickle; s.lastUsed = System.currentTimeMillis(); store.saveSession(s)
                return d.plaintext
            }
            var contact = store.contact(sender)
            if (contact == null || contact.curve25519.isEmpty() || contact.curve25519 != curve) contact = try { fetchProfile(sender) } catch (e: IOException) { contact }
            if (contact != null && contact.curve25519.isNotEmpty() && contact.curve25519 != curve) throw CryptoException("identity_mismatch")
            val r = crypto.inbound(store.get("account")!!, curve, body)
            store.put("account", r.account)
            store.saveSession(OlmSession(sender, r.sessionId, r.pickle, System.currentTimeMillis()))
            return r.plaintext
        }
        for (s in sessions) {
            try {
                val d = crypto.decrypt(s.pickle, type, body)
                s.pickle = d.pickle; s.lastUsed = System.currentTimeMillis(); store.saveSession(s)
                return d.plaintext
            } catch (e: CryptoException) { /* наступна сесія */ }
        }
        throw CryptoException("no_session")
    }

    private fun storeUndecryptable(sender: String, group: String?, raw: JSONObject) {
        val chatId = group ?: sender
        if (group == null) ensureDirectChat(sender)
        val m = Message(chatId = chatId, msgId = "bad-" + raw.optString("id"), sender = sender, ts = raw.optLong("ts", System.currentTimeMillis()),
            kind = MsgKind.UNDECRYPTABLE, text = w("undecryptable_text"), status = MsgStatus.RECEIVED)
        if (store.addMessage(m)) { touchChat(m, true); emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged) }
    }

    /** internal — для тесту «видалити прийшло раніше за повідомлення» (11.6). */
    internal fun handlePayload(sender: String, p: JSONObject, group: String?, serverTs: Long) {
        val chatId = group ?: sender
        val kind = p.optString("k")
        val contact = store.contact(sender)
        if (group == null && contact?.state == "blocked") return
        when (kind) {
            "text", "voice", "photo", "file", "video" -> {
                if (group == null) ensureDirectChat(sender)
                val ts = p.optLong("ts", serverTs).let { if (it <= 0 || it > System.currentTimeMillis() + 60_000) serverTs else it }
                val m = Message(chatId = chatId, msgId = p.getString("id"), sender = sender, ts = ts, kind = kind, text = p.optString("text"),
                    status = MsgStatus.RECEIVED, media = Media.fromJson(p.optJSONObject("media"))?.also { it.local = "" },
                    replyTo = p.optString("reply"), forwarded = p.optBoolean("fwd"), silent = p.optBoolean("sil"))
                // Опитування, контакт, місце йдуть як текст: стара програма покаже текст і попросить оновитися.
                p.optJSONObject("poll")?.let { m.kind = MsgKind.POLL; m.text = it.optString("q"); m.extra = JSONObject(it.toString()).put("votes", JSONObject()) }
                p.optJSONObject("contact")?.let { m.kind = MsgKind.CONTACT; m.extra = it }
                p.optJSONObject("loc")?.let { m.kind = MsgKind.LOCATION; m.extra = it }
                p.optJSONObject("once")?.takeIf { group == null && it.optString("kind") in ONCE_KINDS }?.let { o ->
                    m.kind = o.optString("kind"); m.text = o.optString("text"); m.media = Media.fromJson(o.optJSONObject("media"))?.also { it.local = "" }; m.extra.put("once", true)
                }
                p.optJSONObject("todo")?.let { m.kind = MsgKind.TODO; m.text = it.optString("t"); m.extra = JSONObject(it.toString()).put("st", JSONObject()) }
                if (p.optBoolean("nofwd")) m.extra.put("nofwd", true)
                TextFormat.clean(p.optJSONArray("fmt"), m.text.length)?.let { m.extra.put("fmt", it) }
                p.optString("rq").takeIf { it.isNotBlank() && m.replyTo.isNotEmpty() }?.let { m.extra.put("rq", it.take(500)) }
                m.topic = p.optString("tp"); m.commentOf = p.optString("cmt")
                // У каналі учасник може лише коментувати: допис не від адміністратора без «коментар до» не показуємо.
                val gi = group?.let { store.group(it) }
                if (gi != null && gi.channel && !gi.isAdmin(sender) && m.commentOf.isEmpty()) return
                val ttl = p.optLong("ttl")
                if (ttl > 0) m.expireAt = maxOf(ts, System.currentTimeMillis() - 60_000) + ttl * 1000
                // 11.6: «видалити» прийшло раніше — зберегти лише позначку, повідомлення не показувати.
                if (store.get(tombKey(chatId, m.msgId)) == sender) {
                    m.deleted = true; m.text = ""; m.media = null
                    store.addMessage(m); store.put(tombKey(chatId, m.msgId), null)
                    return
                }
                if (!store.addMessage(m)) return
                touchChat(m, true)
                if (group == null) pendingReceipts.getOrPut(sender) { JSONArray() }.put(m.msgId)
                autoDownload(m)
                emit(Event.MessagesChanged(chatId)); emit(Event.ChatsChanged)
                emit(Event.Incoming(store.chat(chatId)!!, m, nameOf(sender)))
            }
            "edit" -> store.message(chatId, p.getString("target"))?.takeIf { it.sender == sender }?.let {
                it.text = p.optString("text"); it.edited = true; store.updateMessage(it); refreshChatPreview(chatId); emit(Event.MessagesChanged(chatId))
            }
            "delete" -> {
                val target = p.getString("target")
                val m = store.message(chatId, target)
                if (m == null) store.put(tombKey(chatId, target), sender)  // «видалити» прийшло раніше за саме повідомлення
                else if (m.sender == sender || (group != null && rooms.room(group)?.owner == sender)) markDeleted(m)  // 12: адміністратор кімнати видаляє будь-яке
            }
            "react" -> store.message(chatId, p.getString("target"))?.let {
                val e = p.optString("emoji")
                if (e.isEmpty()) it.reactions.remove(sender) else it.reactions.put(sender, e)
                store.updateMessage(it); emit(Event.MessagesChanged(chatId))
            }
            "receipt" -> {
                val ids = p.optJSONArray("ids") ?: JSONArray()
                val st = if (p.optString("s") == "read") MsgStatus.READ else MsgStatus.DELIVERED
                for (i in 0 until ids.length()) store.message(chatId, ids.getString(i))?.takeIf { it.outgoing && it.status < st }?.let { it.status = st; store.updateMessage(it) }
                emit(Event.MessagesChanged(chatId))
            }
            "room_key" -> if (group == null) {
                val (sid, pickle) = crypto.groupInbound(p.getString("key"))
                if (sid == p.optString("session")) {
                    store.saveInboundGroupSession(sid, sender, p.getString("group"), pickle)
                    retryPendingGroup()
                }
            }
            "ttl_set" -> {
                val g = group?.let { store.group(it) }
                if (g != null && !g.isAdmin(sender)) return // у групі автовидалення вмикає лише адміністратор
                if (group == null) ensureDirectChat(sender)
                val chat = store.chat(chatId) ?: return
                chat.ttl = p.optLong("ttl").coerceAtLeast(0); store.saveChat(chat)
                addSystemMessage(chatId, ttlLine(nameOf(sender), chat.ttl))
                emit(Event.ChatsChanged)
            }
            "once_open" -> if (group == null) store.message(chatId, p.optString("target"))?.takeIf { isOnce(it) && it.outgoing }?.let { forgetOnce(it) }
            "loc_upd" -> store.message(chatId, p.optString("target"))?.takeIf { it.kind == MsgKind.LOCATION && it.sender == sender && liveUntil(it) > 0 }?.let {
                if (p.optBoolean("stop")) it.extra.put("stopped", true)
                else {
                    val at = p.optLong("at", serverTs)
                    if (at < it.extra.optLong("upd")) return@let
                    val lat = p.optDouble("lat"); val lon = p.optDouble("lon")
                    if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return@let
                    it.extra.put("lat", lat).put("lon", lon).put("acc", p.optDouble("acc", 0.0)).put("upd", at); it.text = mapLink(lat, lon)
                }
                store.updateMessage(it); emit(Event.MessagesChanged(chatId))
            }
            "todo_mark" -> store.message(chatId, p.getString("target"))?.takeIf { it.kind == MsgKind.TODO && todoMayMark(it, sender) }?.let {
                if (applyTodoMark(it, p.optString("item"), p.optBoolean("on"), sender, p.optLong("at", serverTs))) { store.updateMessage(it); emit(Event.MessagesChanged(chatId)) }
            }
            "todo_add" -> store.message(chatId, p.getString("target"))?.takeIf { it.kind == MsgKind.TODO && todoMayAdd(it, sender) }?.let {
                if (applyTodoAdd(it, p.optString("item"), p.optString("x").trim().take(200))) { store.updateMessage(it); emit(Event.MessagesChanged(chatId)) }
            }
            "vote" -> store.message(chatId, p.getString("target"))?.takeIf { it.kind == MsgKind.POLL }?.let {
                val votes = it.extra.optJSONObject("votes") ?: JSONObject()
                val c = p.optJSONArray("c") ?: JSONArray()
                if (c.length() == 0) votes.remove(sender) else votes.put(sender, c)
                it.extra.put("votes", votes); store.updateMessage(it); emit(Event.MessagesChanged(chatId))
            }
            "avatar" -> if (group == null) {
                val media = Media.fromJson(p.optJSONObject("media"))
                val f = File(filesDir, "avatar/$sender.jpg")
                if (media == null) { f.delete(); store.put("avatar_$sender", null) }
                else try {
                    media.local = ""
                    val tmp = downloadMedia(Message(chatId = sender, msgId = "avatar-" + p.optString("id"), sender = sender, ts = serverTs, kind = MsgKind.PHOTO, media = media))
                    f.parentFile?.mkdirs(); tmp.copyTo(f, overwrite = true); tmp.delete()
                    store.put("avatar_$sender", f.absolutePath)
                } catch (x: Exception) { }
                emit(Event.ContactsChanged); emit(Event.ChatsChanged)
            }
            "bday" -> if (group == null && store.contact(sender)?.state == "friend") {
                val d = p.optInt("d"); val mo = p.optInt("m")
                store.put("bday_$sender", if (d in 1..31 && mo in 1..12) JSONObject().put("d", d).put("m", mo).put("y", p.optInt("y")).toString() else null)
                emit(Event.ContactsChanged)
            }
            "topic_new" -> if (group != null) {
                val g = store.group(group) ?: return
                // Старі групи: теми створювали ті, кому дозволено додавати учасників. Нові — окремий дозвіл.
                if (!g.isAdmin(sender) && !g.perm("m_topics", false) && !(g.membersAdd && !g.perms.has("m_topics"))) return
                saveTopic(group, p.getString("tid"), p.optString("title").take(60))
            }
            "purge" -> if (group != null) {
                val g = store.group(group) ?: return
                val target = p.optString("user")
                if (!g.adminMay(sender, "delete") || target == userId || (g.isAdmin(target) && g.role(sender) != "owner")) return
                applyPurge(group, target)
            }
            "cmt_off" -> if (group != null) {
                val g = store.group(group) ?: return
                if (!g.isAdmin(sender)) return
                store.put("cmtoff_${group}_${p.optString("target")}", if (p.optBoolean("off")) "1" else null)
                emit(Event.MessagesChanged(group))
            }
            "topic_edit" -> if (group != null) {
                val g = store.group(group) ?: return
                if (!g.isAdmin(sender)) return
                applyTopicEdit(group, p)
            }
            "call_offer", "call_answer", "call_end", "call_ringing", "call_waiting", "call_hold" -> if (group == null) handleCall(sender, kind, p, serverTs)
            "pin" -> {
                val g = group?.let { store.group(it) }
                if (g != null && !g.adminMay(sender, "pin") && !g.membersPin) return
                applyPin(chatId, p.getString("target"), p.optBoolean("on", true))
            }
            "ping" -> { /* нова сесія встановлена */ }
            "drive_done" -> onDriveDone?.invoke(p.optString("drive"))
        }
    }

    /** Що завантажувати самостійно: голосові та фото — так, документи й відео — ні (налаштування). */
    private fun autoDownload(m: Message) {
        val want = when (m.kind) {
            MsgKind.VOICE -> settingBool("auto_voice", true)
            MsgKind.PHOTO -> settingBool("auto_photo", true)
            MsgKind.FILE -> settingBool("auto_file", false)
            MsgKind.VIDEO -> settingBool("auto_video", false)
            else -> false
        }
        // Доповнення 1 до 12: межа місця на телефоні (одна на всі акаунти) — вирішує програма. Межу досягнуто — лишається кнопка «Завантажити».
        if (want && (m.media?.size ?: 0) < 30L * 1024 * 1024 && mayAutoDownload?.invoke(m) != false) try { downloadMedia(m) } catch (e: Exception) { /* кнопка «Завантажити» */ }
    }

    /** Доповнення 1 до 12: чи можна завантажити файл самостійно (межа місця). null — можна. */
    @Volatile var mayAutoDownload: ((Message) -> Boolean)? = null
    /** Доповнення 1 до 12: файл збережено на телефоні (скільки байтів) — програма рахує зайняте місце. */
    @Volatile var onMediaSaved: ((Long) -> Unit)? = null

    private fun handleSystem(e: JSONObject, ts: Long) {
        when (e.optString("kind")) {
            "security" -> emit(Event.Security(e.optString("what")))
            "owner_notice" -> emit(Event.OwnerNotice(e.optString("what"), e.optString("provider"), e.optInt("gb"), e.optInt("quota")))
            "friend" -> {
                val user = e.getString("user")
                val c = store.contact(user) ?: Contact(user, e.optString("name"), "friend")
                c.state = "friend"; c.name = e.optString("name", c.name)
                store.saveContact(c)
                try { fetchProfile(user) } catch (x: IOException) { }
                ensureDirectChat(user)
                try { sendMyPhotoTo(user) } catch (x: Exception) { }
                try { sendBirthdayTo(user) } catch (x: Exception) { }
                emit(Event.ContactsChanged)
                emit(Event.FriendAdded(user, c.name, e.optString("via")))
            }
            "friend_request" -> {
                val user = e.getString("user")
                val c = store.contact(user) ?: Contact(user, e.optString("name"), "incoming")
                c.state = "incoming"; store.saveContact(c)
                emit(Event.ContactsChanged); emit(Event.FriendRequest(user, c.name))
            }
            "unfriend" -> store.contact(e.getString("user"))?.let { it.state = "none"; store.saveContact(it); emit(Event.ContactsChanged) }
            "deleted" -> store.contact(e.getString("user"))?.let {
                it.state = "deleted"; store.saveContact(it)
                addSystemMessage(it.id, w("deleted_account", "name" to it.name), ts)
                emit(Event.ContactsChanged)
            }
            "keys_changed" -> try { fetchProfile(e.getString("user")); emit(Event.ContactsChanged) } catch (x: IOException) { }
            "group" -> onGroupInfo(e.getString("group"), e.optJSONObject("info"), e, ts)
            else -> if (e.optString("kind").startsWith("room_")) rooms.onSystem(e)
        }
    }

    // ---------------------------------------------------------------- групи (Megolm)

    fun createGroup(name: String, members: List<String>, channel: Boolean = false): GroupInfo {
        val r = api.post("/v1/groups", JSONObject().put("name", name).put("members", JSONArray(members)).put("channel", channel))
        return onGroupInfo(r.getString("group"), r.getJSONObject("info"), null)
    }

    fun refreshGroup(id: String): GroupInfo? = try {
        onGroupInfo(id, api.get("/v1/groups/$id").getJSONObject("info"), null)
    } catch (e: ApiException) {
        if (e.code == "not_member") store.group(id)?.also { it.left = true; store.saveGroup(it) } else null
    }

    private fun onGroupInfo(id: String, info: JSONObject?, event: JSONObject?, ts: Long = System.currentTimeMillis()): GroupInfo {
        val old = store.group(id)
        // Склад до змін — до fromServer, бо fromServer оновлює той самий об'єкт.
        val before = old?.members?.map { it.id }?.toSet() ?: emptySet()
        val wasLeft = old?.left == true
        val g = if (info != null) GroupInfo.fromServer(info, old) else old ?: GroupInfo(id, "")
        val amMember = g.members.any { it.id == userId }
        val after = g.members.map { it.id }.toSet()
        // Хтось вийшов: наш ключ більше не годиться, буде новий.
        if (old != null && (before - after).isNotEmpty()) { g.outPickle = ""; g.outSession = ""; g.outMembers = "" }
        g.left = !amMember
        store.saveGroup(g)
        // 5.3: хтось новий у каналі — надіслати йому ключі до старих дописів; я сам щойно приєднався — забрати дописи.
        if (old != null && g.channel && amMember) {
            val added = after - before
            if (added.isNotEmpty()) try { shareChannelHistory(g, added) } catch (e: Exception) { }
        }
        if (g.channel && amMember && (old == null || wasLeft)) try { fetchPosts(id) } catch (e: Exception) { }
        val chat = store.chat(id) ?: Chat(id, ChatKind.GROUP, g.name)
        chat.title = g.name
        store.saveChat(chat)
        if (event != null) describeGroupEvent(g, event)?.let { addSystemMessage(id, it, ts) }
        emit(Event.GroupChanged(id)); emit(Event.ChatsChanged)
        return g
    }

    private fun describeGroupEvent(g: GroupInfo, e: JSONObject): String? {
        val by = e.optString("by")
        val me = by == userId
        val byName = nameOf(by)
        val user = e.optString("user")
        val toMe = user == userId
        val userName = nameOf(user)
        // Речення — у таблицях мов (words/): «_me» — зробив я, «_you» — зробили зі мною.
        fun ev(key: String) = w(if (me) "${key}_me" else key, "by" to byName, "user" to userName, "group" to g.name)
        fun evTo(key: String) = if (toMe) w("${key}_you", "by" to byName) else ev(key)
        return when (e.optString("event")) {
            "created" -> ev("grp_created")
            "added" -> {
                val users = e.optJSONArray("users") ?: JSONArray()
                val names = (0 until users.length()).map { if (users.getString(it) == userId) w("you_obj") else nameOf(users.getString(it)) }
                w(if (me) "grp_added_me" else "grp_added", "by" to byName, "users" to names.joinToString(", "))
            }
            "joined" -> w("grp_joined", "user" to userName)
            "left" -> if (toMe) w("grp_left_me") else w("grp_left", "user" to userName)
            "removed" -> evTo("grp_removed")
            "role" -> if (e.optString("role") == "admin") (if (toMe) w("grp_admin_you") else w("grp_admin", "user" to userName))
                else (if (toMe) w("grp_not_admin_you") else w("grp_not_admin", "user" to userName))
            "updated" -> ev("grp_updated")
            "request" -> w("grp_request", "user" to userName)
            "approved" -> if (toMe) w("grp_approved_you") else ev("grp_approved")
            "banned" -> evTo("grp_banned")
            "unbanned" -> null
            else -> null
        }
    }

    /** Шифрує для групи. Новим учасникам спершу надсилає ключ через Olm. */
    private fun queueGroup(g0: GroupInfo, msgId: String, payload: JSONObject) {
        synchronized(lock) {
            val g = store.group(g0.id) ?: g0
            if (g.left) throw IOException("left_group")
            val current = g.members.map { it.id }.toSet()
            // Хтось вийшов або його видалили: новий ключ, щоб він не міг читати далі.
            val someoneLeft = g.outMembers.split(",").any { it.isNotEmpty() && it !in current }
            if (g.outPickle.isEmpty() || g.outCount > 500 || someoneLeft) {
                val n = crypto.groupNew()
                g.outPickle = n.pickle; g.outSession = n.sessionId; g.outMembers = ""; g.outCount = 0
                store.saveInboundGroupSession(n.sessionId, userId, g.id, crypto.groupInbound(n.sessionKey).second)
                // 5.3: у каналі ключ від початку кожної сесії зберігаємо, щоб нові підписники могли прочитати старі дописи.
                if (g.channel) {
                    val h = store.get("hist_${g.id}")?.let { JSONArray(it) } ?: JSONArray()
                    h.put(JSONArray().put(n.sessionId).put(n.sessionKey))
                    while (h.length() > 100) h.remove(0)
                    store.put("hist_${g.id}", h.toString())
                }
            }
            val sent = g.outMembers.split(",").filter { it.isNotEmpty() }.toMutableSet()
            val currentKey = crypto.groupKey(g.outPickle)
            for (m in g.members) {
                if (m.id == userId || m.id in sent) continue
                try {
                    // У каналі новий підписник отримує ключ від початку сесії (5.3), інакше — з поточного місця.
                    val hk = if (g.channel && g.perm("history")) historyKey(g.id, g.outSession) else null
                    queueDirectGroupKey(m.id, g.id, g.outSession, hk ?: currentKey)
                    sent.add(m.id)
                } catch (e: Exception) { /* цей учасник отримає ключ наступного разу */ }
            }
            val (pickle, body, _) = crypto.groupEncrypt(g.outPickle, payload.put("g", g.id).toString())
            g.outPickle = pickle; g.outCount++; g.outMembers = sent.joinToString(",")
            store.saveGroup(g)
            store.addOutgoing("", msgId, JSONObject().put("body", JSONObject().put("s", g.outSession).put("b", body).toString())
                .put("comment", payload.optString("cmt").isNotEmpty()).toString(), g.id)
        }
    }

    private fun historyKey(group: String, session: String): String? {
        val h = store.get("hist_$group")?.let { JSONArray(it) } ?: return null
        for (i in 0 until h.length()) h.getJSONArray(i).let { if (it.getString(0) == session) return it.getString(1) }
        return null
    }

    /** 5.3: новим підписникам каналу — ключі до старих дописів (надсилає адміністратор, у якого вони є). */
    private fun shareChannelHistory(g: GroupInfo, newMembers: Collection<String>) {
        if (!g.channel || !g.isAdmin(userId) || !g.perm("history")) return
        val h = store.get("hist_${g.id}")?.let { JSONArray(it) } ?: return
        for (member in newMembers) {
            if (member == userId) continue
            for (i in 0 until h.length()) {
                val e = h.getJSONArray(i)
                try { queueDirectGroupKey(member, g.id, e.getString(0), e.getString(1)) } catch (x: Exception) { }
            }
        }
        try { flushOutbox() } catch (x: Exception) { }
    }

    private fun queueDirectGroupKey(member: String, group: String, session: String, key: String) {
        val p = basePayload("room_key", newMsgId(), System.currentTimeMillis()).put("group", group).put("session", session).put("key", key)
        val enc = encryptFor(member, p.toString())
        store.addOutgoing(member, p.getString("id"), JSONObject().put("type", enc.type).put("body", enc.body).toString(), group)
    }

    private fun savePendingGroup(raw: JSONObject) {
        val arr = store.get("pending_group")?.let { JSONArray(it) } ?: JSONArray()
        if (arr.length() < 500) arr.put(raw)
        store.put("pending_group", arr.toString())
    }

    private fun retryPendingGroup() {
        val arr = store.get("pending_group")?.let { JSONArray(it) } ?: return
        store.put("pending_group", null)
        for (i in 0 until arr.length()) try { processIncoming(arr.getJSONObject(i)) } catch (e: Exception) { }
    }

    fun groupAdd(id: String, users: List<String>) = onGroupInfo(id, api.post("/v1/groups/$id/add", JSONObject().put("users", JSONArray(users))).getJSONObject("info"), null)
    fun groupRemove(id: String, user: String) = onGroupInfo(id, api.post("/v1/groups/$id/remove", JSONObject().put("user", user)).getJSONObject("info"), null)
    fun groupLeave(id: String) { api.post("/v1/groups/$id/remove", JSONObject().put("user", userId)); store.group(id)?.let { it.left = true; store.saveGroup(it) }; emit(Event.GroupChanged(id)) }
    fun groupSetRole(id: String, user: String, admin: Boolean) = onGroupInfo(id, api.post("/v1/groups/$id/role", JSONObject().put("user", user).put("role", if (admin) "admin" else "member")).getJSONObject("info"), null)
    // ---------------------------------------------------------------- права й порядок у групі (Є)

    fun groupRequests(id: String): List<JSONObject> = api.get("/v1/groups/$id/requests").getJSONArray("requests").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    fun groupAnswer(id: String, user: String, ok: Boolean) = onGroupInfo(id, api.post("/v1/groups/$id/answer", JSONObject().put("user", user).put("ok", ok)).getJSONObject("info"), null)
    /** Заборона (6.5): hours = 0 — назавжди, інакше на стільки годин. */
    /** 6.2: права адміністратора (власник) і обмеження учасника. false — заборонено. */
    fun groupSetRights(id: String, user: String, rights: JSONObject) = onGroupInfo(id, api.post("/v1/groups/$id/rights", JSONObject().put("user", user).put("rights", rights)).getJSONObject("info"), null)
    fun groupSetMemberPerms(id: String, user: String, perms: JSONObject) = onGroupInfo(id, api.post("/v1/groups/$id/mperms", JSONObject().put("user", user).put("perms", perms)).getJSONObject("info"), null)
    fun groupBan(id: String, user: String, on: Boolean, hours: Int = 0) = onGroupInfo(id, api.post("/v1/groups/$id/ban", JSONObject().put("user", user).put("on", on).put("hours", hours)).getJSONObject("info"), null)

    /** 6.5: видалити в усіх усі повідомлення учасника в групі (лише адміністратор). */
    fun purgeMember(groupId: String, user: String) {
        val g = store.group(groupId) ?: throw IllegalStateException("no_group")
        if (!g.adminMay(userId, "delete") || g.isAdmin(user) && g.role(userId) != "owner") throw IllegalStateException("not_admin")
        applyPurge(groupId, user)
        sendToChat(groupId, basePayload("purge", newMsgId(), System.currentTimeMillis()).put("user", user))
    }

    private fun applyPurge(groupId: String, user: String) {
        for (msg in messages(groupId).filter { it.sender == user && !it.outgoing }) store.deleteMessage(msg)
        refreshChatPreview(groupId)
        emit(Event.MessagesChanged(groupId)); emit(Event.ChatsChanged)
    }

    /** 6.3: кілька посилань-запрошень з назвою, строком і кількістю входів. Код лишається лише на цьому телефоні. */
    fun groupAddLink(id: String, name: String, days: Int, max: Int): String {
        val code = Crypto.b64url(Crypto.random(18))
        val hash = Crypto.b64url(Crypto.sha256(code.toByteArray()))
        api.post("/v1/groups/$id/links", JSONObject().put("hash", hash).put("name", name).put("days", days).put("max", max))
        store.put("linkcode_$hash", code)
        return "${inviteBase.trimEnd('/')}/g#$code"
    }
    fun groupLinks(id: String): List<JSONObject> = api.get("/v1/groups/$id/links").getJSONArray("links").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    fun groupLinkUrl(hash: String): String? = store.get("linkcode_$hash")?.let { "${inviteBase.trimEnd('/')}/g#$it" }
    fun groupRemoveLink(id: String, hash: String) { api.post("/v1/groups/$id/unlink", JSONObject().put("hash", hash)); store.put("linkcode_$hash", null) }

    /** 5.1: перегляди дописів каналу. */
    fun markPostsSeen(id: String, posts: List<String>) { if (posts.isNotEmpty()) try { api.post("/v1/groups/$id/seen", JSONObject().put("posts", JSONArray(posts))) } catch (e: Exception) { } }
    fun viewCounts(id: String, posts: List<String>): Map<String, Int> = try {
        val o = api.post("/v1/groups/$id/views", JSONObject().put("posts", JSONArray(posts))).getJSONObject("views")
        o.keys().asSequence().associateWith { o.getInt(it) }
    } catch (e: Exception) { emptyMap() }

    /** 6.4: де мене згадали (@ім'я) або відповіли на моє повідомлення — по всіх групах, найновіші спершу. */
    fun mentionsOfMe(groupId: String? = null): List<Message> {
        val groups = if (groupId != null) listOf(groupId) else store.groups().map { it.id }
        return groups.flatMap { gid -> messages(gid).filter { m -> !m.outgoing && !m.deleted && (mentionsMe(m.text) || (m.replyTo.isNotEmpty() && store.message(gid, m.replyTo)?.outgoing == true)) } }
            .sortedByDescending { it.ts }
    }
    fun groupBans(id: String): List<JSONObject> = api.get("/v1/groups/$id/bans").getJSONArray("bans").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    fun groupLog(id: String): List<JSONObject> = api.get("/v1/groups/$id/log").getJSONArray("log").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** Повільний режим: скільки секунд ще чекати, перш ніж писати (0 — можна). Адміністраторів не стосується. */
    fun slowWait(chatId: String): Int {
        val g = store.group(chatId) ?: return 0
        if (g.slow <= 0 || g.isAdmin(userId)) return 0
        val last = store.messages(chatId, 50).lastOrNull { it.outgoing && it.kind != MsgKind.SYSTEM }?.ts ?: return 0
        val left = g.slow * 1000L - (System.currentTimeMillis() - last)
        return if (left > 0) ((left + 999) / 1000).toInt() else 0
    }

    /** Чи згадано мене в тексті (@ім'я або @нікнейм). Згадка приходить зі звуком, навіть коли звук групи вимкнено. */
    fun mentionsMe(text: String): Boolean {
        val t = text.lowercase()
        val names = listOf(myName, handle).map { it.trim().lowercase() }.filter { it.length >= 2 }
        return names.any { n -> Regex("(^|\\s)@" + Regex.escape(n) + "(\\b|$)").containsMatchIn(t) || t.contains("@" + n.replace(" ", "")) }
    }

    fun groupUpdate(id: String, p: JSONObject) = onGroupInfo(id, api.post("/v1/groups/$id/update", p).getJSONObject("info"), null)

    /** Посилання-запрошення в групу. Багаторазове, поки адміністратор його не скасує. */
    fun groupInvite(id: String): String {
        val code = Crypto.b64url(Crypto.random(18))
        val hash = Crypto.b64url(Crypto.sha256(code.toByteArray()))
        api.post("/v1/invites", JSONObject().put("hash", hash).put("kind", "group").put("group", id))
        store.group(id)?.let { it.inviteCode = code; store.saveGroup(it) }
        return "${inviteBase.trimEnd('/')}/g#$code"
    }

    fun groupUninvite(id: String) { api.post("/v1/groups/$id/uninvite", JSONObject()); store.group(id)?.let { it.inviteCode = ""; store.saveGroup(it) } }

    // ---------------------------------------------------------------- видалення акаунта

    /** Зб. 11: з двофакторним входом — пароль і друге підтвердження (квиток Google або код із пошти). */
    fun deleteAccount(password: String? = null, ticket: String? = null, code: String? = null) {
        val groups = JSONArray(); store.groups().filter { !it.left }.forEach { groups.put(it.id) }
        val b = JSONObject().put("groups", groups)
        if (password != null) b.put("verifier", Crypto.loginVerifier(userId, password))
        if (ticket != null) b.put("ticket", ticket); if (code != null) b.put("code", code)
        api.delete("/v1/me", b)
        wipeLocal()
    }

    fun wipeLocal() {
        store.wipe()
        filesDir.deleteRecursively()
        filesDir.mkdirs()
        api.token = null
    }

    // ---------------------------------------------------------------- зв'язок у реальному часі

    private var socket: okhttp3.WebSocket? = null
    @Volatile private var wantSocket = false

    private val reconnector = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lastivka-reconnect").apply { isDaemon = true } }
    private var reconnectTask: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var backoffSec = 2L
    @Volatile private var lastWake: (() -> Unit)? = null

    /**
     * Зв'язок у реальному часі. Після обриву сам підключається знову з паузами 2, 4, 8 … до 60 секунд
     * (зб. 10, розділ 1). Після кожного підключення — onWake(), тобто забрати все, що прийшло, поки зв'язку не було.
     */
    @Synchronized fun connect(onWake: () -> Unit) {
        wantSocket = true
        lastWake = onWake
        if (socket != null || !isRegistered || replaced) return
        reconnectTask?.cancel(false); reconnectTask = null
        lateinit var me: okhttp3.WebSocket
        me = api.openSocket({ e ->
            when (e.optString("t")) {
                "new" -> onWake()
                "login_alert" -> emit(Event.LoginAlert(e.optString("name"), e.optString("device_id")))
                "typing" -> try { onTyping(e) } catch (x: Exception) { }
            }
            if (!online) { online = true; emit(Event.Connection) }
        }, {
            synchronized(this) { if (socket === me) socket = null }
            if (online) { online = false; emit(Event.Connection) }
            scheduleReconnect()
        }, {
            backoffSec = 2
            if (!online) { online = true; emit(Event.Connection) }
            try { onWake() } catch (e: Exception) { }
        })
        socket = me
    }

    @Synchronized private fun scheduleReconnect() {
        if (!wantSocket || socket != null || reconnectTask != null) return
        val wait = backoffSec
        backoffSec = minOf(60L, backoffSec * 2)
        reconnectTask = reconnector.schedule({
            synchronized(this) { reconnectTask = null }
            lastWake?.let { if (wantSocket) connect(it) }
        }, wait, java.util.concurrent.TimeUnit.SECONDS)
    }

    // ---------------------------------------------------------------- зб. 10, пункт 13В: «друкує»

    private val typingSent = HashMap<String, Pair<String, Long>>()

    /**
     * Знак «друкує» (state t), «записує голосове» (v) або «перестав» (порожньо). Іде лише через відкрите з'єднання,
     * зашифрований так само, як повідомлення, на сервері не зберігається, не частіше ніж раз на 4 секунди.
     */
    fun sendTyping(chatId: String, state: String) {
        val ws = socket ?: return
        if (!settingBool("show_typing", true) || chatId == ChatKind.SAVED_ID) return
        val now = System.currentTimeMillis()
        synchronized(typingSent) {
            val last = typingSent[chatId]
            if (state.isEmpty() && (last == null || last.first.isEmpty())) return
            // «Перестав» одразу після знака: сервер пропускає не частіше ніж раз на секунду — трохи почекати.
            if (state.isEmpty() && last != null && now - last.second < 1100) {
                reconnector.schedule({ try { sendTyping(chatId, "") } catch (e: Exception) { } }, 1100 - (now - last.second), java.util.concurrent.TimeUnit.MILLISECONDS)
                return
            }
            if (state.isNotEmpty() && last != null && last.first == state && now - last.second < 4000) return
            typingSent[chatId] = state to now
        }
        val payload = JSONObject().put("k", "typing").put("s", state).put("ts", now).toString()
        synchronized(lock) {
            val g = store.group(chatId)
            val msg = if (g != null) {
                if (g.left || g.outPickle.isEmpty()) return
                val (pickle, body, _) = crypto.groupEncrypt(g.outPickle, payload)
                g.outPickle = pickle; store.saveGroup(g)
                JSONObject().put("t", "typing").put("group", chatId).put("type", 10).put("body", JSONObject().put("s", g.outSession).put("b", body).toString())
            } else {
                if (store.sessions(chatId).isEmpty()) return   // без готової сесії знак не шлемо (не будемо тягнути ключі заради нього)
                val enc = encryptFor(chatId, payload)
                JSONObject().put("t", "typing").put("to", chatId).put("type", enc.type).put("body", enc.body)
            }
            ws.send(msg.toString())
        }
    }

    private fun onTyping(e: JSONObject) {
        val from = e.optString("from"); val group = e.optString("group")
        if (from.isEmpty() || from == userId) return
        val p = synchronized(lock) {
            if (group.isNotEmpty()) {
                val outer = JSONObject(e.getString("body"))
                val igs = store.inboundGroupSession(outer.getString("s")) ?: return
                if (igs.first != from) return
                JSONObject(crypto.groupDecrypt(igs.second, outer.getString("b")).plaintext)
            } else {
                if (store.contact(from)?.state != "friend") return
                JSONObject(decryptOlm(from, e.optInt("type"), e.getString("body")))
            }
        }
        if (p.optString("k") != "typing") return
        if (Math.abs(System.currentTimeMillis() - p.optLong("ts")) > 60_000) return   // застарілий
        emit(Event.Typing(if (group.isNotEmpty()) group else from, from, p.optString("s")))
    }

    /** Лише для перевірок: обрив зв'язку, наче зник інтернет. */
    fun dropSocketForTest() { socket?.cancel() }

    /** З'явився інтернет або змінилася мережа: підключитися одразу, не чекаючи паузи. */
    @Synchronized fun reconnectNow() {
        if (!wantSocket) return
        val old = socket
        // Після зміни мережі старе з'єднання часто «висить»: закриваємо і відкриваємо нове.
        if (old != null) { socket = null; try { old.cancel() } catch (e: Exception) { } }
        reconnectTask?.cancel(false); reconnectTask = null
        backoffSec = 2
        lastWake?.let { connect(it) }
    }

    @Synchronized fun disconnect() {
        wantSocket = false
        reconnectTask?.cancel(false); reconnectTask = null
        socket?.close(1000, "bye")
        socket = null
        online = false
    }

    val socketWanted: Boolean get() = wantSocket
    val socketOpen: Boolean get() = socket != null
}

/** 12 (ніч), розділ 22.2. */
const val TODO_MAX = 50
/** 12 (ніч), розділ 22.3. */
val ONCE_KINDS = setOf(MsgKind.PHOTO, MsgKind.VIDEO, MsgKind.VOICE)
data class TodoItem(val id: String, val text: String, val done: Boolean, val by: String)

/** 12 (ніч), розділ 22.6: слова з # у тексті. */
object Hashtags {
    private val re = Regex("(?<![\\p{L}\\p{N}_#])#([\\p{L}\\p{N}_]{1,60})")
    fun find(text: String): List<String> = re.findAll(text).map { "#" + it.groupValues[1] }.distinct().toList()
}

/**
 * 12 (ніч), розділ 22.7: оформлення тексту. Частини [початок, кінець, вид]: b — жирний, i — курсив, s — закреслений, h — схований.
 * Схований текст диктор не читає одразу: замість нього «схований текст».
 */
object TextFormat {
    val KINDS = listOf("b", "i", "s", "h")

    fun clean(fmt: JSONArray?, len: Int): JSONArray? {
        if (fmt == null || fmt.length() == 0) return null
        val out = JSONArray()
        for (i in 0 until minOf(fmt.length(), 200)) {
            val a = fmt.optJSONArray(i) ?: continue
            val st = a.optInt(0, -1); val en = a.optInt(1, -1); val k = a.optString(2)
            if (st < 0 || en > len || st >= en || k !in KINDS) continue
            out.put(JSONArray().put(st).put(en).put(k))
        }
        return out.takeIf { it.length() > 0 }
    }

    fun parts(fmt: JSONArray?): List<Triple<Int, Int, String>> =
        if (fmt == null) emptyList() else (0 until fmt.length()).mapNotNull { fmt.optJSONArray(it)?.let { a -> Triple(a.optInt(0), a.optInt(1), a.optString(2)) } }

    /** Текст для диктора: кожен схований шматок — одним словом-заміною. */
    fun readable(text: String, fmt: JSONArray?, hiddenWord: String): String {
        val hidden = parts(fmt).filter { it.third == "h" }.sortedBy { it.first }
        if (hidden.isEmpty()) return text
        val sb = StringBuilder(); var pos = 0
        for ((st, en) in hidden.map { it.first to it.second }) {
            if (en <= pos) continue
            val s0 = maxOf(st, pos)
            sb.append(text, pos, s0).append(hiddenWord); pos = en
        }
        sb.append(text.substring(minOf(pos, text.length)))
        return sb.toString()
    }

    fun hasHidden(fmt: JSONArray?) = parts(fmt).any { it.third == "h" }

    /** Речення для «Відповісти на уривок»: вибирати зручно з диктором, а не протягуванням. */
    fun sentences(text: String): List<String> {
        val it = java.text.BreakIterator.getSentenceInstance(); it.setText(text)
        val out = ArrayList<String>(); var st = it.first(); var en = it.next()
        while (en != java.text.BreakIterator.DONE) { text.substring(st, en).trim().takeIf { s -> s.isNotEmpty() }?.let(out::add); st = en; en = it.next() }
        return out
    }
}

/** 12 (ніч), 22.9: відстань між двома точками, метри (формула гаверсинусів). */
object Geo {
    fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }
}
