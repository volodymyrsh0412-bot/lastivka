package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Lietuvių (13). Būtasis laikas lietuvių kalboje neturi giminės, todėl „{who} išjungė …“ tinka bet kokiam vardui.
 * Skaičių formos: one (1, 21, 31…), few (2–9, 22–29…), other (0, 10–20, 30…).
 */
object WordsLt : WordTable {
    override fun plural(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 1 && m100 !in 11..19 -> "one"
            m10 in 2..9 && m100 !in 11..19 -> "few"
            else -> "other"
        }
    }
    override val words = mapOf(
        "today" to "šiandien", "yesterday" to "vakar", "just_now" to "ką tik",
        "min_ago.one" to "prieš {n} minutę", "min_ago.few" to "prieš {n} minutes", "min_ago.other" to "prieš {n} minučių",
        "hour_ago.one" to "prieš {n} valandą", "hour_ago.few" to "prieš {n} valandas", "hour_ago.other" to "prieš {n} valandų",
        "at_time" to "{time}", "date_dm" to "{month} {d}", "from" to "nuo",
        "month_1" to "sausio", "month_2" to "vasario", "month_3" to "kovo", "month_4" to "balandžio", "month_5" to "gegužės", "month_6" to "birželio",
        "month_7" to "liepos", "month_8" to "rugpjūčio", "month_9" to "rugsėjo", "month_10" to "spalio", "month_11" to "lapkričio", "month_12" to "gruodžio",
        "msg_deleted" to "Žinutė ištrinta", "kind_voice" to "balso žinutė", "kind_photo" to "nuotrauka", "kind_video" to "vaizdo įrašas", "kind_file" to "failas",
        "kind_undecryptable" to "nepavyko iššifruoti", "kind_poll" to "apklausa", "live_fallback" to "Mano vieta realiuoju laiku (atnaujinama). Kad matytumėte pokyčius, atnaujinkite programą Ластівка:", "once_update" to "Nuotrauka, vaizdo įrašas arba balso žinutė vienai peržiūrai. Kad peržiūrėtumėte, atnaujinkite programą Ластівка.", "once_kind" to "vienai peržiūrai", "once_done" to "peržiūrėta", "hidden_text" to "paslėptas tekstas", "kind_todo" to "darbų sąrašas", "todo_update" to "(Kad galėtumėte žymėti punktus, atnaujinkite programą Ластівка.)", "kind_location" to "vieta žemėlapyje", "kind_contact" to "kontaktas",
        "key_changed" to "Saugos raktas pasikeitė: {name}. Galbūt programa įdiegta iš naujo arba telefonas naujas. Patikrinkite saugos kodą.",
        "unknown" to "Nežinomas žmogus",
        "not_sent_friends" to "Neišsiųsta: šis žmogus priima žinutes tik iš draugų.",
        "room_dm_from" to "Žinutė nuo žmogaus iš kambario „{room}“.",
        "room_dm_gone" to "Neišsiųsta: jūs jau nesate viename kambaryje.",
        "ttl_off" to "išjungta", "ttl_month" to "1 mėnuo",
        "ttl_weeks.one" to "{n} savaitė", "ttl_weeks.few" to "{n} savaitės", "ttl_weeks.other" to "{n} savaičių",
        "ttl_days.one" to "{n} diena", "ttl_days.few" to "{n} dienos", "ttl_days.other" to "{n} dienų",
        "ttl_hours.one" to "{n} valanda", "ttl_hours.few" to "{n} valandos", "ttl_hours.other" to "{n} valandų",
        "ttl_min.one" to "{n} minutė", "ttl_min.few" to "{n} minutės", "ttl_min.other" to "{n} minučių",
        "ttl_line_off" to "{who} išjungė automatinį trynimą.", "ttl_line_on" to "{who} įjungė automatinį trynimą. Naujos žinutės išnyks praėjus šiam laikui: {ttl}.",
        "ttl_me_off" to "Išjungėte automatinį trynimą.", "ttl_me_on" to "Įjungėte automatinį trynimą. Naujos žinutės išnyks praėjus šiam laikui: {ttl}.",
        "new_topic" to "Nauja tema: „{title}“",
        "undecryptable_text" to "Žinutės iššifruoti nepavyko.",
        "deleted_account" to "{name} ištrynė paskyrą.",
        "you_obj" to "jus",
        "grp_created" to "{by} sukūrė grupę „{group}“", "grp_created_me" to "Sukūrėte grupę „{group}“",
        "grp_added" to "{by} pridėjo: {users}", "grp_added_me" to "Pridėjote: {users}",
        "grp_joined" to "{user} prisijungė pagal nuorodą",
        "grp_left" to "{user} išėjo iš grupės", "grp_left_me" to "Išėjote iš grupės",
        "grp_removed" to "{by} pašalino iš grupės: {user}", "grp_removed_me" to "Pašalinote iš grupės: {user}", "grp_removed_you" to "{by} pašalino jus iš grupės",
        "grp_admin" to "{user} dabar administratorius", "grp_admin_you" to "Dabar esate administratorius",
        "grp_not_admin" to "{user} nebe administratorius", "grp_not_admin_you" to "Nebesate administratorius",
        "grp_updated" to "{by} pakeitė grupės nustatymus", "grp_updated_me" to "Pakeitėte grupės nustatymus",
        "grp_request" to "{user} prašo prisijungti. Atsakyti galima skiltyje „Papildomai“ → „Grupės nustatymai“.",
        "grp_approved" to "{by} priėmė: {user}", "grp_approved_me" to "Priėmėte: {user}", "grp_approved_you" to "Jus priėmė į grupę",
        "grp_banned" to "{by} užblokavo grupėje: {user}", "grp_banned_me" to "Užblokavote grupėje: {user}", "grp_banned_you" to "{by} užblokavo jus grupėje",
    )
}
