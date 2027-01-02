package ua.lastivka.core

import org.json.JSONArray
import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Резервна копія. Файл зашифрований головним паролем (Argon2id + XChaCha20-Poly1305).
 * Без пароля копію не відкриє ніхто: ні сервер, ні Google.
 *
 * Будова: ZIP, у ньому main.bin (зашифрований список даних) і media/N.bin
 * (кожен файл зашифрований своїм ключем AES, ключі лежать у main.bin).
 */
object Backup {
    data class Options(val voice: Boolean = true, val photo: Boolean = true, val files: Boolean = false, val video: Boolean = false)

    data class Sizes(val messages: Long, val voice: Long, val photo: Long, val files: Long, val video: Long)

    /** Скільки займатиме кожна частина копії (для галочок у налаштуваннях). */
    fun sizes(m: Messenger): Sizes {
        var msg = 0L; var voice = 0L; var photo = 0L; var files = 0L; var video = 0L
        for (x in m.store.allMessages()) {
            msg += x.text.length * 2L + 200
            val f = x.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.exists() } ?: continue
            when (x.kind) {
                MsgKind.VOICE -> voice += f.length()
                MsgKind.PHOTO -> photo += f.length()
                MsgKind.VIDEO -> video += f.length()
                MsgKind.FILE -> files += f.length()
            }
        }
        return Sizes(msg, voice, photo, files, video)
    }

    /** 12 (ніч): день народження, нотатки про людей, дні народження друзів — теж у копію. */
    private fun nightKeys(s: ua.lastivka.core.store.Store): List<String> =
        listOf("my_bday", "my_bday_who") + s.contacts().flatMap { listOf("pnote_" + it.id, "bday_" + it.id) }

    private val KV_KEYS = listOf("account", "ed25519", "curve25519", "user_id", "name", "handle", "settings", "has_password", "password_hint", "server_settings")

    fun export(m: Messenger, pickleKey: ByteArray, password: String, out: File, opt: Options, memoryKib: Int = 64 * 1024) {
        val s = m.store
        val root = JSONObject().put("format", 1).put("created", System.currentTimeMillis()).put("pickle_key", Crypto.b64(pickleKey))
        val kv = JSONObject()
        for (k in KV_KEYS + nightKeys(s)) s.get(k)?.let { kv.put(k, it) }
        root.put("kv", kv)
        root.put("contacts", JSONArray().also { a -> s.contacts().forEach { a.put(it.toJson()) } })
        root.put("chats", JSONArray().also { a -> s.chats().forEach { a.put(it.toJson()) } })
        root.put("groups", JSONArray().also { a -> s.groups().forEach { a.put(it.toJson()) } })
        root.put("sessions", JSONArray().also { a -> s.allSessions().forEach { x -> a.put(JSONArray().put(x.peer).put(x.sessionId).put(x.pickle).put(x.lastUsed)) } })
        root.put("igs", JSONArray().also { a -> s.allInboundGroupSessions().forEach { a.put(JSONArray(it)) } })
        val msgs = JSONArray()
        val media = ArrayList<Triple<String, File, Pair<ByteArray, ByteArray>>>()
        for (x in s.allMessages()) {
            // 12 (ніч), 22.3: «один раз» не потрапляє в копію.
            if (x.extra.optBoolean("once")) continue
            val j = x.toJson()
            val local = x.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it) }
            val include = when (x.kind) {
                MsgKind.VOICE -> opt.voice; MsgKind.PHOTO -> opt.photo; MsgKind.FILE -> opt.files; MsgKind.VIDEO -> opt.video; else -> false
            }
            if (local != null && local.exists() && include) {
                val entry = "media/${media.size}.bin"
                val key = Crypto.newFileKey(); val iv = Crypto.random(12)
                media.add(Triple(entry, local, key to iv))
                j.getJSONObject("media").put("local", "").put("bk_entry", entry).put("bk_key", Crypto.b64(key)).put("bk_iv", Crypto.b64(iv)).put("bk_name", local.name)
            } else j.optJSONObject("media")?.put("local", "")
            msgs.put(j)
        }
        root.put("messages", msgs)
        val gz = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(root.toString().toByteArray()) } }.toByteArray()
        val main = Crypto.backupEncrypt(password, gz, memoryKib)
        val tmp = File(out.path + ".part")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("main.bin")); zip.write(main); zip.closeEntry()
            for ((entry, file, k) in media) {
                zip.putNextEntry(ZipEntry(entry))
                javax.crypto.CipherOutputStream(NonClosing(zip), Crypto.fileCipher(k.first, k.second, true)).use { c -> file.inputStream().use { it.copyTo(c) } }
                zip.closeEntry()
            }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
    }

    /**
     * Копія для Google Диска: лише список даних (main.bin). Файли лежать на Диску окремо,
     * кожен зашифрований своїм ключем; тут лише їхні номери на Диску (driveIds: msgId → id файлу).
     */
    fun exportMain(m: Messenger, pickleKey: ByteArray, password: String, opt: Options, driveIds: Map<String, String>, memoryKib: Int = 64 * 1024): ByteArray {
        val s = m.store
        val root = JSONObject().put("format", 1).put("created", System.currentTimeMillis()).put("pickle_key", Crypto.b64(pickleKey)).put("drive", true)
        val kv = JSONObject()
        for (k in KV_KEYS + nightKeys(s)) s.get(k)?.let { kv.put(k, it) }
        root.put("kv", kv)
        root.put("contacts", JSONArray().also { a -> s.contacts().forEach { a.put(it.toJson()) } })
        root.put("chats", JSONArray().also { a -> s.chats().forEach { a.put(it.toJson()) } })
        root.put("groups", JSONArray().also { a -> s.groups().forEach { a.put(it.toJson()) } })
        root.put("sessions", JSONArray().also { a -> s.allSessions().forEach { x -> a.put(JSONArray().put(x.peer).put(x.sessionId).put(x.pickle).put(x.lastUsed)) } })
        root.put("igs", JSONArray().also { a -> s.allInboundGroupSessions().forEach { a.put(JSONArray(it)) } })
        val msgs = JSONArray()
        for (x in s.allMessages()) {
            if (x.extra.optBoolean("once")) continue
            val j = x.toJson()
            j.optJSONObject("media")?.let { mj ->
                mj.put("local", "")
                val d = driveIds[x.msgId]
                if (d != null) mj.put("bk_drive", d)
            }
            msgs.put(j)
        }
        root.put("messages", msgs)
        val gz = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(root.toString().toByteArray()) } }.toByteArray()
        return Crypto.backupEncrypt(password, gz, memoryKib)
    }

    fun openMain(main: ByteArray, password: String): Opened? {
        val gz = Crypto.backupDecrypt(password, main) ?: return null
        return Opened(JSONObject(GZIPInputStream(ByteArrayInputStream(gz)).use { String(it.readBytes()) }), null)
    }

    /** Які файли варто покласти на Диск (за галочками), щоб їх можна було прибрати з телефона. */
    fun mediaForDrive(m: Messenger, opt: Options): List<Message> = m.store.allMessages().filter { x ->
        if (x.extra.optBoolean("once")) return@filter false
        val f = x.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it) }
        f != null && f.exists() && x.media!!.key.isNotEmpty() && when (x.kind) {
            MsgKind.VOICE -> opt.voice; MsgKind.PHOTO -> opt.photo; MsgKind.FILE -> opt.files; MsgKind.VIDEO -> opt.video; else -> false
        }
    }

    private class NonClosing(val inner: java.io.OutputStream) : java.io.FilterOutputStream(inner) {
        override fun write(b: ByteArray, off: Int, len: Int) = inner.write(b, off, len)
        override fun close() { flush() }
    }

    class Opened(val data: JSONObject, val file: File?) {
        val pickleKey: ByteArray get() = Crypto.unb64(data.getString("pickle_key"))
        val userId: String get() = data.getJSONObject("kv").optString("user_id")
        val created: Long get() = data.optLong("created")
    }

    /** null — неправильний пароль. IOException — це не файл копії «Ластівки». */
    fun open(file: File, password: String): Opened? {
        val main = ZipFile(file).use { z ->
            val e = z.getEntry("main.bin") ?: throw IOException("not_backup")
            z.getInputStream(e).use { it.readBytes() }
        }
        val gz = Crypto.backupDecrypt(password, main) ?: return null
        val json = GZIPInputStream(ByteArrayInputStream(gz)).use { String(it.readBytes()) }
        return Opened(JSONObject(json), file)
    }

    /** Повертає дані з копії в порожню програму (після входу на новому телефоні). */
    fun restore(m: Messenger, b: Opened) {
        val s = m.store
        val d = b.data
        val token = s.get("token"); val deviceId = s.get("device_id")
        s.transaction {
            val kv = d.getJSONObject("kv")
            for (k in kv.keys()) s.put(k, kv.getString(k))
            if (token != null) s.put("token", token)
            if (deviceId != null) s.put("device_id", deviceId)
            d.optJSONArray("contacts")?.let { a -> for (i in 0 until a.length()) s.saveContact(Contact.fromJson(a.getJSONObject(i))) }
            d.optJSONArray("chats")?.let { a -> for (i in 0 until a.length()) s.saveChat(Chat.fromJson(a.getJSONObject(i))) }
            d.optJSONArray("groups")?.let { a -> for (i in 0 until a.length()) s.saveGroup(GroupInfo.fromJson(a.getJSONObject(i)).also { it.outPickle = ""; it.outSession = ""; it.outMembers = "" }) }
            d.optJSONArray("sessions")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.saveSession(ua.lastivka.core.store.OlmSession(it.getString(0), it.getString(1), it.getString(2), it.getLong(3))) } }
            d.optJSONArray("igs")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.saveInboundGroupSession(it.getString(0), it.getString(1), it.getString(2), it.getString(3)) } }
        }
        val mediaDir = File(m.filesDir, "media").also { it.mkdirs() }
        val driveMap = JSONObject()
        val zip = b.file?.let { ZipFile(it) }
        try {
            val a = d.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                val mj = j.optJSONObject("media")
                mj?.optString("bk_drive")?.takeIf { it.isNotEmpty() }?.let { driveMap.put(j.getString("mid"), it); mj.put("od", true); mj.remove("bk_drive") }
                val entry = mj?.optString("bk_entry")
                val z = zip
                if (mj != null && !entry.isNullOrEmpty() && z != null) {
                    val ze = z.getEntry(entry)
                    if (ze != null) {
                        val outFile = File(mediaDir, mj.optString("bk_name", "f$i"))
                        javax.crypto.CipherInputStream(z.getInputStream(ze), Crypto.fileCipher(Crypto.unb64(mj.getString("bk_key")), Crypto.unb64(mj.getString("bk_iv")), false)).use { c ->
                            outFile.outputStream().use { c.copyTo(it) }
                        }
                        mj.put("local", outFile.absolutePath)
                    }
                    for (k in listOf("bk_entry", "bk_key", "bk_iv", "bk_name")) mj.remove(k)
                }
                s.addMessage(Message.fromJson(0, j))
            }
        } finally { zip?.close() }
        if (driveMap.length() > 0) s.put("drive_media", driveMap.toString())
    }
}
