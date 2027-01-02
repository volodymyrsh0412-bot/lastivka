package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Slovenščina (13). Ime se ne sklanja in spola ne poznamo, zato stavki o tretji osebi brez preteklika:
 * „{who}: samodejno brisanje je izklopljeno“. Vikanje ima v pretekliku množinsko obliko („Izklopili ste“).
 * Oblike: one (1, 101), two (2, 102), few (3–4, 103–104), other.
 */
object WordsSl : WordTable {
    override fun plural(n: Int) = when (n % 100) { 1 -> "one"; 2 -> "two"; 3, 4 -> "few"; else -> "other" }
    override val words = mapOf(
        "today" to "danes", "yesterday" to "včeraj", "just_now" to "pravkar",
        "min_ago.one" to "pred {n} minuto", "min_ago.two" to "pred {n} minutama", "min_ago.few" to "pred {n} minutami", "min_ago.other" to "pred {n} minutami",
        "hour_ago.one" to "pred {n} uro", "hour_ago.two" to "pred {n} urama", "hour_ago.few" to "pred {n} urami", "hour_ago.other" to "pred {n} urami",
        "at_time" to "ob {time}", "date_dm" to "{d}. {month}", "from" to "od",
        "month_1" to "januarja", "month_2" to "februarja", "month_3" to "marca", "month_4" to "aprila", "month_5" to "maja", "month_6" to "junija",
        "month_7" to "julija", "month_8" to "avgusta", "month_9" to "septembra", "month_10" to "oktobra", "month_11" to "novembra", "month_12" to "decembra",
        "msg_deleted" to "Sporočilo je izbrisano", "kind_voice" to "glasovno sporočilo", "kind_photo" to "fotografija", "kind_video" to "video", "kind_file" to "datoteka",
        "kind_undecryptable" to "ni bilo mogoče dešifrirati", "kind_poll" to "anketa", "live_fallback" to "Moja lokacija v živo (se posodablja). Za ogled sprememb posodobite aplikacijo Ластівка:", "once_update" to "Fotografija, video ali glasovno sporočilo za en ogled. Za ogled posodobite aplikacijo Ластівка.", "once_kind" to "za en ogled", "once_done" to "ogledano", "hidden_text" to "skrito besedilo", "kind_todo" to "seznam opravil", "todo_update" to "(Za označevanje točk posodobite aplikacijo Ластівка.)", "kind_location" to "lokacija na zemljevidu", "kind_contact" to "stik",
        "key_changed" to "Varnostni ključ se je spremenil: {name}. Morda je bila aplikacija znova nameščena ali je telefon nov. Preverite varnostno kodo.",
        "unknown" to "Neznana oseba",
        "not_sent_friends" to "Ni poslano: ta oseba sprejema sporočila samo od prijateljev.",
        "room_dm_from" to "Sporočilo osebe iz sobe »{room}«.",
        "room_dm_gone" to "Ni poslano: nista več v isti sobi.",
        "ttl_off" to "izklopljeno", "ttl_month" to "1 mesec",
        "ttl_weeks.one" to "{n} teden", "ttl_weeks.two" to "{n} tedna", "ttl_weeks.few" to "{n} tedni", "ttl_weeks.other" to "{n} tednov",
        "ttl_days.one" to "{n} dan", "ttl_days.two" to "{n} dneva", "ttl_days.few" to "{n} dnevi", "ttl_days.other" to "{n} dni",
        "ttl_hours.one" to "{n} ura", "ttl_hours.two" to "{n} uri", "ttl_hours.few" to "{n} ure", "ttl_hours.other" to "{n} ur",
        "ttl_min.one" to "{n} minuta", "ttl_min.two" to "{n} minuti", "ttl_min.few" to "{n} minute", "ttl_min.other" to "{n} minut",
        "ttl_line_off" to "{who}: samodejno brisanje je izklopljeno.", "ttl_line_on" to "{who}: samodejno brisanje je vklopljeno. Nova sporočila izginejo po tem času: {ttl}.",
        "ttl_me_off" to "Izklopili ste samodejno brisanje.", "ttl_me_on" to "Vklopili ste samodejno brisanje. Nova sporočila izginejo po tem času: {ttl}.",
        "new_topic" to "Nova tema: »{title}«",
        "undecryptable_text" to "Sporočila ni bilo mogoče dešifrirati.",
        "deleted_account" to "{name}: račun je izbrisan.",
        "you_obj" to "vas",
        "grp_created" to "{by}: ustvarjena skupina »{group}«", "grp_created_me" to "Ustvarili ste skupino »{group}«",
        "grp_added" to "{by}: novi člani {users}", "grp_added_me" to "Dodali ste {users}",
        "grp_joined" to "{user}: vstop prek povezave",
        "grp_left" to "{user}: odhod iz skupine", "grp_left_me" to "Zapustili ste skupino",
        "grp_removed" to "{by}: odstranitev iz skupine, {user}", "grp_removed_me" to "Iz skupine ste odstranili {user}", "grp_removed_you" to "{by}: odstranitev iz skupine, tiče se vas",
        "grp_admin" to "{user}: zdaj skrbnik skupine", "grp_admin_you" to "Zdaj imate skrbniške pravice",
        "grp_not_admin" to "{user}: ni več skrbnik skupine", "grp_not_admin_you" to "Skrbniških pravic nimate več",
        "grp_updated" to "{by}: nastavitve skupine so spremenjene", "grp_updated_me" to "Spremenili ste nastavitve skupine",
        "grp_request" to "{user} prosi za vstop. Odgovorite lahko v »Dodatno« → »Nastavitve skupine«.",
        "grp_approved" to "{by}: sprejem v skupino, {user}", "grp_approved_me" to "Sprejeli ste {user}", "grp_approved_you" to "Sprejeti ste v skupino",
        "grp_banned" to "{by}: blokada v skupini, {user}", "grp_banned_me" to "V skupini ste blokirali {user}", "grp_banned_you" to "{by}: blokada v skupini, tiče se vas",
    )
}
