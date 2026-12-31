package ua.lastivka.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Таємні ключі програми. Самі ключі лежать зашифровані, а ключ для них — в Android Keystore,
 * звідки його не можна витягти з телефона.
 */
class Vault(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val alias = "lastivka_master"

    private fun master(): SecretKey {
        // Лише для перевірки на комп'ютері (Robolectric), де немає Android Keystore.
        if (android.os.Build.FINGERPRINT == "robolectric") {
            val raw = prefs.getString("test_master", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
                ?: ByteArray(32).also { SecureRandom().nextBytes(it); prefs.edit().putString("test_master", Base64.encodeToString(it, Base64.NO_WRAP)).commit() }
            return javax.crypto.spec.SecretKeySpec(raw, "AES")
        }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return gen.generateKey()
    }

    fun get(name: String): ByteArray? {
        val stored = prefs.getString(name, null) ?: return null
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, master(), GCMParameterSpec(128, raw, 0, 12))
        return c.doFinal(raw, 12, raw.size - 12)
    }

    fun set(name: String, value: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, master())
        val out = c.iv + c.doFinal(value)
        prefs.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).commit()
    }

    fun getOrCreate(name: String, size: Int = 32): ByteArray = get(name) ?: ByteArray(size).also { SecureRandom().nextBytes(it); set(name, it) }

    fun remove(name: String) { prefs.edit().remove(name).commit() }
}
