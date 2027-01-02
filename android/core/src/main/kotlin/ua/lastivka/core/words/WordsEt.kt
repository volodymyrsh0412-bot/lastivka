package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/** Eesti (13). Eesti keeles pole grammatilist sugu, seega „{who} lülitas …“ sobib iga nimega. Vormid: one (1), other. */
object WordsEt : WordTable {
    override fun plural(n: Int) = if (n == 1) "one" else "other"
    override val words = mapOf(
        "today" to "täna", "yesterday" to "eile", "just_now" to "äsja",
        "min_ago.one" to "{n} minut tagasi", "min_ago.other" to "{n} minutit tagasi",
        "hour_ago.one" to "{n} tund tagasi", "hour_ago.other" to "{n} tundi tagasi",
        "at_time" to "kell {time}", "date_dm" to "{d}. {month}", "from" to "saatja",
        "month_1" to "jaanuar", "month_2" to "veebruar", "month_3" to "märts", "month_4" to "aprill", "month_5" to "mai", "month_6" to "juuni",
        "month_7" to "juuli", "month_8" to "august", "month_9" to "september", "month_10" to "oktoober", "month_11" to "november", "month_12" to "detsember",
        "msg_deleted" to "Sõnum kustutatud", "kind_voice" to "häälsõnum", "kind_photo" to "foto", "kind_video" to "video", "kind_file" to "fail",
        "kind_undecryptable" to "ei õnnestunud dekrüpteerida", "kind_poll" to "küsitlus", "live_fallback" to "Minu asukoht reaalajas (uueneb). Muutuste nägemiseks uuendage rakendust Ластівка:", "once_update" to "Foto, video või häälsõnum ühekordseks vaatamiseks. Vaatamiseks uuendage rakendust Ластівка.", "once_kind" to "ühekordseks vaatamiseks", "once_done" to "vaadatud", "hidden_text" to "peidetud tekst", "kind_todo" to "ülesannete loend", "todo_update" to "(Punktide märkimiseks uuendage rakendust Ластівка.)", "kind_location" to "koht kaardil", "kind_contact" to "kontakt",
        "key_changed" to "Turvavõti on muutunud: {name}. Võib-olla paigaldati rakendus uuesti või telefon on uus. Kontrollige turvakoodi.",
        "unknown" to "Tundmatu inimene",
        "not_sent_friends" to "Ei saadetud: see inimene võtab sõnumeid vastu ainult sõpradelt.",
        "room_dm_from" to "Sõnum inimeselt toast „{room}“.",
        "room_dm_gone" to "Ei saadetud: te ei ole enam samas toas.",
        "ttl_off" to "väljas", "ttl_month" to "1 kuu",
        "ttl_weeks.one" to "{n} nädal", "ttl_weeks.other" to "{n} nädalat",
        "ttl_days.one" to "{n} päev", "ttl_days.other" to "{n} päeva",
        "ttl_hours.one" to "{n} tund", "ttl_hours.other" to "{n} tundi",
        "ttl_min.one" to "{n} minut", "ttl_min.other" to "{n} minutit",
        "ttl_line_off" to "{who} lülitas automaatse kustutamise välja.", "ttl_line_on" to "{who} lülitas automaatse kustutamise sisse. Uued sõnumid kaovad pärast sellist aega: {ttl}.",
        "ttl_me_off" to "Lülitasite automaatse kustutamise välja.", "ttl_me_on" to "Lülitasite automaatse kustutamise sisse. Uued sõnumid kaovad pärast sellist aega: {ttl}.",
        "new_topic" to "Uus teema: „{title}“",
        "undecryptable_text" to "Sõnumit ei õnnestunud dekrüpteerida.",
        "deleted_account" to "{name} kustutas konto.",
        "you_obj" to "teid",
        "grp_created" to "{by} lõi grupi „{group}“", "grp_created_me" to "Lõite grupi „{group}“",
        "grp_added" to "{by} lisas: {users}", "grp_added_me" to "Lisasite: {users}",
        "grp_joined" to "{user} liitus lingi kaudu",
        "grp_left" to "{user} lahkus grupist", "grp_left_me" to "Lahkusite grupist",
        "grp_removed" to "{by} eemaldas grupist: {user}", "grp_removed_me" to "Eemaldasite grupist: {user}", "grp_removed_you" to "{by} eemaldas teid grupist",
        "grp_admin" to "{user} on nüüd administraator", "grp_admin_you" to "Olete nüüd administraator",
        "grp_not_admin" to "{user} ei ole enam administraator", "grp_not_admin_you" to "Te ei ole enam administraator",
        "grp_updated" to "{by} muutis grupi seadeid", "grp_updated_me" to "Muutsite grupi seadeid",
        "grp_request" to "{user} palub liituda. Vastata saab jaotises „Lisaks“ → „Grupi seaded“.",
        "grp_approved" to "{by} võttis vastu: {user}", "grp_approved_me" to "Võtsite vastu: {user}", "grp_approved_you" to "Teid võeti gruppi",
        "grp_banned" to "{by} blokeeris grupis: {user}", "grp_banned_me" to "Blokeerisite grupis: {user}", "grp_banned_you" to "{by} blokeeris teid grupis",
    )
}
