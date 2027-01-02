package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Slovenčina (13). Meno sa neskloňuje a rod nepoznáme, preto vety o tretej osobe bez minulého času:
 * „{who}: automatické mazanie je vypnuté“. Vykanie má v minulom čase množný tvar („Vypli ste“), ten rod neprezrádza.
 * Tvary: one (1), few (2–4), other; many len pre zlomky, pri celých číslach sa nepoužije.
 */
object WordsSk : WordTable {
    override fun plural(n: Int) = when (n) { 1 -> "one"; in 2..4 -> "few"; else -> "other" }
    override val words = mapOf(
        "today" to "dnes", "yesterday" to "včera", "just_now" to "práve teraz",
        "min_ago.one" to "pred {n} minútou", "min_ago.few" to "pred {n} minútami", "min_ago.other" to "pred {n} minútami",
        "hour_ago.one" to "pred {n} hodinou", "hour_ago.few" to "pred {n} hodinami", "hour_ago.other" to "pred {n} hodinami",
        "at_time" to "o {time}", "date_dm" to "{d}. {month}", "from" to "od",
        "month_1" to "januára", "month_2" to "februára", "month_3" to "marca", "month_4" to "apríla", "month_5" to "mája", "month_6" to "júna",
        "month_7" to "júla", "month_8" to "augusta", "month_9" to "septembra", "month_10" to "októbra", "month_11" to "novembra", "month_12" to "decembra",
        "msg_deleted" to "Správa je odstránená", "kind_voice" to "hlasová správa", "kind_photo" to "fotka", "kind_video" to "video", "kind_file" to "súbor",
        "kind_undecryptable" to "nepodarilo sa dešifrovať", "kind_poll" to "anketa", "live_fallback" to "Moja živá poloha (obnovuje sa). Na zobrazenie zmien aktualizujte aplikáciu Ластівка:", "once_update" to "Fotka, video alebo hlasová správa na jedno zobrazenie. Na zobrazenie aktualizujte aplikáciu Ластівка.", "once_kind" to "na jedno zobrazenie", "once_done" to "zobrazené", "hidden_text" to "skrytý text", "kind_todo" to "zoznam úloh", "todo_update" to "(Na označovanie položiek aktualizujte aplikáciu Ластівка.)", "kind_location" to "poloha na mape", "kind_contact" to "kontakt",
        "key_changed" to "Bezpečnostný kľúč sa zmenil: {name}. Možno bola aplikácia preinštalovaná alebo je telefón nový. Overte bezpečnostný kód.",
        "unknown" to "Neznámy človek",
        "not_sent_friends" to "Neodoslané: tento človek prijíma správy len od priateľov.",
        "room_dm_from" to "Správa od človeka z miestnosti „{room}“.",
        "room_dm_gone" to "Neodoslané: už nie ste v rovnakej miestnosti.",
        "ttl_off" to "vypnuté", "ttl_month" to "1 mesiac",
        "ttl_weeks.one" to "{n} týždeň", "ttl_weeks.few" to "{n} týždne", "ttl_weeks.other" to "{n} týždňov",
        "ttl_days.one" to "{n} deň", "ttl_days.few" to "{n} dni", "ttl_days.other" to "{n} dní",
        "ttl_hours.one" to "{n} hodina", "ttl_hours.few" to "{n} hodiny", "ttl_hours.other" to "{n} hodín",
        "ttl_min.one" to "{n} minúta", "ttl_min.few" to "{n} minúty", "ttl_min.other" to "{n} minút",
        "ttl_line_off" to "{who}: automatické mazanie je vypnuté.", "ttl_line_on" to "{who}: automatické mazanie je zapnuté. Nové správy zmiznú po tomto čase: {ttl}.",
        "ttl_me_off" to "Vypli ste automatické mazanie.", "ttl_me_on" to "Zapli ste automatické mazanie. Nové správy zmiznú po tomto čase: {ttl}.",
        "new_topic" to "Nová téma: „{title}“",
        "undecryptable_text" to "Správu sa nepodarilo dešifrovať.",
        "deleted_account" to "{name}: účet je odstránený.",
        "you_obj" to "vás",
        "grp_created" to "{by}: vytvorená skupina „{group}“", "grp_created_me" to "Vytvorili ste skupinu „{group}“",
        "grp_added" to "{by}: noví členovia {users}", "grp_added_me" to "Pridali ste {users}",
        "grp_joined" to "{user}: vstup cez odkaz",
        "grp_left" to "{user}: odchod zo skupiny", "grp_left_me" to "Odišli ste zo skupiny",
        "grp_removed" to "{by}: odstránenie zo skupiny, {user}", "grp_removed_me" to "Odstránili ste zo skupiny {user}", "grp_removed_you" to "{by}: odstránenie zo skupiny, týka sa vás",
        "grp_admin" to "{user} je teraz správca", "grp_admin_you" to "Teraz ste správca",
        "grp_not_admin" to "{user} už nie je správca", "grp_not_admin_you" to "Už nie ste správca",
        "grp_updated" to "{by}: nastavenia skupiny sa zmenili", "grp_updated_me" to "Zmenili ste nastavenia skupiny",
        "grp_request" to "{user} žiada o vstup. Odpovedať môžete v „Navyše“ → „Nastavenia skupiny“.",
        "grp_approved" to "{by}: prijatie do skupiny, {user}", "grp_approved_me" to "Prijali ste {user}", "grp_approved_you" to "Do skupiny vás prijali",
        "grp_banned" to "{by}: zablokovanie v skupine, {user}", "grp_banned_me" to "Zablokovali ste v skupine {user}", "grp_banned_you" to "{by}: zablokovanie v skupine, týka sa vás",
    )
}
