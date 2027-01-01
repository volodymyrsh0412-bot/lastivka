package ua.lastivka.core

/**
 * Зб. 11.6: слова, які складає саме ядро (вид повідомлення, події групи, автовидалення, дати) — таблиця на кожну мову.
 * Нова мова — один файл words/Words<Код>.kt з object Words<Код> : WordTable (наприклад WordsPl для pl).
 * Виклики в коді не змінюються: w("ключ", "name" to ім'я) або wn("ключ", число).
 * Підстановки в реченні — {name}, {n} тощо. Ім'я не відмінюється, тому речення мають бути правильні з будь-яким ім'ям.
 */
interface WordTable {
    val words: Map<String, String>
    /** Форма для числа: one, few, many або other. */
    fun plural(n: Int): String
}

/** Мова ядра: uk, ru, en, pl, de… Ставить програма (Lang.applyToApp). */
object Words {
    @Volatile var lang = "uk"
    private val cache = HashMap<String, WordTable?>()

    /** Таблиця мови або null, якщо такої мови немає. */
    fun table(code: String): WordTable? = synchronized(cache) {
        cache.getOrPut(code) {
            if (!Regex("^[a-z]{2,3}$").matches(code)) null
            else try { Class.forName("ua.lastivka.core.words.Words" + code.replaceFirstChar { it.uppercase() }).getField("INSTANCE").get(null) as WordTable } catch (e: Throwable) { null }
        }
    }

    fun has(code: String) = table(code) != null

    internal fun raw(key: String, n: Int? = null): String {
        val tables = listOfNotNull(table(lang), table("en"))
        for (t in tables) {
            if (n != null) t.words["$key.${t.plural(n)}"]?.let { return it }
            if (n != null) t.words["$key.other"]?.let { return it }
            t.words[key]?.let { return it }
        }
        return key
    }

    internal fun fill(s: String, args: Array<out Pair<String, Any?>>): String {
        var r = s
        for ((k, v) in args) r = r.replace("{$k}", v?.toString() ?: "")
        return r
    }
}

/** Речення мовою ядра. Якщо вибраною мовою речення немає — англійське. */
internal fun w(key: String, vararg args: Pair<String, Any?>): String = Words.fill(Words.raw(key), args)

/** Речення з числом {n}: форма для числа вибраною мовою (1 хвилину, 2 хвилини, 5 хвилин). */
internal fun wn(key: String, n: Int, vararg args: Pair<String, Any?>): String = Words.fill(Words.raw(key, n), arrayOf<Pair<String, Any?>>("n" to n) + args)

/** Правило форм для української, російської (і схожих): 1 — one, 2–4 — few, решта — many. */
internal fun slavicPlural(n: Int): String {
    val m10 = n % 10; val m100 = n % 100
    return when {
        m10 == 1 && m100 != 11 -> "one"
        m10 in 2..4 && m100 !in 12..14 -> "few"
        else -> "many"
    }
}
