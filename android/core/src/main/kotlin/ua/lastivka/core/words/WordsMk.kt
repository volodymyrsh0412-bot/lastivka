package ua.lastivka.core.words

import ua.lastivka.core.WordTable

/**
 * Македонски (13). Името не се менува. Минатото време е во аорист („го исклучи“, „го исклучивте“): тој не покажува род.
 * Форми: one (1, 21, 101), other.
 */
object WordsMk : WordTable {
    override fun plural(n: Int) = if (n % 10 == 1 && n % 100 != 11) "one" else "other"
    override val words = mapOf(
        "today" to "денес", "yesterday" to "вчера", "just_now" to "токму сега",
        "min_ago.one" to "пред {n} минута", "min_ago.other" to "пред {n} минути",
        "hour_ago.one" to "пред {n} час", "hour_ago.other" to "пред {n} часа",
        "at_time" to "во {time}", "date_dm" to "{d} {month}", "from" to "од",
        "month_1" to "јануари", "month_2" to "февруари", "month_3" to "март", "month_4" to "април", "month_5" to "мај", "month_6" to "јуни",
        "month_7" to "јули", "month_8" to "август", "month_9" to "септември", "month_10" to "октомври", "month_11" to "ноември", "month_12" to "декември",
        "msg_deleted" to "Пораката е избришана", "kind_voice" to "гласовна порака", "kind_photo" to "фотографија", "kind_video" to "видео", "kind_file" to "датотека",
        "kind_undecryptable" to "не можеше да се дешифрира", "kind_poll" to "анкета", "live_fallback" to "Мојата локација во живо (се освежува). За да ги гледате промените, ажурирајте ја апликацијата Ластівка:", "once_update" to "Фотографија, видео или гласовна порака за еден преглед. За да ја погледнете, ажурирајте ја апликацијата Ластівка.", "once_kind" to "за еден преглед", "once_done" to "погледнато", "hidden_text" to "скриен текст", "kind_todo" to "список на задачи", "todo_update" to "(За да означувате ставки, ажурирајте ја апликацијата Ластівка.)", "kind_location" to "локација на картата", "kind_contact" to "контакт",
        "key_changed" to "Безбедносниот клуч се промени: {name}. Можеби апликацијата е повторно инсталирана или телефонот е нов. Проверете го безбедносниот код.",
        "unknown" to "Непознат човек",
        "not_sent_friends" to "Не е испратено: овој човек прима пораки само од пријатели.",
        "room_dm_from" to "Порака од човек од собата „{room}“.",
        "room_dm_gone" to "Не е испратено: веќе не сте во истата соба.",
        "ttl_off" to "исклучено", "ttl_month" to "1 месец",
        "ttl_weeks.one" to "{n} недела", "ttl_weeks.other" to "{n} недели",
        "ttl_days.one" to "{n} ден", "ttl_days.other" to "{n} дена",
        "ttl_hours.one" to "{n} час", "ttl_hours.other" to "{n} часа",
        "ttl_min.one" to "{n} минута", "ttl_min.other" to "{n} минути",
        "ttl_line_off" to "{who} го исклучи автоматското бришење.", "ttl_line_on" to "{who} го вклучи автоматското бришење. Новите пораки исчезнуваат по ова време: {ttl}.",
        "ttl_me_off" to "Го исклучивте автоматското бришење.", "ttl_me_on" to "Го вклучивте автоматското бришење. Новите пораки исчезнуваат по ова време: {ttl}.",
        "new_topic" to "Нова тема: „{title}“",
        "undecryptable_text" to "Пораката не можеше да се дешифрира.",
        "deleted_account" to "{name} ја избриша сметката.",
        "you_obj" to "вас",
        "grp_created" to "{by} ја создаде групата „{group}“", "grp_created_me" to "Ја создадовте групата „{group}“",
        "grp_added" to "{by} додаде: {users}", "grp_added_me" to "Додадовте: {users}",
        "grp_joined" to "{user} се приклучи преку врска",
        "grp_left" to "{user} излезе од групата", "grp_left_me" to "Излеговте од групата",
        "grp_removed" to "{by} отстрани од групата: {user}", "grp_removed_me" to "Отстранивте од групата: {user}", "grp_removed_you" to "{by} ве отстрани од групата",
        "grp_admin" to "{user} сега е администратор", "grp_admin_you" to "Сега сте администратор",
        "grp_not_admin" to "{user} повеќе не е администратор", "grp_not_admin_you" to "Повеќе не сте администратор",
        "grp_updated" to "{by} ги промени поставките на групата", "grp_updated_me" to "Ги променивте поставките на групата",
        "grp_request" to "{user} бара да се приклучи. Може да одговорите во „Дополнително“ → „Поставки на групата“.",
        "grp_approved" to "{by} прифати: {user}", "grp_approved_me" to "Прифативте: {user}", "grp_approved_you" to "Примени сте во групата",
        "grp_banned" to "{by} блокира во групата: {user}", "grp_banned_me" to "Блокиравте во групата: {user}", "grp_banned_you" to "{by} ве блокира во групата",
    )
}
