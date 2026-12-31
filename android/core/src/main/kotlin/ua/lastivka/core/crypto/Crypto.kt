package ua.lastivka.core.crypto

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Виклик бібліотеки liblastivka_crypto.so (vodozemac). */
object NativeCrypto {
    @Volatile private var loaded = false

    fun load() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("lastivka_crypto")
                loaded = true
            }
        }
    }

    @JvmStatic external fun call(method: String, args: String): String
}

class CryptoException(message: String) : Exception(message)

/**
 * Шифрування «Ластівки». Власного шифрування тут немає:
 * повідомлення — Olm і Megolm з бібліотеки vodozemac (Matrix),
 * копії — Argon2id і XChaCha20-Poly1305, файли — AES-256-GCM зі стандартної бібліотеки Java.
 */
class Crypto(private val pickleKey: ByteArray) {
    init {
        require(pickleKey.size == 32)
        NativeCrypto.load()
    }

    private val keyB64 = b64(pickleKey)

    private fun call(method: String, args: JSONObject): JSONObject {
        val out = JSONObject(NativeCrypto.call(method, args.toString()))
        if (!out.optBoolean("ok")) throw CryptoException(out.optString("error", "crypto error"))
        return out
    }

    private fun withKey(vararg pairs: Pair<String, Any?>): JSONObject {
        val o = JSONObject().put("key", keyB64)
        for ((k, v) in pairs) o.put(k, v)
        return o
    }

    data class NewAccount(val pickle: String, val ed25519: String, val curve25519: String)
    data class Keys(val pickle: String, val otks: JSONObject, val fallback: JSONObject)
    data class Encrypted(val pickle: String, val type: Int, val body: String)
    data class Decrypted(val pickle: String, val plaintext: String)
    data class Inbound(val account: String, val sessionId: String, val pickle: String, val plaintext: String)
    data class GroupOut(val pickle: String, val sessionId: String, val sessionKey: String)

    fun newAccount(): NewAccount {
        val r = call("account_new", withKey())
        return NewAccount(r.getString("account"), r.getString("ed25519"), r.getString("curve25519"))
    }

    fun identity(account: String): Pair<String, String> {
        val r = call("account_info", withKey("account" to account))
        return r.getString("ed25519") to r.getString("curve25519")
    }

    fun oneTimeKeys(account: String, count: Int, newFallback: Boolean = false): Keys {
        val r = call("account_keys", withKey("account" to account, "count" to count, "new_fallback" to newFallback))
        return Keys(r.getString("account"), r.getJSONObject("otks"), r.getJSONObject("fallback"))
    }

    fun sign(account: String, message: String): String = call("account_sign", withKey("account" to account, "message" to message)).getString("sig")

    fun verify(ed25519: String, message: String, sig: String): Boolean =
        try { call("verify", JSONObject().put("ed25519", ed25519).put("message", message).put("sig", sig)).getBoolean("ok") } catch (e: CryptoException) { false }

    fun outbound(account: String, theirCurve: String, otk: String): Pair<String, String> {
        val r = call("outbound", withKey("account" to account, "curve25519" to theirCurve, "otk" to otk))
        return r.getString("session") to r.getString("pickle")
    }

    fun encrypt(session: String, plaintext: String): Encrypted {
        val r = call("encrypt", withKey("session" to session, "plaintext" to plaintext))
        return Encrypted(r.getString("pickle"), r.getInt("type"), r.getString("body"))
    }

    fun inbound(account: String, theirCurve: String, body: String): Inbound {
        val r = call("inbound", withKey("account" to account, "curve25519" to theirCurve, "body" to body))
        return Inbound(r.getString("account"), r.getString("session"), r.getString("pickle"), r.getString("plaintext"))
    }

    /** Ідентифікатор сесії і ключ відправника з першого (pre-key) повідомлення. */
    fun preKeyInfo(body: String): Pair<String, String> {
        val r = call("prekey_info", JSONObject().put("body", body))
        return r.getString("session") to r.getString("curve25519")
    }

