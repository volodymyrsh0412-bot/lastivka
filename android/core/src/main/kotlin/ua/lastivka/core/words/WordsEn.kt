package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/** Англійська: речення точно такі, як були до 11.6. Запасна мова, коли вибраною мовою речення немає. */
object WordsEn : WordTable {
    override fun plural(n: Int) = if (n == 1) "one" else "other"
    override val words = mapOf(
        "today" to "today", "yesterday" to "yesterday", "just_now" to "just now",
        "min_ago.one" to "{n} minute ago", "min_ago.other" to "{n} minutes ago",
        "hour_ago.one" to "{n} hour ago", "hour_ago.other" to "{n} hours ago",
        "at_time" to "at {time}", "date_dm" to "{d} {month}", "from" to "from",
        "month_1" to "January", "month_2" to "February", "month_3" to "March", "month_4" to "April", "month_5" to "May", "month_6" to "June",
        "month_7" to "July", "month_8" to "August", "month_9" to "September", "month_10" to "October", "month_11" to "November", "month_12" to "December",
        "msg_deleted" to "Message deleted", "kind_voice" to "voice message", "kind_photo" to "photo", "kind_video" to "video", "kind_file" to "file",
        "kind_undecryptable" to "could not be decrypted", "kind_poll" to "poll", "live_fallback" to "My live location (updating). To see changes, update Lastivka:", "once_update" to "A view-once photo, video or voice message. To view it, update Lastivka.", "once_kind" to "view once", "once_done" to "viewed", "hidden_text" to "hidden text", "kind_todo" to "to-do list", "todo_update" to "(To tick items, update Lastivka.)", "kind_location" to "place on the map", "kind_contact" to "contact",
        "key_changed" to "The safety key has changed. {name} may have reinstalled the app or has a new phone. Check the safety code.",
        "unknown" to "Unknown",
        "not_sent_friends" to "Not sent: this person accepts messages only from friends.",
        "room_dm_from" to "Message from a person in the room “{room}”.",
        "room_dm_gone" to "Not sent: you are no longer in the same room.",
        "ttl_off" to "off", "ttl_month" to "1 month", "ttl_weeks.other" to "{n} wk.", "ttl_days.other" to "{n} days", "ttl_hours.other" to "{n} h.", "ttl_min.other" to "{n} min.",
        "ttl_line_off" to "{who} turned off auto-delete.", "ttl_line_on" to "{who} turned on auto-delete: new messages disappear after {ttl}.",
        "ttl_me_off" to "You turned off auto-delete.", "ttl_me_on" to "You turned on auto-delete: new messages disappear after {ttl}.",
        "new_topic" to "New topic: “{title}”",
        "undecryptable_text" to "This message could not be decrypted.",
        "deleted_account" to "{name} deleted the account.",
        "you_obj" to "you",
        "grp_created" to "{by} created the group «{group}»", "grp_created_me" to "You created the group «{group}»",
        "grp_added" to "{by} added {users}", "grp_added_me" to "You added {users}",
        "grp_joined" to "{user} joined by link",
        "grp_left" to "{user} left the group", "grp_left_me" to "You left the group",
        "grp_removed" to "{by} removed {user} from the group", "grp_removed_me" to "You removed {user} from the group", "grp_removed_you" to "{by} removed you from the group",
        "grp_admin" to "{user} is now an administrator", "grp_admin_you" to "You are now an administrator",
        "grp_not_admin" to "{user} is no longer an administrator", "grp_not_admin_you" to "You are no longer an administrator",
        "grp_updated" to "{by} changed the group settings", "grp_updated_me" to "You changed the group settings",
        "grp_request" to "{user} asks to join. You can answer in More → Group settings.",
        "grp_approved" to "{by} accepted {user}", "grp_approved_me" to "You accepted {user}", "grp_approved_you" to "You were accepted into the group",
        "grp_banned" to "{by} blocked {user} in the group", "grp_banned_me" to "You blocked {user} in the group", "grp_banned_you" to "{by} blocked you in the group",
    )
}
