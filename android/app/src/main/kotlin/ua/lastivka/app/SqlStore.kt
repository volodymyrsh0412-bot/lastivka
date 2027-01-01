package ua.lastivka.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.Message
import ua.lastivka.core.store.OlmSession
import ua.lastivka.core.store.Outgoing
import ua.lastivka.core.store.Store
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * База на телефоні. Листування, друзі й ключі лежать зашифровані (AES-256-GCM),
 * ключ бази зберігається через Android Keystore. Інші програми цієї бази не бачать.
 */
class SqlStore(ctx: Context, private val key: ByteArray, dbName: String = "lastivka.db") : Store {
    private val helper = object : SQLiteOpenHelper(ctx, dbName, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v BLOB)")
            db.execSQL("CREATE TABLE contacts (id TEXT PRIMARY KEY, data BLOB)")
            db.execSQL("CREATE TABLE chats (id TEXT PRIMARY KEY, data BLOB)")
            db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, chat TEXT, mid TEXT, sender TEXT, ts INTEGER, data BLOB, UNIQUE(chat, mid, sender))")
            db.execSQL("CREATE INDEX msg_chat ON messages (chat, ts)")
            db.execSQL("CREATE INDEX msg_mid ON messages (mid)")
            db.execSQL("CREATE TABLE sessions (peer TEXT, sid TEXT, pickle TEXT, last INTEGER, PRIMARY KEY (peer, sid))")
            db.execSQL("CREATE TABLE groups (id TEXT PRIMARY KEY, data BLOB)")
            db.execSQL("CREATE TABLE igs (sid TEXT PRIMARY KEY, sender TEXT, grp TEXT, pickle TEXT)")
            db.execSQL("CREATE TABLE outbox (id INTEGER PRIMARY KEY AUTOINCREMENT, to_user TEXT, mid TEXT, payload TEXT, tries INTEGER, grp TEXT)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}
    }
    private val db: SQLiteDatabase get() = helper.writableDatabase
    private val rnd = SecureRandom()
    private val spec = SecretKeySpec(key, "AES")

    private fun enc(s: String): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(128, iv))
        return iv + c.doFinal(s.toByteArray())
    }

    private fun dec(b: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private inline fun <T> query(sql: String, args: Array<String>, row: (android.database.Cursor) -> T): List<T> {
        val out = ArrayList<T>()
        db.rawQuery(sql, args).use { c -> while (c.moveToNext()) out.add(row(c)) }
        return out
    }

    override fun get(key: String): String? = query("SELECT v FROM kv WHERE k = ?", arrayOf(key)) { dec(it.getBlob(0)) }.firstOrNull()
    override fun put(key: String, value: String?) {
        if (value == null) db.delete("kv", "k = ?", arrayOf(key))
        else db.insertWithOnConflict("kv", null, ContentValues().apply { put("k", key); put("v", enc(value)) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun contacts() = query("SELECT data FROM contacts", arrayOf()) { Contact.fromJson(JSONObject(dec(it.getBlob(0)))) }
    override fun contact(id: String) = query("SELECT data FROM contacts WHERE id = ?", arrayOf(id)) { Contact.fromJson(JSONObject(dec(it.getBlob(0)))) }.firstOrNull()
    override fun saveContact(c: Contact) { db.insertWithOnConflict("contacts", null, ContentValues().apply { put("id", c.id); put("data", enc(c.toJson().toString())) }, SQLiteDatabase.CONFLICT_REPLACE) }
    override fun removeContact(id: String) { db.delete("contacts", "id = ?", arrayOf(id)) }

    override fun chats() = query("SELECT data FROM chats", arrayOf()) { Chat.fromJson(JSONObject(dec(it.getBlob(0)))) }
    override fun chat(id: String) = query("SELECT data FROM chats WHERE id = ?", arrayOf(id)) { Chat.fromJson(JSONObject(dec(it.getBlob(0)))) }.firstOrNull()
    override fun saveChat(c: Chat) { db.insertWithOnConflict("chats", null, ContentValues().apply { put("id", c.id); put("data", enc(c.toJson().toString())) }, SQLiteDatabase.CONFLICT_REPLACE) }
    override fun removeChat(id: String) { db.delete("chats", "id = ?", arrayOf(id)) }

    private fun msg(c: android.database.Cursor) = Message.fromJson(c.getLong(0), JSONObject(dec(c.getBlob(1))))

    override fun messages(chatId: String, limit: Int) =
        query("SELECT id, data FROM (SELECT id, data, ts FROM messages WHERE chat = ? ORDER BY ts DESC, id DESC LIMIT $limit) ORDER BY ts ASC, id ASC", arrayOf(chatId)) { msg(it) }
    override fun message(chatId: String, msgId: String) = query("SELECT id, data FROM messages WHERE chat = ? AND mid = ?", arrayOf(chatId, msgId)) { msg(it) }.firstOrNull()
    override fun findMessage(msgId: String) = query("SELECT id, data FROM messages WHERE mid = ?", arrayOf(msgId)) { msg(it) }.firstOrNull()

    override fun addMessage(m: Message): Boolean {
        val id = db.insertWithOnConflict("messages", null, ContentValues().apply {
            put("chat", m.chatId); put("mid", m.msgId); put("sender", m.sender); put("ts", m.ts); put("data", enc(m.toJson().toString()))
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (id == -1L) return false
        m.localId = id
        return true
    }

    override fun updateMessage(m: Message) {
        db.update("messages", ContentValues().apply { put("ts", m.ts); put("data", enc(m.toJson().toString())) }, "id = ?", arrayOf(m.localId.toString()))
    }
    override fun deleteMessage(m: Message) { db.delete("messages", "id = ?", arrayOf(m.localId.toString())) }
    override fun clearChat(chatId: String) { db.delete("messages", "chat = ?", arrayOf(chatId)) }
    override fun allMessages() = query("SELECT id, data FROM messages ORDER BY ts, id", arrayOf()) { msg(it) }

    override fun sessions(peer: String) = query("SELECT peer, sid, pickle, last FROM sessions WHERE peer = ? ORDER BY last DESC", arrayOf(peer)) {
        OlmSession(it.getString(0), it.getString(1), it.getString(2), it.getLong(3))
    }
    override fun saveSession(s: OlmSession) {
        db.insertWithOnConflict("sessions", null, ContentValues().apply { put("peer", s.peer); put("sid", s.sessionId); put("pickle", s.pickle); put("last", s.lastUsed) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    override fun dropSessions(peer: String) { db.delete("sessions", "peer = ?", arrayOf(peer)) }
    override fun allSessions() = query("SELECT peer, sid, pickle, last FROM sessions", arrayOf()) { OlmSession(it.getString(0), it.getString(1), it.getString(2), it.getLong(3)) }

    override fun groups() = query("SELECT data FROM groups", arrayOf()) { GroupInfo.fromJson(JSONObject(dec(it.getBlob(0)))) }
    override fun group(id: String) = query("SELECT data FROM groups WHERE id = ?", arrayOf(id)) { GroupInfo.fromJson(JSONObject(dec(it.getBlob(0)))) }.firstOrNull()
    override fun saveGroup(g: GroupInfo) { db.insertWithOnConflict("groups", null, ContentValues().apply { put("id", g.id); put("data", enc(g.toJson().toString())) }, SQLiteDatabase.CONFLICT_REPLACE) }
    override fun removeGroup(id: String) { db.delete("groups", "id = ?", arrayOf(id)) }
    override fun inboundGroupSession(sessionId: String) = query("SELECT sender, pickle FROM igs WHERE sid = ?", arrayOf(sessionId)) { it.getString(0) to it.getString(1) }.firstOrNull()
    override fun saveInboundGroupSession(sessionId: String, sender: String, group: String, pickle: String) {
        db.insertWithOnConflict("igs", null, ContentValues().apply { put("sid", sessionId); put("sender", sender); put("grp", group); put("pickle", pickle) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    override fun allInboundGroupSessions() = query("SELECT sid, sender, grp, pickle FROM igs", arrayOf()) { listOf(it.getString(0), it.getString(1), it.getString(2), it.getString(3)) }

    override fun outbox() = query("SELECT id, to_user, mid, payload, tries, grp FROM outbox ORDER BY id", arrayOf()) {
        Outgoing(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getInt(4), it.getString(5) ?: "")
    }
    override fun addOutgoing(to: String, msgId: String, payload: String, group: String): Long =
        db.insert("outbox", null, ContentValues().apply { put("to_user", to); put("mid", msgId); put("payload", payload); put("tries", 0); put("grp", group) })
    override fun removeOutgoing(id: Long) { db.delete("outbox", "id = ?", arrayOf(id.toString())) }
    override fun updateOutgoing(o: Outgoing) { db.update("outbox", ContentValues().apply { put("tries", o.tries) }, "id = ?", arrayOf(o.id.toString())) }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { val r = block(); db.setTransactionSuccessful(); return r } finally { db.endTransaction() }
    }

    override fun wipe() {
        for (t in listOf("kv", "contacts", "chats", "messages", "sessions", "groups", "igs", "outbox")) db.delete(t, null, null)
    }
}