    fun decrypt(session: String, type: Int, body: String): Decrypted {
        val r = call("decrypt", withKey("session" to session, "type" to type, "body" to body))
        return Decrypted(r.getString("pickle"), r.getString("plaintext"))
    }

    fun groupNew(): GroupOut {
        val r = call("megolm_new", withKey())
        return GroupOut(r.getString("pickle"), r.getString("session"), r.getString("session_key"))
    }

    /** Повертає новий стан, шифротекст і поточний ключ сесії. */
    fun groupEncrypt(pickle: String, plaintext: String): Triple<String, String, String> {
        val r = call("megolm_encrypt", withKey("pickle" to pickle, "plaintext" to plaintext))
        return Triple(r.getString("pickle"), r.getString("body"), r.getString("session_key"))
    }

    /** Поточний ключ сесії (для нових учасників), стан не змінюється. */
    fun groupKey(pickle: String): String = call("megolm_key", withKey("pickle" to pickle)).getString("session_key")

    fun groupInbound(sessionKey: String): Pair<String, String> {
        val r = call("megolm_inbound", withKey("session_key" to sessionKey))
        return r.getString("session") to r.getString("pickle")
    }

    fun groupDecrypt(pickle: String, body: String): Decrypted {
        val r = call("megolm_decrypt", withKey("pickle" to pickle, "body" to body))
        return Decrypted(r.getString("pickle"), r.getString("plaintext"))
    }

    companion object {
        private val rnd = SecureRandom()

        fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
        fun b64url(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }
        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        /** Код безпеки: 12 груп по 5 цифр, однаковий на обох телефонах. */
        fun safetyCode(edA: String, edB: String): String {
            NativeCrypto.load()
            val r = JSONObject(NativeCrypto.call("safety_code", JSONObject().put("a", edA).put("b", edB).toString()))
            return r.getString("code")
        }

        /** Ключ для входу з головного пароля (Argon2id). Сервер отримує лише SHA-256 від нього. */
        fun loginVerifier(userId: String, password: String, memoryKib: Int = 64 * 1024): String {
            NativeCrypto.load()
            val r = JSONObject(NativeCrypto.call("login_key", JSONObject().put("user", userId).put("password", password).put("m", memoryKib).toString()))
            if (!r.optBoolean("ok")) throw CryptoException(r.optString("error"))
            return b64(sha256(unb64(r.getString("key"))))
        }

        fun backupEncrypt(password: String, data: ByteArray, memoryKib: Int = 64 * 1024): ByteArray {
            NativeCrypto.load()
            val r = JSONObject(NativeCrypto.call("backup_encrypt", JSONObject().put("password", password).put("data", b64(data)).put("m", memoryKib).toString()))
            if (!r.optBoolean("ok")) throw CryptoException(r.optString("error"))
            return unb64(r.getString("blob"))
        }

        /** null — пароль неправильний або файл пошкоджений. */
        fun backupDecrypt(password: String, blob: ByteArray): ByteArray? {
            NativeCrypto.load()
            val r = JSONObject(NativeCrypto.call("backup_decrypt", JSONObject().put("password", password).put("blob", b64(blob)).toString()))
            return if (r.optBoolean("ok")) unb64(r.getString("data")) else null
        }

        /** Шифрування файлу: AES-256-GCM, новий ключ для кожного файлу. */
        fun newFileKey(): ByteArray = random(32)

        fun fileCipher(key: ByteArray, iv: ByteArray, encrypt: Boolean): Cipher {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            return c
        }

        /** Доказ роботи для створення акаунта (захист від масових фальшивих акаунтів). */
        fun proofOfWork(challenge: String, bits: Int): String {
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            while (true) {
                val nonce = n.toString(36)
                val h = md.digest("$challenge:$nonce".toByteArray())
                if (leadingZeroBits(h) >= bits) return nonce
                n++
            }
        }

        private fun leadingZeroBits(h: ByteArray): Int {
            var count = 0
            for (b in h) {
                val v = b.toInt() and 0xff
                if (v == 0) { count += 8; continue }
                count += Integer.numberOfLeadingZeros(v) - 24
                break
            }
            return count
        }
    }
}
