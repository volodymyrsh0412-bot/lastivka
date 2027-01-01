package ua.lastivka.core

import java.util.Calendar

/**
 * Порядок і вибір частин: як звучить сповіщення або рядок повідомлення в чаті.
 * Зберігається одним рядком: "name:1,title:0,text:1,date:0,time:1" — порядок і чи ввімкнено.
 */
data class ReadOrder(val parts: List<Pair<String, Boolean>>) {
    val enabled: List<String> get() = parts.filter { it.second }.map { it.first }

    fun encode(): String = parts.joinToString(",") { "${it.first}:${if (it.second) 1 else 0}" }

    fun toggle(part: String, on: Boolean) = ReadOrder(parts.map { if (it.first == part) it.first to on else it })

    /** Перемістити на одну позицію вище (-1) або нижче (+1). */
    fun move(part: String, delta: Int): ReadOrder {
        val i = parts.indexOfFirst { it.first == part }
        val j = i + delta
        if (i < 0 || j < 0 || j >= parts.size) return this
        val l = parts.toMutableList()
        val t = l[i]; l[i] = l[j]; l[j] = t
        return ReadOrder(l)
    }

    companion object {
        /** Частини сповіщення. */
        val NOTIF_PARTS = listOf("name", "title", "text", "date", "time")
        /** Частини рядка повідомлення в чаті. */
        val MESSAGE_PARTS = listOf("name", "text", "time", "read")

        fun decode(s: String?, all: List<String>, default: ReadOrder): ReadOrder {
            if (s.isNullOrBlank()) return default
            val seen = LinkedHashMap<String, Boolean>()
            for (item in s.split(',')) {
                val k = item.substringBefore(':').trim()
                if (k in all && k !in seen) seen[k] = item.substringAfter(':', "1").trim() == "1"
            }
            for (k in all) if (k !in seen) seen[k] = false // нова частина з'являється вимкненою
            return ReadOrder(seen.map { it.key to it.value })
        }

        fun notifDefault(chatKind: String): ReadOrder = when (chatKind) {
            "group" -> ReadOrder(listOf("title" to true, "name" to true, "text" to true, "date" to false, "time" to false))
            "channel" -> ReadOrder(listOf("title" to true, "text" to true, "name" to false, "date" to false, "time" to false))
            else -> ReadOrder(listOf("name" to true, "text" to true, "title" to false, "date" to false, "time" to false))
        }

        /** Від початку рядок у чаті звучить як раніше: ім'я, текст, час, «прочитано». */
        val messageDefault = ReadOrder(listOf("name" to true, "text" to true, "time" to true, "read" to true))
    }
}

/** Як казати дату й час. */
data class TimeStyle(val dateWords: Boolean = true, val relative: Boolean = false, val fromWord: Boolean = false) {
    fun encode() = "dw=${b(dateWords)},rt=${b(relative)},from=${b(fromWord)}"
    private fun b(v: Boolean) = if (v) 1 else 0

    companion object {
        fun decode(s: String?): TimeStyle {
            if (s.isNullOrBlank()) return TimeStyle()
            val m = s.split(',').associate { it.substringBefore('=') to (it.substringAfter('=') == "1") }
            return TimeStyle(m["dw"] ?: true, m["rt"] ?: false, m["from"] ?: false)
        }
    }
}

/** Мова слів, які складає саме ядро (вид повідомлення, події групи, дати): uk, ru або en. Ставить програма. */
object Words { @Volatile var lang = "uk" }
internal fun T(uk: String, ru: String, en: String): String = when (Words.lang) { "ru" -> ru; "en" -> en; else -> uk }

/** Складає речення вибраною мовою. Ім'я не відмінюється: «Від: Володимир». */
object Phrase {
    private val months = listOf("січня", "лютого", "березня", "квітня", "травня", "червня", "липня", "серпня", "вересня", "жовтня", "листопада", "грудня")

    private val monthsRu = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")
    private val monthsEn = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    fun date(ts: Long, now: Long, words: Boolean): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        if (words) {
            val today = Calendar.getInstance().apply { timeInMillis = now }
            val dayDiff = daysBetween(c, today)
            if (dayDiff == 0) return T("сьогодні", "сегодня", "today")
            if (dayDiff == 1) return T("вчора", "вчера", "yesterday")
        }
        return "${c.get(Calendar.DAY_OF_MONTH)} ${c.get(Calendar.MONTH).let { T(months[it], monthsRu[it], monthsEn[it]) }}"
    }

    fun time(ts: Long, now: Long, relative: Boolean): String {
        val diff = now - ts
        if (relative && diff in 0 until 24L * 3600_000) {
            val min = (diff / 60_000).toInt()
            if (min < 1) return T("щойно", "только что", "just now")
            if (min < 60) return "$min " + T(plural(min, "хвилину", "хвилини", "хвилин") + " тому", plural(min, "минуту", "минуты", "минут") + " назад", (if (min == 1) "minute" else "minutes") + " ago")
            val h = min / 60
            return "$h " + T(plural(h, "годину", "години", "годин") + " тому", plural(h, "час", "часа", "часов") + " назад", (if (h == 1) "hour" else "hours") + " ago")
        }
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return (T("о", "в", "at") + " %d:%02d").format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    fun plural(n: Int, one: String, few: String, many: String): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 1 && m100 != 11 -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
    }

    /** Скільки календарних днів від a до b (через північ, з урахуванням переходу року). */
    private fun daysBetween(a: Calendar, b: Calendar): Int {
        fun midnight(c: Calendar) = (c.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        return Math.round((midnight(b).timeInMillis - midnight(a).timeInMillis) / (24.0 * 3600_000)).toInt()
    }

    /**
     * Сповіщення або рядок чату за вибраним порядком.
     * values: name, title, text, read. Дата й час рахуються з ts.
     * Дата і час поруч зливаються: «сьогодні о 14:20». Після імені перед текстом — двокрапка.
     */
    fun compose(order: ReadOrder, style: TimeStyle, values: Map<String, String>, ts: Long, now: Long): String {
        val out = ArrayList<Pair<String, String>>()
        val parts = order.enabled
        var i = 0
        while (i < parts.size) {
            val p = parts[i]
            when (p) {
                "date" -> {
                    val next = parts.getOrNull(i + 1)
                    val d = date(ts, now, style.dateWords)
                    if (next == "time" && !style.relative) { out.add("date" to "$d ${time(ts, now, false)}"); i++ }
                    else out.add("date" to d)
                }
                "time" -> out.add("time" to time(ts, now, style.relative))
                "name" -> values["name"]?.takeIf { it.isNotBlank() }?.let { out.add("name" to if (style.fromWord) T("від", "от", "from") + ": $it" else it) }
                else -> values[p]?.takeIf { it.isNotBlank() }?.let { out.add(p to it) }
            }
            i++
        }
        val sb = StringBuilder()
        for (k in out.indices) {
            val (kind, piece) = out[k]
            var text = piece
            if (k > 0) {
                val afterName = out[k - 1].first == "name" && kind == "text"
                val prevEndsSentence = sb.isNotEmpty() && sb.last() in ".?!…"
                sb.append(if (afterName) ": " else if (prevEndsSentence) " " else ". ")
                if (!afterName && kind != "text" && kind != "title") text = text.replaceFirstChar { it.uppercase() }
            }
            sb.append(text)
        }
        return sb.toString().replaceFirstChar { it.uppercase() }
    }
}
