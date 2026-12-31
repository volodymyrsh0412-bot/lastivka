package ua.lastivka.core.store

import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.Message

/** Сесія Olm з одним другом. */
data class OlmSession(val peer: String, val sessionId: String, var pickle: String, var lastUsed: Long)

/** Повідомлення, яке ще не дійшло до сервера (уже зашифроване, тож повтор не дублюється). */
data class Outgoing(val id: Long, val to: String, val msgId: String, val payload: String, var tries: Int, val group: String = "")

/**
 * Де програма тримає свої дані. На телефоні — база SQLite, зашифрована ключем з Android Keystore.
 * Для тестів — у пам'яті.
 */
interface Store {
    fun get(key: String): String?
    fun put(key: String, value: String?)

    fun contacts(): List<Contact>
    fun contact(id: String): Contact?
    fun saveContact(c: Contact)
    fun removeContact(id: String)

    fun chats(): List<Chat>
    fun chat(id: String): Chat?
    fun saveChat(c: Chat)
    fun removeChat(id: String)

    /** Повідомлення чату від старих до нових. */
    fun messages(chatId: String, limit: Int = 500): List<Message>
    fun message(chatId: String, msgId: String): Message?
    fun findMessage(msgId: String): Message?
    /** Повертає false, якщо повідомлення з таким msgId від цього відправника вже є. */
    fun addMessage(m: Message): Boolean
    fun updateMessage(m: Message)
    fun deleteMessage(m: Message)
    fun clearChat(chatId: String)
    fun allMessages(): List<Message>

    fun sessions(peer: String): List<OlmSession>
    fun saveSession(s: OlmSession)
    fun dropSessions(peer: String)
    fun allSessions(): List<OlmSession>

    fun groups(): List<GroupInfo>
    fun group(id: String): GroupInfo?
    fun saveGroup(g: GroupInfo)
    fun removeGroup(id: String)
    fun inboundGroupSession(sessionId: String): Pair<String, String>?  // (sender, pickle)
    fun saveInboundGroupSession(sessionId: String, sender: String, group: String, pickle: String)
    /** Усі вхідні ключі груп: [session, sender, group, pickle]. Для копії. */
    fun allInboundGroupSessions(): List<List<String>>

    fun outbox(): List<Outgoing>
    fun addOutgoing(to: String, msgId: String, payload: String, group: String = ""): Long
    fun removeOutgoing(id: Long)
    fun updateOutgoing(o: Outgoing)

    /** Усе в одній транзакції: або все збереглося, або нічого. */
    fun <T> transaction(block: () -> T): T

    /** Стерти все (видалення акаунта). */
    fun wipe()
}
