package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Hrvatski (13). Ime se ne sklanja i spol ne znamo, pa rečenice o trećoj osobi bez prošlog vremena:
 * „{who}: automatsko brisanje je isključeno“. Persiranje u prošlom vremenu ima množinu („Isključili ste“).
 * Oblici: one (1, 21, 101), few (2–4, 22–24), other.
 */
object WordsHr : WordTable {
    override fun plural(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 1 && m100 != 11 -> "one"
            m10 in 2..4 && m100 !in 12..14 -> "few"
            else -> "other"
        }
    }
    override val words = mapOf(
        "today" to "danas", "yesterday" to "jučer", "just_now" to "upravo sada",
        "min_ago.one" to "prije {n} minutu", "min_ago.few" to "prije {n} minute", "min_ago.other" to "prije {n} minuta",
        "hour_ago.one" to "prije {n} sat", "hour_ago.few" to "prije {n} sata", "hour_ago.other" to "prije {n} sati",
        "at_time" to "u {time}", "date_dm" to "{d}. {month}", "from" to "od",
        "month_1" to "siječnja", "month_2" to "veljače", "month_3" to "ožujka", "month_4" to "travnja", "month_5" to "svibnja", "month_6" to "lipnja",
        "month_7" to "srpnja", "month_8" to "kolovoza", "month_9" to "rujna", "month_10" to "listopada", "month_11" to "studenoga", "month_12" to "prosinca",
        "msg_deleted" to "Poruka je izbrisana", "kind_voice" to "glasovna poruka", "kind_photo" to "fotografija", "kind_video" to "videozapis", "kind_file" to "datoteka",
        "kind_undecryptable" to "nije bilo moguće dešifrirati", "kind_poll" to "anketa", "live_fallback" to "Moja lokacija uživo (osvježava se). Da vidite promjene, ažurirajte aplikaciju Ластівка:", "once_update" to "Fotografija, videozapis ili glasovna poruka za jedan pregled. Da biste pogledali, ažurirajte aplikaciju Ластівка.", "once_kind" to "za jedan pregled", "once_done" to "pogledano", "hidden_text" to "skriveni tekst", "kind_todo" to "popis zadataka", "todo_update" to "(Da označavate stavke, ažurirajte aplikaciju Ластівка.)", "kind_location" to "lokacija na karti", "kind_contact" to "kontakt",
        "key_changed" to "Sigurnosni ključ se promijenio: {name}. Možda je aplikacija ponovno instalirana ili je telefon novi. Provjerite sigurnosni kod.",
        "unknown" to "Nepoznata osoba",
        "not_sent_friends" to "Nije poslano: ta osoba prima poruke samo od prijatelja.",
        "room_dm_from" to "Poruka osobe iz sobe „{room}”.",
        "room_dm_gone" to "Nije poslano: više niste u istoj sobi.",
        "ttl_off" to "isključeno", "ttl_month" to "1 mjesec",
        "ttl_weeks.one" to "{n} tjedan", "ttl_weeks.few" to "{n} tjedna", "ttl_weeks.other" to "{n} tjedana",
        "ttl_days.one" to "{n} dan", "ttl_days.few" to "{n} dana", "ttl_days.other" to "{n} dana",
        "ttl_hours.one" to "{n} sat", "ttl_hours.few" to "{n} sata", "ttl_hours.other" to "{n} sati",
        "ttl_min.one" to "{n} minuta", "ttl_min.few" to "{n} minute", "ttl_min.other" to "{n} minuta",
        "ttl_line_off" to "{who}: automatsko brisanje je isključeno.", "ttl_line_on" to "{who}: automatsko brisanje je uključeno. Nove poruke nestaju nakon ovog vremena: {ttl}.",
        "ttl_me_off" to "Isključili ste automatsko brisanje.", "ttl_me_on" to "Uključili ste automatsko brisanje. Nove poruke nestaju nakon ovog vremena: {ttl}.",
        "new_topic" to "Nova tema: „{title}”",
        "undecryptable_text" to "Poruku nije bilo moguće dešifrirati.",
        "deleted_account" to "{name}: račun je izbrisan.",
        "you_obj" to "vas",
        "grp_created" to "{by}: stvorena grupa „{group}”", "grp_created_me" to "Stvorili ste grupu „{group}”",
        "grp_added" to "{by}: novi članovi {users}", "grp_added_me" to "Dodali ste {users}",
        "grp_joined" to "{user}: ulazak putem poveznice",
        "grp_left" to "{user}: izlazak iz grupe", "grp_left_me" to "Izašli ste iz grupe",
        "grp_removed" to "{by}: uklanjanje iz grupe, {user}", "grp_removed_me" to "Iz grupe ste uklonili {user}", "grp_removed_you" to "{by}: uklanjanje iz grupe, odnosi se na vas",
        "grp_admin" to "{user}: sada administrator", "grp_admin_you" to "Sada imate administratorska prava",
        "grp_not_admin" to "{user}: više nije administrator", "grp_not_admin_you" to "Više nemate administratorska prava",
        "grp_updated" to "{by}: postavke grupe su promijenjene", "grp_updated_me" to "Promijenili ste postavke grupe",
        "grp_request" to "{user} traži ulazak. Odgovoriti možete u „Dodatno” → „Postavke grupe”.",
        "grp_approved" to "{by}: primanje u grupu, {user}", "grp_approved_me" to "Primili ste {user}", "grp_approved_you" to "Primljeni ste u grupu",
        "grp_banned" to "{by}: blokiranje u grupi, {user}", "grp_banned_me" to "U grupi ste blokirali {user}", "grp_banned_you" to "{by}: blokiranje u grupi, odnosi se na vas",
    )
}
