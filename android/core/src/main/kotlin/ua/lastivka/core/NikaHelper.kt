package ua.lastivka.core

import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind

/**
 * 12 (ніч), розділ 24: «Помічник Ніка». Розмова з Нікою описана в docs/nika.md. Тут те, що не залежить від Android:
 * назви команд і помилок, що можна віддавати помічникові, текст розмови для питань, перетворення голосового в WAV.
 */
object NikaHelper {
    const val ACTION = "ua.nika.app.action.HELPER"
    const val VERSION = 1

    /** Де шукати помічника. Щоб додати SmartKey, досить дописати сюди "ua.nika.smartkey", "ua.nika.smartkey.lite", "ua.nika.smartkey.classic". */
    val PACKAGES = listOf("ua.nika.app")

    const val OFF = "off"
    const val LOCAL = "local"
    const val KEY = "key"

    /** Помилки, які повертає Ніка, і дві свої: Ніка зникла посеред роботи або не відповіла вчасно. */
    val ERRORS = listOf("not_allowed", "no_model", "no_key", "no_memory", "busy", "offline", "limit", "too_long", "failed", "gone", "timeout")

    /** Чи можна віддати повідомлення помічникові: не зникне саме, не «переглянути один раз», не видалене. */
    fun mayShare(m: Message, chatTtl: Long): Boolean =
        !m.deleted && m.expireAt == 0L && chatTtl == 0L && !m.extra.optBoolean("once") && m.kind != MsgKind.SYSTEM

    /**
     * Текст розмови для «Про що тут говорили?» і «Допоможи відповісти»: непрочитане, а якщо його немає — останні 50
     * повідомлень, не весь чат. Рядок: «Ім'я: текст». Що не можна віддавати, пропускається.
     */
    fun context(messages: List<Message>, unreadFrom: Int, chatTtl: Long, nameOf: (Message) -> String, previewOf: (Message) -> String): String {
        val tail = if (unreadFrom in messages.indices) messages.subList(unreadFrom, messages.size) else messages
        return tail.filter { mayShare(it, chatTtl) }.takeLast(50).joinToString("\n") { nameOf(it) + ": " + previewOf(it).replace('\n', ' ') }
    }

    /** Звук PCM 16 біт моно з частотою [rate] у WAV 16 кГц, як просить Ніка. */
    fun wav16k(pcm: ByteArray, rate: Int): ByteArray {
        val src = ShortArray(pcm.size / 2) { ((pcm[2 * it].toInt() and 0xff) or (pcm[2 * it + 1].toInt() shl 8)).toShort() }
        val out = if (rate == 16000 || rate <= 0) src else {
            val n = (src.size.toLong() * 16000 / rate).toInt()
            ShortArray(n) { i ->
                val pos = i.toDouble() * rate / 16000
                val a = pos.toInt().coerceAtMost(src.size - 1); val b = (a + 1).coerceAtMost(src.size - 1)
                val f = pos - a
                (src[a] * (1 - f) + src[b] * f).toInt().toShort()
            }
        }
        val data = ByteArray(out.size * 2)
        for (i in out.indices) { data[2 * i] = out[i].toByte(); data[2 * i + 1] = (out[i].toInt() shr 8).toByte() }
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.size)
        return h.array() + data
    }
}
