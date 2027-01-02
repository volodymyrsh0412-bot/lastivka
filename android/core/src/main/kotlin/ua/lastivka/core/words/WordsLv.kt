package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Latviešu (13). Pagātnes darbības vārdam nav dzimtes, tāpēc „{who} izslēdza …“ der jebkuram vārdam.
 * Skaitļu formas: zero (0, 10–20, 30…), one (1, 21, 31…, bet ne 11), other (pārējie). zero un other vārdi sakrīt.
 */
object WordsLv : WordTable {
    override fun plural(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 0 || m100 in 11..19 -> "zero"
            m10 == 1 -> "one"
            else -> "other"
        }
    }
    override val words = mapOf(
        "today" to "šodien", "yesterday" to "vakar", "just_now" to "tikko",
        "min_ago.one" to "pirms {n} minūtes", "min_ago.other" to "pirms {n} minūtēm",
        "hour_ago.one" to "pirms {n} stundas", "hour_ago.other" to "pirms {n} stundām",
        "at_time" to "pulksten {time}", "date_dm" to "{d}. {month}", "from" to "no",
        "month_1" to "janvāris", "month_2" to "februāris", "month_3" to "marts", "month_4" to "aprīlis", "month_5" to "maijs", "month_6" to "jūnijs",
        "month_7" to "jūlijs", "month_8" to "augusts", "month_9" to "septembris", "month_10" to "oktobris", "month_11" to "novembris", "month_12" to "decembris",
        "msg_deleted" to "Ziņa izdzēsta", "kind_voice" to "balss ziņa", "kind_photo" to "foto", "kind_video" to "video", "kind_file" to "fails",
        "kind_undecryptable" to "neizdevās atšifrēt", "kind_poll" to "aptauja", "live_fallback" to "Mana atrašanās vieta reāllaikā (tiek atjaunināta). Lai redzētu izmaiņas, atjauniniet lietotni Ластівка:", "once_update" to "Foto, video vai balss ziņa vienai apskatei. Lai apskatītu, atjauniniet lietotni Ластівка.", "once_kind" to "vienai apskatei", "once_done" to "apskatīts", "hidden_text" to "slēpts teksts", "kind_todo" to "darāmo darbu saraksts", "todo_update" to "(Lai atzīmētu punktus, atjauniniet lietotni Ластівка.)", "kind_location" to "vieta kartē", "kind_contact" to "kontakts",
        "key_changed" to "Drošības atslēga ir mainījusies: {name}. Iespējams, lietotne pārinstalēta vai tālrunis ir jauns. Pārbaudiet drošības kodu.",
        "unknown" to "Nezināms cilvēks",
        "not_sent_friends" to "Nav nosūtīts: šis cilvēks pieņem ziņas tikai no draugiem.",
        "room_dm_from" to "Ziņa no cilvēka no istabas “{room}”.",
        "room_dm_gone" to "Nav nosūtīts: jūs vairs neesat vienā istabā.",
        "ttl_off" to "izslēgts", "ttl_month" to "1 mēnesis",
        "ttl_weeks.one" to "{n} nedēļa", "ttl_weeks.other" to "{n} nedēļas",
        "ttl_days.one" to "{n} diena", "ttl_days.other" to "{n} dienas",
        "ttl_hours.one" to "{n} stunda", "ttl_hours.other" to "{n} stundas",
        "ttl_min.one" to "{n} minūte", "ttl_min.other" to "{n} minūtes",
        "ttl_line_off" to "{who} izslēdza automātisko dzēšanu.", "ttl_line_on" to "{who} ieslēdza automātisko dzēšanu. Jaunās ziņas pazudīs pēc šāda laika: {ttl}.",
        "ttl_me_off" to "Jūs izslēdzāt automātisko dzēšanu.", "ttl_me_on" to "Jūs ieslēdzāt automātisko dzēšanu. Jaunās ziņas pazudīs pēc šāda laika: {ttl}.",
        "new_topic" to "Jauna tēma: “{title}”",
        "undecryptable_text" to "Ziņu neizdevās atšifrēt.",
        "deleted_account" to "{name} izdzēsa kontu.",
        "you_obj" to "jūs",
        "grp_created" to "{by} izveidoja grupu “{group}”", "grp_created_me" to "Jūs izveidojāt grupu “{group}”",
        "grp_added" to "{by} pievienoja: {users}", "grp_added_me" to "Jūs pievienojāt: {users}",
        "grp_joined" to "{user} pievienojās ar saiti",
        "grp_left" to "{user} izgāja no grupas", "grp_left_me" to "Jūs izgājāt no grupas",
        "grp_removed" to "{by} noņēma no grupas: {user}", "grp_removed_me" to "Jūs noņēmāt no grupas: {user}", "grp_removed_you" to "{by} noņēma jūs no grupas",
        "grp_admin" to "{user} tagad ir administrators", "grp_admin_you" to "Jūs tagad esat administrators",
        "grp_not_admin" to "{user} vairs nav administrators", "grp_not_admin_you" to "Jūs vairs neesat administrators",
        "grp_updated" to "{by} mainīja grupas iestatījumus", "grp_updated_me" to "Jūs mainījāt grupas iestatījumus",
        "grp_request" to "{user} lūdz pievienoties. Atbildēt var sadaļā “Papildus” → “Grupas iestatījumi”.",
        "grp_approved" to "{by} pieņēma: {user}", "grp_approved_me" to "Jūs pieņēmāt: {user}", "grp_approved_you" to "Jūs pieņēma grupā",
        "grp_banned" to "{by} bloķēja grupā: {user}", "grp_banned_me" to "Jūs bloķējāt grupā: {user}", "grp_banned_you" to "{by} bloķēja jūs grupā",
    )
}
