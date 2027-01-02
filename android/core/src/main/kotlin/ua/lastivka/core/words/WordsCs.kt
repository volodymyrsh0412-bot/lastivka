package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Čeština (13). Jméno se neskloňuje a rod neznáme, proto věty bez minulého času o osobě:
 * „{who}: automatické mazání je vypnuté“, „Vy: …“. Tvary: one (1), few (2–4), other; many jen pro zlomky, u celých čísel se nepoužije.
 */
object WordsCs : WordTable {
    override fun plural(n: Int) = when (n) { 1 -> "one"; in 2..4 -> "few"; else -> "other" }
    override val words = mapOf(
        "today" to "dnes", "yesterday" to "včera", "just_now" to "právě teď",
        "min_ago.one" to "před {n} minutou", "min_ago.few" to "před {n} minutami", "min_ago.other" to "před {n} minutami",
        "hour_ago.one" to "před {n} hodinou", "hour_ago.few" to "před {n} hodinami", "hour_ago.other" to "před {n} hodinami",
        "at_time" to "v {time}", "date_dm" to "{d}. {month}", "from" to "od",
        "month_1" to "ledna", "month_2" to "února", "month_3" to "března", "month_4" to "dubna", "month_5" to "května", "month_6" to "června",
        "month_7" to "července", "month_8" to "srpna", "month_9" to "září", "month_10" to "října", "month_11" to "listopadu", "month_12" to "prosince",
        "msg_deleted" to "Zpráva je smazaná", "kind_voice" to "hlasová zpráva", "kind_photo" to "fotka", "kind_video" to "video", "kind_file" to "soubor",
        "kind_undecryptable" to "nepodařilo se dešifrovat", "kind_poll" to "anketa", "live_fallback" to "Moje živá poloha (obnovuje se). Pro zobrazení změn aktualizujte aplikaci Ластівка:", "once_update" to "Fotka, video nebo hlasová zpráva na jedno zobrazení. Pro zobrazení aktualizujte aplikaci Ластівка.", "once_kind" to "na jedno zobrazení", "once_done" to "zobrazeno", "hidden_text" to "skrytý text", "kind_todo" to "seznam úkolů", "todo_update" to "(Pro označování položek aktualizujte aplikaci Ластівка.)", "kind_location" to "poloha na mapě", "kind_contact" to "kontakt",
        "key_changed" to "Bezpečnostní klíč se změnil: {name}. Možná byla aplikace přeinstalovaná nebo je telefon nový. Ověřte bezpečnostní kód.",
        "unknown" to "Neznámý člověk",
        "not_sent_friends" to "Neodesláno: tento člověk přijímá zprávy jen od přátel.",
        "room_dm_from" to "Zpráva od člověka z místnosti „{room}“.",
        "room_dm_gone" to "Neodesláno: už nejste ve stejné místnosti.",
        "ttl_off" to "vypnuto", "ttl_month" to "1 měsíc",
        "ttl_weeks.one" to "{n} týden", "ttl_weeks.few" to "{n} týdny", "ttl_weeks.other" to "{n} týdnů",
        "ttl_days.one" to "{n} den", "ttl_days.few" to "{n} dny", "ttl_days.other" to "{n} dní",
        "ttl_hours.one" to "{n} hodina", "ttl_hours.few" to "{n} hodiny", "ttl_hours.other" to "{n} hodin",
        "ttl_min.one" to "{n} minuta", "ttl_min.few" to "{n} minuty", "ttl_min.other" to "{n} minut",
        "ttl_line_off" to "{who}: automatické mazání je vypnuté.", "ttl_line_on" to "{who}: automatické mazání je zapnuté. Nové zprávy zmizí po této době: {ttl}.",
        "ttl_me_off" to "Vy: automatické mazání je vypnuté.", "ttl_me_on" to "Vy: automatické mazání je zapnuté. Nové zprávy zmizí po této době: {ttl}.",
        "new_topic" to "Nové téma: „{title}“",
        "undecryptable_text" to "Zprávu se nepodařilo dešifrovat.",
        "deleted_account" to "{name}: účet je smazaný.",
        "you_obj" to "vás",
        "grp_created" to "{by}: vytvořena skupina „{group}“", "grp_created_me" to "Vy: vytvořena skupina „{group}“",
        "grp_added" to "{by}: noví členové {users}", "grp_added_me" to "Vy: noví členové {users}",
        "grp_joined" to "{user}: vstup přes odkaz",
        "grp_left" to "{user}: odchod ze skupiny", "grp_left_me" to "Už nejste ve skupině",
        "grp_removed" to "{by}: odebrání ze skupiny, {user}", "grp_removed_me" to "Vy: odebrání ze skupiny, {user}", "grp_removed_you" to "{by}: odebrání ze skupiny, týká se vás",
        "grp_admin" to "{user} je teď správce", "grp_admin_you" to "Teď jste správce",
        "grp_not_admin" to "{user} už není správce", "grp_not_admin_you" to "Už nejste správce",
        "grp_updated" to "{by}: nastavení skupiny se změnilo", "grp_updated_me" to "Vy: nastavení skupiny se změnilo",
        "grp_request" to "{user} žádá o vstup. Odpovědět můžete v „Navíc“ → „Nastavení skupiny“.",
        "grp_approved" to "{by}: přijetí do skupiny, {user}", "grp_approved_me" to "Vy: přijetí do skupiny, {user}", "grp_approved_you" to "Do skupiny vás přijali",
        "grp_banned" to "{by}: zablokování ve skupině, {user}", "grp_banned_me" to "Vy: zablokování ve skupině, {user}", "grp_banned_you" to "{by}: zablokování ve skupině, týká se vás",
    )
}
