package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/** Deutsch. Anrede „du“. Der Name wird nicht gebeugt, die Sätze passen zu jedem Namen. */
object WordsDe : WordTable {
    override fun plural(n: Int) = if (n == 1) "one" else "other"
    override val words = mapOf(
        "today" to "heute", "yesterday" to "gestern", "just_now" to "gerade eben",
        "min_ago.one" to "vor {n} Minute", "min_ago.other" to "vor {n} Minuten",
        "hour_ago.one" to "vor {n} Stunde", "hour_ago.other" to "vor {n} Stunden",
        "at_time" to "um {time}", "date_dm" to "{d}. {month}", "from" to "von",
        "month_1" to "Januar", "month_2" to "Februar", "month_3" to "März", "month_4" to "April", "month_5" to "Mai", "month_6" to "Juni",
        "month_7" to "Juli", "month_8" to "August", "month_9" to "September", "month_10" to "Oktober", "month_11" to "November", "month_12" to "Dezember",
        "msg_deleted" to "Nachricht gelöscht", "kind_voice" to "Sprachnachricht", "kind_photo" to "Foto", "kind_video" to "Video", "kind_file" to "Datei",
        "kind_undecryptable" to "konnte nicht entschlüsselt werden", "kind_poll" to "Umfrage", "live_fallback" to "Mein Live-Standort (wird aktualisiert). Um Änderungen zu sehen, aktualisieren Sie Lastivka:", "once_update" to "Ein Foto, Video oder eine Sprachnachricht zum einmaligen Ansehen. Zum Ansehen aktualisieren Sie Lastivka.", "once_kind" to "einmal ansehen", "once_done" to "angesehen", "hidden_text" to "versteckter Text", "kind_todo" to "Aufgabenliste", "todo_update" to "(Um Punkte abzuhaken, aktualisieren Sie Lastivka.)", "kind_location" to "Ort auf der Karte", "kind_contact" to "Kontakt",
        "key_changed" to "Der Sicherheitsschlüssel von {name} hat sich geändert. Vielleicht wurde die App neu installiert oder es ist ein neues Handy. Prüfe den Sicherheitscode.",
        "unknown" to "Unbekannt",
        "not_sent_friends" to "Nicht gesendet: Diese Person nimmt nur Nachrichten von Freunden an.",
        "room_dm_from" to "Nachricht von einer Person aus dem Raum „{room}“.",
        "room_dm_gone" to "Nicht gesendet: Ihr seid nicht mehr im selben Raum.",
        "ttl_off" to "aus", "ttl_month" to "1 Monat",
        "ttl_weeks.one" to "{n} Woche", "ttl_weeks.other" to "{n} Wochen",
        "ttl_days.one" to "{n} Tag", "ttl_days.other" to "{n} Tage",
        "ttl_hours.one" to "{n} Stunde", "ttl_hours.other" to "{n} Stunden",
        "ttl_min.one" to "{n} Minute", "ttl_min.other" to "{n} Minuten",
        "ttl_line_off" to "{who} hat das automatische Löschen ausgeschaltet.",
        "ttl_line_on" to "{who} hat das automatische Löschen eingeschaltet. Neue Nachrichten verschwinden nach dieser Zeit: {ttl}.",
        "ttl_me_off" to "Du hast das automatische Löschen ausgeschaltet.",
        "ttl_me_on" to "Du hast das automatische Löschen eingeschaltet. Neue Nachrichten verschwinden nach dieser Zeit: {ttl}.",
        "new_topic" to "Neues Thema: „{title}“",
        "undecryptable_text" to "Diese Nachricht konnte nicht entschlüsselt werden.",
        "deleted_account" to "{name} hat das Konto gelöscht.",
        "you_obj" to "dich",
        "grp_created" to "{by} hat die Gruppe „{group}“ erstellt", "grp_created_me" to "Du hast die Gruppe „{group}“ erstellt",
        "grp_added" to "{by} hat {users} hinzugefügt", "grp_added_me" to "Du hast {users} hinzugefügt",
        "grp_joined" to "{user} ist über einen Link beigetreten",
        "grp_left" to "{user} hat die Gruppe verlassen", "grp_left_me" to "Du hast die Gruppe verlassen",
        "grp_removed" to "{by} hat {user} aus der Gruppe entfernt", "grp_removed_me" to "Du hast {user} aus der Gruppe entfernt", "grp_removed_you" to "{by} hat dich aus der Gruppe entfernt",
        "grp_admin" to "{user} hat jetzt Administratorrechte", "grp_admin_you" to "Du hast jetzt Administratorrechte",
        "grp_not_admin" to "{user} hat keine Administratorrechte mehr", "grp_not_admin_you" to "Du hast keine Administratorrechte mehr",
        "grp_updated" to "{by} hat die Gruppeneinstellungen geändert", "grp_updated_me" to "Du hast die Gruppeneinstellungen geändert",
        "grp_request" to "{user} möchte beitreten. Antworten kannst du unter „Mehr“ → „Gruppeneinstellungen“.",
        "grp_approved" to "{by} hat {user} in die Gruppe aufgenommen", "grp_approved_me" to "Du hast {user} in die Gruppe aufgenommen", "grp_approved_you" to "Du wurdest in die Gruppe aufgenommen",
        "grp_banned" to "{by} hat {user} in der Gruppe blockiert", "grp_banned_me" to "Du hast {user} in der Gruppe blockiert", "grp_banned_you" to "{by} hat dich in der Gruppe blockiert",
    )
}
