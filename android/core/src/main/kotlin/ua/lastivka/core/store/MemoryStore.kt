package ua.lastivka.core.store

import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.Message

/** Сховище в пам'яті для тестів. Дані копіюються через JSON, як у справжній базі. */
class MemoryStore : Store {
    private val kv = HashMap<String, String>()
    private val contacts = LinkedHashMap<String, String>()
    private val chats = LinkedHashMap<String, String>()
    private val messages = ArrayList<Pair<Long, String>>()
    private val sessions = ArrayList<OlmSession>()
    private val groups = LinkedHashMap<String, String>()
    private val igs = HashMap<String, Triple<String, String, String>>()
    private val outbox = ArrayList<Outgoing>()
    private var nextId = 1L

    @Synchronized override fun get(key: String) = kv[key]
    @Synchronized override fun put(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }

    @Synchronized override fun contacts() = contacts.values.map { Contact.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun contact(id: String) = contacts[id]?.let { Contact.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun saveContact(c: Contact) { contacts[c.id] = c.toJson().toString() }
    @Synchronized override fun removeContact(id: String) { contacts.remove(id) }

    @Synchronized override fun chats() = chats.values.map { Chat.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun chat(id: String) = chats[id]?.let { Chat.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun saveChat(c: Chat) { chats[c.id] = c.toJson().toString() }
    @Synchronized override fun removeChat(id: String) { chats.remove(id) }

    private fun parse(p: Pair<Long, String>) = Message.fromJson(p.first, org.json.JSONObject(p.second))

    @Synchronized override fun messages(chatId: String, limit: Int) =
        messages.map { parse(it) }.filter { it.chatId == chatId }.sortedWith(compareBy({ it.ts }, { it.localId })).takeLast(limit)

    @Synchronized override fun message(chatId: String, msgId: String) = messages.map { parse(it) }.firstOrNull { it.chatId == chatId && it.msgId == msgId }
    @Synchronized override fun findMessage(msgId: String) = messages.map { parse(it) }.firstOrNull { it.msgId == msgId }

    @Synchronized override fun addMessage(m: Message): Boolean {
        if (messages.any { parse(it).let { x -> x.msgId == m.msgId && x.sender == m.sender && x.chatId == m.chatId } }) return false
        m.localId = nextId++
        messages.add(m.localId to m.toJson().toString())
        return true
    }

    @Synchronized override fun updateMessage(m: Message) {
        val i = messages.indexOfFirst { it.first == m.localId }
        if (i >= 0) messages[i] = m.localId to m.toJson().toString()
    }

    @Synchronized override fun deleteMessage(m: Message) { messages.removeAll { it.first == m.localId } }
    @Synchronized override fun clearChat(chatId: String) { messages.removeAll { parse(it).chatId == chatId } }
    @Synchronized override fun allMessages() = messages.map { parse(it) }

    @Synchronized override fun sessions(peer: String) = sessions.filter { it.peer == peer }.map { it.copy() }.sortedByDescending { it.lastUsed }
    @Synchronized override fun saveSession(s: OlmSession) {
        sessions.removeAll { it.peer == s.peer && it.sessionId == s.sessionId }
        sessions.add(s.copy())
    }

    @Synchronized override fun dropSessions(peer: String) { sessions.removeAll { it.peer == peer } }
    @Synchronized override fun allSessions() = sessions.map { it.copy() }

    @Synchronized override fun groups() = groups.values.map { GroupInfo.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun group(id: String) = groups[id]?.let { GroupInfo.fromJson(org.json.JSONObject(it)) }
    @Synchronized override fun saveGroup(g: GroupInfo) { groups[g.id] = g.toJson().toString() }
    @Synchronized override fun removeGroup(id: String) { groups.remove(id) }
    @Synchronized override fun inboundGroupSession(sessionId: String) = igs[sessionId]?.let { it.first to it.third }
    @Synchronized override fun saveInboundGroupSession(sessionId: String, sender: String, group: String, pickle: String) { igs[sessionId] = Triple(sender, group, pickle) }

    @Synchronized override fun allInboundGroupSessions() = igs.map { (k, v) -> listOf(k, v.first, v.second, v.third) }

    @Synchronized override fun outbox() = outbox.map { it.copy() }
    @Synchronized override fun addOutgoing(to: String, msgId: String, payload: String, group: String): Long {
        val id = nextId++
        outbox.add(Outgoing(id, to, msgId, payload, 0, group))
        return id
    }
    @Synchronized override fun removeOutgoing(id: Long) { outbox.removeAll { it.id == id } }
    @Synchronized override fun updateOutgoing(o: Outgoing) {
        val i = outbox.indexOfFirst { it.id == o.id }
        if (i >= 0) outbox[i] = o.copy()
    }

    @Synchronized override fun <T> transaction(block: () -> T): T = block()

    @Synchronized override fun wipe() {
        kv.clear(); contacts.clear(); chats.clear(); messages.clear(); sessions.clear(); groups.clear(); igs.clear(); outbox.clear()
    }
}
