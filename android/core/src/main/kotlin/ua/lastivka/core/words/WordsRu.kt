package ua.lastivka.core.words

import ua.lastivka.core.WordTable
import ua.lastivka.core.slavicPlural

/** Російська: речення точно такі, як були до 11.6. */
object WordsRu : WordTable {
    override fun plural(n: Int) = slavicPlural(n)
    override val words = mapOf(
        "today" to "сегодня", "yesterday" to "вчера", "just_now" to "только что",
        "min_ago.one" to "{n} минуту назад", "min_ago.few" to "{n} минуты назад", "min_ago.many" to "{n} минут назад",
        "hour_ago.one" to "{n} час назад", "hour_ago.few" to "{n} часа назад", "hour_ago.many" to "{n} часов назад",
        "at_time" to "в {time}", "date_dm" to "{d} {month}", "from" to "от",
        "month_1" to "января", "month_2" to "февраля", "month_3" to "марта", "month_4" to "апреля", "month_5" to "мая", "month_6" to "июня",
        "month_7" to "июля", "month_8" to "августа", "month_9" to "сентября", "month_10" to "октября", "month_11" to "ноября", "month_12" to "декабря",
        "msg_deleted" to "Сообщение удалено", "kind_voice" to "голосовое", "kind_photo" to "фото", "kind_video" to "видео", "kind_file" to "файл",
        "kind_undecryptable" to "не удалось расшифровать", "kind_poll" to "опрос", "live_fallback" to "Моё место онлайн (обновляется). Чтобы видеть изменения, обновите Ласточку:", "once_update" to "Фото, видео или голосовое на один просмотр. Чтобы посмотреть, обновите Ласточку.", "once_kind" to "на один просмотр", "once_done" to "просмотрено", "hidden_text" to "скрытый текст", "kind_todo" to "список дел", "todo_update" to "(Чтобы отмечать пункты, обновите Ласточку.)", "kind_location" to "место на карте", "kind_contact" to "контакт",
        "key_changed" to "Ключ безопасности изменился. Возможно, {name} переустановил приложение или имеет новый телефон. Проверьте код безопасности.",
        "unknown" to "Неизвестный",
        "not_sent_friends" to "Не отправлено: этот человек принимает сообщения только от друзей.",
        "room_dm_from" to "Сообщение от человека из комнаты «{room}».",
        "room_dm_gone" to "Не отправлено: вы уже не в одной комнате.",
        "ttl_off" to "выключено", "ttl_month" to "1 месяц", "ttl_weeks.other" to "{n} нед.", "ttl_days.other" to "{n} дн.", "ttl_hours.other" to "{n} ч.", "ttl_min.other" to "{n} мин.",
        "ttl_line_off" to "{who} выключил автоудаление.", "ttl_line_on" to "{who} включил автоудаление: новые сообщения исчезнут через {ttl}.",
        "ttl_me_off" to "Вы выключили автоудаление.", "ttl_me_on" to "Вы включили автоудаление: новые сообщения исчезнут через {ttl}.",
        "new_topic" to "Новая тема: «{title}»",
        "undecryptable_text" to "Сообщение не удалось расшифровать.",
        "deleted_account" to "{name} удалил аккаунт.",
        "you_obj" to "вас",
        "grp_created" to "{by} создал группу «{group}»", "grp_created_me" to "Вы создали группу «{group}»",
        "grp_added" to "{by} добавил {users}", "grp_added_me" to "Вы добавили {users}",
        "grp_joined" to "{user} присоединился по ссылке",
        "grp_left" to "{user} вышел из группы", "grp_left_me" to "Вы вышли из группы",
        "grp_removed" to "{by} удалил {user} из группы", "grp_removed_me" to "Вы удалили {user} из группы", "grp_removed_you" to "{by} удалил вас из группы",
        "grp_admin" to "{user} теперь администратор", "grp_admin_you" to "вас теперь администратор",
        "grp_not_admin" to "{user} больше не администратор", "grp_not_admin_you" to "вас больше не администратор",
        "grp_updated" to "{by} изменил настройки группы", "grp_updated_me" to "Вы изменили настройки группы",
        "grp_request" to "{user} просит присоединиться. Ответить можно в «Дополнительно» → «Настройки группы».",
        "grp_approved" to "{by} принял {user}", "grp_approved_me" to "Вы приняли {user}", "grp_approved_you" to "Вас приняли в группу",
        "grp_banned" to "{by} заблокировал {user} в группе", "grp_banned_me" to "Вы заблокировали {user} в группе", "grp_banned_you" to "{by} заблокировал вас в группе",
    )
}
