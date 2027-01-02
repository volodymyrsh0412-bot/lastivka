package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Polski. Czas przeszły w polskim zależy od płci, a imienia nie odmieniamy, dlatego zdania są zbudowane
 * bez rodzaju: „Użytkownik {by} …”, formy bezosobowe („Dodano”) albo dwukropek.
 */
object WordsPl : WordTable {
    override fun plural(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            n == 1 -> "one"
            m10 in 2..4 && m100 !in 12..14 -> "few"
            else -> "many"
        }
    }
    override val words = mapOf(
        "today" to "dzisiaj", "yesterday" to "wczoraj", "just_now" to "przed chwilą",
        "min_ago.one" to "{n} minutę temu", "min_ago.few" to "{n} minuty temu", "min_ago.many" to "{n} minut temu",
        "hour_ago.one" to "{n} godzinę temu", "hour_ago.few" to "{n} godziny temu", "hour_ago.many" to "{n} godzin temu",
        "at_time" to "o {time}", "date_dm" to "{d} {month}", "from" to "od",
        "month_1" to "stycznia", "month_2" to "lutego", "month_3" to "marca", "month_4" to "kwietnia", "month_5" to "maja", "month_6" to "czerwca",
        "month_7" to "lipca", "month_8" to "sierpnia", "month_9" to "września", "month_10" to "października", "month_11" to "listopada", "month_12" to "grudnia",
        "msg_deleted" to "Wiadomość usunięta", "kind_voice" to "wiadomość głosowa", "kind_photo" to "zdjęcie", "kind_video" to "wideo", "kind_file" to "plik",
        "kind_undecryptable" to "nie udało się odszyfrować", "kind_poll" to "ankieta", "live_fallback" to "Moje miejsce na żywo (aktualizowane). Aby widzieć zmiany, zaktualizuj aplikację Ластівка:", "once_update" to "Zdjęcie, wideo lub głosowa do jednorazowego wyświetlenia. Aby zobaczyć, zaktualizuj aplikację Ластівка.", "once_kind" to "do jednorazowego wyświetlenia", "once_done" to "wyświetlono", "hidden_text" to "ukryty tekst", "kind_todo" to "lista zadań", "todo_update" to "(Aby zaznaczać punkty, zaktualizuj aplikację Ластівка.)", "kind_location" to "miejsce na mapie", "kind_contact" to "kontakt",
        "key_changed" to "Klucz bezpieczeństwa użytkownika {name} się zmienił. Możliwe, że aplikacja została zainstalowana ponownie albo to nowy telefon. Sprawdź kod bezpieczeństwa.",
        "unknown" to "Nieznana osoba",
        "not_sent_friends" to "Nie wysłano: ta osoba przyjmuje wiadomości tylko od znajomych.",
        "room_dm_from" to "Wiadomość od osoby z pokoju „{room}”.",
        "room_dm_gone" to "Nie wysłano: nie jesteście już w jednym pokoju.",
        "ttl_off" to "wyłączone", "ttl_month" to "1 miesiąc",
        "ttl_weeks.one" to "{n} tydzień", "ttl_weeks.few" to "{n} tygodnie", "ttl_weeks.many" to "{n} tygodni",
        "ttl_days.one" to "{n} dzień", "ttl_days.few" to "{n} dni", "ttl_days.many" to "{n} dni",
        "ttl_hours.one" to "{n} godzina", "ttl_hours.few" to "{n} godziny", "ttl_hours.many" to "{n} godzin",
        "ttl_min.one" to "{n} minuta", "ttl_min.few" to "{n} minuty", "ttl_min.many" to "{n} minut",
        "ttl_line_off" to "Użytkownik {who} wyłączył automatyczne usuwanie.",
        "ttl_line_on" to "Użytkownik {who} włączył automatyczne usuwanie. Nowe wiadomości znikną po upływie czasu: {ttl}.",
        "ttl_me_off" to "Wyłączono automatyczne usuwanie.",
        "ttl_me_on" to "Włączono automatyczne usuwanie. Nowe wiadomości znikną po upływie czasu: {ttl}.",
        "new_topic" to "Nowy temat: „{title}”",
        "undecryptable_text" to "Nie udało się odszyfrować wiadomości.",
        "deleted_account" to "Użytkownik {name} usunął konto.",
        "you_obj" to "ciebie",
        "grp_created" to "Użytkownik {by} utworzył grupę „{group}”", "grp_created_me" to "Utworzono grupę „{group}”",
        "grp_added" to "Użytkownik {by} dodał: {users}", "grp_added_me" to "Dodano: {users}",
        "grp_joined" to "Użytkownik {user} dołączył przez link",
        "grp_left" to "Użytkownik {user} opuścił grupę", "grp_left_me" to "Nie jesteś już w tej grupie",
        "grp_removed" to "Użytkownik {by} usunął z grupy: {user}", "grp_removed_me" to "Usunięto z grupy: {user}", "grp_removed_you" to "Użytkownik {by} usunął cię z grupy",
        "grp_admin" to "Użytkownik {user} jest teraz administratorem", "grp_admin_you" to "Jesteś teraz administratorem",
        "grp_not_admin" to "Użytkownik {user} nie jest już administratorem", "grp_not_admin_you" to "Nie jesteś już administratorem",
        "grp_updated" to "Użytkownik {by} zmienił ustawienia grupy", "grp_updated_me" to "Zmieniono ustawienia grupy",
        "grp_request" to "Użytkownik {user} prosi o dołączenie. Odpowiedzieć można w „Więcej” → „Ustawienia grupy”.",
        "grp_approved" to "Użytkownik {by} przyjął do grupy: {user}", "grp_approved_me" to "Przyjęto do grupy: {user}", "grp_approved_you" to "Przyjęto cię do grupy",
        "grp_banned" to "Użytkownik {by} zablokował w grupie: {user}", "grp_banned_me" to "Zablokowano w grupie: {user}", "grp_banned_you" to "Użytkownik {by} zablokował cię w grupie",
    )
}
