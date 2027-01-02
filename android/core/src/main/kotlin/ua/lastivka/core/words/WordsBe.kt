package ua.lastivka.core.words

import ua.lastivka.core.WordTable
import ua.lastivka.core.slavicPlural

/**
 * Беларуская (13). Імя не скланяецца і род невядомы, таму сказы без прошлага часу пра асобу:
 * «{who}: аўтавыдаленне выключана», «Дадалі: …».
 */
object WordsBe : WordTable {
    override fun plural(n: Int) = slavicPlural(n)
    override val words = mapOf(
        "today" to "сёння", "yesterday" to "учора", "just_now" to "толькі што",
        "min_ago.one" to "{n} хвіліну таму", "min_ago.few" to "{n} хвіліны таму", "min_ago.many" to "{n} хвілін таму",
        "hour_ago.one" to "{n} гадзіну таму", "hour_ago.few" to "{n} гадзіны таму", "hour_ago.many" to "{n} гадзін таму",
        "at_time" to "а {time}", "date_dm" to "{d} {month}", "from" to "ад",
        "month_1" to "студзеня", "month_2" to "лютага", "month_3" to "сакавіка", "month_4" to "красавіка", "month_5" to "мая", "month_6" to "чэрвеня",
        "month_7" to "ліпеня", "month_8" to "жніўня", "month_9" to "верасня", "month_10" to "кастрычніка", "month_11" to "лістапада", "month_12" to "снежня",
        "msg_deleted" to "Паведамленне выдалена", "kind_voice" to "галасавое", "kind_photo" to "фота", "kind_video" to "відэа", "kind_file" to "файл",
        "kind_undecryptable" to "не ўдалося расшыфраваць", "kind_poll" to "апытанне", "live_fallback" to "Маё месца ў жывым часе (абнаўляецца). Каб бачыць змены, абнавіце праграму Ластівка:", "once_update" to "Фота, відэа ці галасавое на адзін прагляд. Каб праглядзець, абнавіце праграму Ластівка.", "once_kind" to "на адзін прагляд", "once_done" to "прагледжана", "hidden_text" to "схаваны тэкст", "kind_todo" to "спіс спраў", "todo_update" to "(Каб пазначаць пункты, абнавіце праграму Ластівка.)", "kind_location" to "месца на карце", "kind_contact" to "кантакт",
        "key_changed" to "Ключ бяспекі змяніўся: {name}. Магчыма, праграму пераўсталявалі або тэлефон новы. Праверце код бяспекі.",
        "unknown" to "Невядомы чалавек",
        "not_sent_friends" to "Не адпраўлена: гэты чалавек прымае паведамленні толькі ад сяброў.",
        "room_dm_from" to "Паведамленне ад чалавека з пакоя «{room}».",
        "room_dm_gone" to "Не адпраўлена: вы ўжо не ў адным пакоі.",
        "ttl_off" to "выключана", "ttl_month" to "1 месяц",
        "ttl_weeks.one" to "{n} тыдзень", "ttl_weeks.few" to "{n} тыдні", "ttl_weeks.many" to "{n} тыдняў",
        "ttl_days.one" to "{n} дзень", "ttl_days.few" to "{n} дні", "ttl_days.many" to "{n} дзён",
        "ttl_hours.one" to "{n} гадзіна", "ttl_hours.few" to "{n} гадзіны", "ttl_hours.many" to "{n} гадзін",
        "ttl_min.one" to "{n} хвіліна", "ttl_min.few" to "{n} хвіліны", "ttl_min.many" to "{n} хвілін",
        "ttl_line_off" to "{who}: аўтавыдаленне выключана.", "ttl_line_on" to "{who}: аўтавыдаленне ўключана. Новыя паведамленні знікнуць праз такі час: {ttl}.",
        "ttl_me_off" to "Вы выключылі аўтавыдаленне.", "ttl_me_on" to "Вы ўключылі аўтавыдаленне. Новыя паведамленні знікнуць праз такі час: {ttl}.",
        "new_topic" to "Новая тэма: «{title}»",
        "undecryptable_text" to "Паведамленне не ўдалося расшыфраваць.",
        "deleted_account" to "{name}: акаўнт выдалены.",
        "you_obj" to "вас",
        "grp_created" to "{by}: створана група «{group}»", "grp_created_me" to "Вы стварылі групу «{group}»",
        "grp_added" to "{by}: новыя ўдзельнікі {users}", "grp_added_me" to "Вы дадалі {users}",
        "grp_joined" to "{user}: далучэнне па спасылцы",
        "grp_left" to "{user}: выхад з групы", "grp_left_me" to "Вы выйшлі з групы",
        "grp_removed" to "{by}: выдаленне з групы, {user}", "grp_removed_me" to "Вы выдалілі з групы {user}", "grp_removed_you" to "{by}: вас выдалілі з групы",
        "grp_admin" to "{user} цяпер адміністратар", "grp_admin_you" to "Вы цяпер адміністратар",
        "grp_not_admin" to "{user} больш не адміністратар", "grp_not_admin_you" to "Вы больш не адміністратар",
        "grp_updated" to "{by}: налады групы зменены", "grp_updated_me" to "Вы змянілі налады групы",
        "grp_request" to "{user} просіць далучыцца. Адказаць можна ў «Дадаткова» → «Налады групы».",
        "grp_approved" to "{by}: прыём у групу, {user}", "grp_approved_me" to "Вы прынялі {user}", "grp_approved_you" to "Вас прынялі ў групу",
        "grp_banned" to "{by}: блакаванне ў групе, {user}", "grp_banned_me" to "Вы заблакавалі ў групе {user}", "grp_banned_you" to "{by}: вас заблакавалі ў групе",
    )
}
