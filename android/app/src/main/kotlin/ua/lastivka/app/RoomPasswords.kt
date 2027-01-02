package ua.lastivka.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 14, розділ 6: запам'ятаний пароль кімнати («Запам'ятати на цьому телефоні», від початку ввімкнено).
 * Зберігається не сам пароль, а його відбиток (Rooms.derive), зашифрований ключем зі сховища ключів Android.
 * Лежить у налаштуваннях телефона, не в базі розмов, тож у копію розмов і на Google Диск не потрапляє.
 * Пароль змінили — старий відбиток просто перестає підходити, і програма питає новий.
 */
object RoomPasswords {
    private const val ALIAS = "lastivka_room_pw"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("room_pw", 0)

    fun remember(ctx: Context) = prefs(ctx).getBoolean("remember", true)
    fun setRemember(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("remember", v).apply() }

    private fun key(): SecretKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    } catch (e: Exception) { null }

    fun put(ctx: Context, roomId: String, derived: String) {
        val k = key() ?: return   // без сховища ключів не запам'ятовуємо зовсім
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
            val out = c.iv + c.doFinal(derived.toByteArray())
            prefs(ctx).edit().putString("r.$roomId", Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        } catch (e: Exception) { }
    }

    fun get(ctx: Context, roomId: String): String? {
        val s = prefs(ctx).getString("r.$roomId", null) ?: return null
        val k = key() ?: return null
        return try {
            val b = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, b, 0, 12)) }
            String(c.doFinal(b, 12, b.size - 12))
        } catch (e: Exception) { forget(ctx, roomId); null }
    }

    fun forget(ctx: Context, roomId: String) { prefs(ctx).edit().remove("r.$roomId").apply() }
}
