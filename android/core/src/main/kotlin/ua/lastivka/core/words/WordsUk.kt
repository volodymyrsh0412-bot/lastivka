package ua.lastivka.core.words

import ua.lastivka.core.WordTable
import ua.lastivka.core.slavicPlural

/** Українська: речення точно такі, як були до 11.6. */
object WordsUk : WordTable {
    override fun plural(n: Int) = slavicPlural(n)
    override val words = mapOf(
        "today" to "сьогодні", "yesterday" to "вчора", "just_now" to "щойно",
        "min_ago.one" to "{n} хвилину тому", "min_ago.few" to "{n} хвилини тому", "min_ago.many" to "{n} хвилин тому",
        "hour_ago.one" to "{n} годину тому", "hour_ago.few" to "{n} години тому", "hour_ago.many" to "{n} годин тому",
        "at_time" to "о {time}", "date_dm" to "{d} {month}", "from" to "від",
        "month_1" to "січня", "month_2" to "лютого", "month_3" to "березня", "month_4" to "квітня", "month_5" to "травня", "month_6" to "червня",
        "month_7" to "липня", "month_8" to "серпня", "month_9" to "вересня", "month_10" to "жовтня", "month_11" to "листопада", "month_12" to "грудня",
        "msg_deleted" to "Повідомлення видалено", "kind_voice" to "голосове", "kind_photo" to "фото", "kind_video" to "відео", "kind_file" to "файл",
        "kind_undecryptable" to "не вдалося розшифрувати", "kind_poll" to "опитування", "live_fallback" to "Моє місце наживо (оновлюється). Щоб бачити зміни, оновіть Ластівку:", "once_update" to "Фото, відео чи голосове на один перегляд. Щоб переглянути, оновіть Ластівку.", "once_kind" to "на один перегляд", "once_done" to "переглянуто", "hidden_text" to "схований текст", "kind_todo" to "список справ", "todo_update" to "(Щоб позначати пункти, оновіть Ластівку.)", "kind_location" to "місце на мапі", "kind_contact" to "контакт",
        "key_changed" to "Ключ безпеки змінився. Можливо, {name} перевстановив програму або має новий телефон. Перевірте код безпеки.",
        "unknown" to "Невідомий",
        "not_sent_friends" to "Не надіслано: ця людина приймає повідомлення лише від друзів.",
        "room_dm_from" to "Повідомлення від людини з кімнати «{room}».",
        "room_dm_gone" to "Не надіслано: ви вже не в одній кімнаті.",
        "ttl_off" to "вимкнено", "ttl_month" to "1 місяць", "ttl_weeks.other" to "{n} тижн.", "ttl_days.other" to "{n} дн.", "ttl_hours.other" to "{n} год.", "ttl_min.other" to "{n} хв.",
        "ttl_line_off" to "{who} вимкнув автовидалення.", "ttl_line_on" to "{who} увімкнув автовидалення: нові повідомлення зникнуть через {ttl}.",
        "ttl_me_off" to "Ви вимкнули автовидалення.", "ttl_me_on" to "Ви увімкнули автовидалення: нові повідомлення зникнуть через {ttl}.",
        "new_topic" to "Нова тема: «{title}»",
        "undecryptable_text" to "Повідомлення не вдалося розшифрувати.",
        "deleted_account" to "{name} видалив акаунт.",
        "you_obj" to "вас",
        "grp_created" to "{by} створив групу «{group}»", "grp_created_me" to "Ви створили групу «{group}»",
        "grp_added" to "{by} додав {users}", "grp_added_me" to "Ви додали {users}",
        "grp_joined" to "{user} приєднався за посиланням",
        "grp_left" to "{user} вийшов з групи", "grp_left_me" to "Ви вийшли з групи",
        "grp_removed" to "{by} видалив {user} з групи", "grp_removed_me" to "Ви видалили {user} з групи", "grp_removed_you" to "{by} видалив вас з групи",
        "grp_admin" to "{user} тепер адміністратор", "grp_admin_you" to "вас тепер адміністратор",
        "grp_not_admin" to "{user} більше не адміністратор", "grp_not_admin_you" to "вас більше не адміністратор",
        "grp_updated" to "{by} змінив налаштування групи", "grp_updated_me" to "Ви змінили налаштування групи",
        "grp_request" to "{user} просить приєднатися. Відповісти можна в «Додатково» → «Налаштування групи».",
        "grp_approved" to "{by} прийняв {user}", "grp_approved_me" to "Ви прийняли {user}", "grp_approved_you" to "Вас прийняли в групу",
        "grp_banned" to "{by} заблокував {user} у групі", "grp_banned_me" to "Ви заблокували {user} у групі", "grp_banned_you" to "{by} заблокував вас у групі",
    )
}
