package ua.lastivka.app

import android.app.AlertDialog
import android.app.ProgressDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import org.json.JSONObject

/** Список розділів налаштувань (вкладка «Налаштування»). */
object SettingsMenu {
    val sections = listOf(
        Triple(R.string.set_profile, R.string.set_profile_sub, R.drawable.ic_person),
        Triple(R.string.set_notifications, R.string.set_notifications_sub, R.drawable.ic_notifications),
        Triple(R.string.set_privacy, R.string.set_privacy_sub, R.drawable.ic_lock),
        Triple(R.string.set_chats, R.string.set_chats_sub, R.drawable.ic_chat),
        Triple(R.string.set_voice, R.string.set_voice_sub, R.drawable.ic_mic),
        Triple(R.string.set_storage, R.string.set_storage_sub, R.drawable.ic_backup),
        Triple(R.string.set_account, R.string.set_account_sub, R.drawable.ic_vpn_key),
        Triple(R.string.set_nika, R.string.set_nika_sub, R.drawable.ic_visibility),
        Triple(R.string.set_language, R.string.set_language_sub, R.drawable.ic_info),
        Triple(R.string.set_help, R.string.set_help_sub, R.drawable.ic_help),
        // 12 (ніч), розділ 19: «Вітальня» — голос у кімнатах. Дописано в кінець, щоб номери розділів не змінилися.
        Triple(R.string.set_lounge, R.string.set_lounge_sub, R.drawable.ic_mic),
    )

    /** Що можна знайти пошуком (Ж): назва налаштування → розділ або окремий екран. */
    private val index: List<Pair<Int, Any>> = listOf(
        R.string.saved_title to "saved", R.string.name_field to 0, R.string.about_field to 0, R.string.handle_field to 0, R.string.photo_choose to 0, R.string.my_link to 0,
        R.string.notif_sound to 1, R.string.notif_vibrate to 1, R.string.snd_title to SoundsActivity::class.java, R.string.look_title to 1,
        R.string.chat_snd_title to ChatSoundsActivity::class.java, R.string.notif_show to 1, R.string.quiet_hours to 1, R.string.always_connected to 1,
        R.string.who_sees_online to 2, R.string.who_can_write to 2, R.string.who_can_add_group to 2, R.string.who_can_call to 2, R.string.read_receipts to 2,
        R.string.allow_forward to 2, R.string.searchable to 2, R.string.blocked_list to 2, R.string.app_lock to LockSettingsActivity::class.java,
        R.string.help_title to HelpSettingsActivity::class.java,
        R.string.text_size to 3, R.string.theme to 3, R.string.accent_title to 3, R.string.scene_title to 3, R.string.chat_pattern to 3, R.string.enter_sends to 3, R.string.msg_look_title to 3,
        R.string.quick_replies to 3, R.string.link_open_title to 3, R.string.share_button_a11y to 3,
        R.string.voice_speed to 4, R.string.voice_volume to 4, R.string.voice_autoplay to 4, R.string.voice_earpiece to 4, R.string.call_start_speaker to 4, R.string.call_waiting_setting to 4, R.string.raise_to_record to 4, R.string.voice_words to 4, R.string.show_typing to 2,
        R.string.storage_title to StorageActivity::class.java, R.string.cache_clear to StorageActivity::class.java, R.string.big_files to StorageActivity::class.java,
        R.string.space_phone to 5, R.string.space_drive to 5, R.string.space_search_words to 5, R.string.space_free to FreeSpaceActivity::class.java,
        R.string.data_usage to StorageActivity::class.java, R.string.drive_backup to 5, R.string.auto_download to 5,
        R.string.master_password to PasswordActivity::class.java, R.string.my_devices to DevicesActivity::class.java,
        R.string.tfa_title to TfaActivity::class.java, R.string.hacked_title to HackedActivity::class.java, R.string.accounts_title to AccountsActivity::class.java,
        R.string.set_language to 8, R.string.set_help to 9, R.string.privacy_policy to 9, R.string.nh_title to 7, R.string.help_nh_title to 9,
        R.string.call_log_title to CallLogActivity::class.java, R.string.calls_clear to CallLogActivity::class.java, R.string.help_lounge_title to 9, R.string.hall_settings to 9, R.string.room_password to 9, R.string.hall_board_write to 9, R.string.room_add to 9, R.string.hall_create to 9, R.string.room_other_rooms to 9, R.string.room_move_person to 9, R.string.room_maker_on to 9,
        R.string.room_tts_title to 10, R.string.room_tts_engine to 10,
        R.string.emoji_settings to 3, R.string.emoji_auto_setting to 3, R.string.emoji_speed to 3, R.string.emoji_motion to 3, R.string.help_emoji_title to 9, R.string.help_tg_title to 9, R.string.help_export_title to 9, R.string.help_room_tts_title to 9, R.string.set_lounge_sub to 10, R.string.help_live_title to 9, R.string.help_once_title to 9, R.string.bday_title to 0, R.string.bday_notify to 1, R.string.help_bday_title to 9, R.string.help_fmt_title to 9, R.string.rem_list to RemindersActivity::class.java, R.string.help_rem_title to 9, R.string.set_lounge to 10, R.string.room_mic_from to 10, R.string.help_room_tts_title to 9,
    )

    private fun open(a: BaseActivity, target: Any) {
        if (target == "saved") a.startActivity(Intent(a, ChatActivity::class.java).putExtra("chat", ua.lastivka.core.model.ChatKind.SAVED_ID))
        else if (target is Int) a.startActivity(Intent(a, SettingsActivity::class.java).putExtra("section", target))
        else a.startActivity(Intent(a, target as Class<*>))
    }

    fun build(a: BaseActivity): View {
        val col = a.ui.vertical()
        col.addView(a.ui.vertical(16).apply {
            addView(a.ui.title(a.m.myName, 22))
            addView(a.ui.text("@" + a.m.handle, 16, a.p.text2))
        })
        // Пошук у налаштуваннях (Ж): пишете слово — знизу з'являються налаштування, торкніться, щоб відкрити.
        val search = a.ui.input(a.getString(R.string.settings_search)).apply { contentDescription = a.getString(R.string.settings_search) }
        val results = a.ui.vertical()
        val sectionBox = a.ui.vertical()
        col.addView(LinearLayout(a).apply { setPadding(a.ui.dp(12), 0, a.ui.dp(12), a.ui.dp(8)); addView(search, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) })
        col.addView(results)
        col.addView(sectionBox)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable) {
                // Апостроф будь-який: «пам'ять», «пам’ять», «памʼять».
                val q = e.toString().trim().lowercase().replace('\'', '’').replace('ʼ', '’')
                results.removeAllViews()
                if (q.length < 2) { sectionBox.visibility = View.VISIBLE; return }
                sectionBox.visibility = View.GONE
                val found = index.map { a.getString(it.first) to it.second }.filter { it.first.lowercase().replace('\'', '’').replace('ʼ', '’').contains(q) }.distinctBy { it.first }
                if (found.isEmpty()) results.addView(a.ui.text(a.getString(R.string.settings_search_none), 16, a.p.text2).apply { setPadding(a.ui.dp(16), a.ui.dp(8), a.ui.dp(16), a.ui.dp(8)) })
                for ((label, target) in found) { results.addView(a.ui.row(label, "") { open(a, target) }); results.addView(a.ui.divider()) }
                a.say(if (found.isEmpty()) a.getString(R.string.settings_search_none) else a.getString(R.string.settings_found, found.size))
            }
            override fun beforeTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence, x: Int, y: Int, z: Int) {}
        })
        for ((i, s) in sections.withIndex()) {
            if (i == 7 && !Nika.installed(a)) continue
            sectionBox.addView(a.ui.row(a.getString(s.first), a.getString(s.second), s.third) {
                a.startActivity(Intent(a, SettingsActivity::class.java).putExtra("section", i))
            })
            sectionBox.addView(a.ui.divider())
        }
        // 12: журнал дзвінків переїхав сюди з колишньої вкладки «Дзвінки».
        sectionBox.addView(a.ui.row(a.getString(R.string.call_log_title), a.getString(R.string.call_log_sub), R.drawable.ic_call) { a.startActivity(Intent(a, CallLogActivity::class.java)) })
        sectionBox.addView(a.ui.divider())
        // «Про програму» — останній рядок налаштувань: автор, авторське право, ліцензії бібліотек.
        sectionBox.addView(a.ui.row(a.getString(R.string.about), a.getString(R.string.about_build, BuildInfo.BUILD), R.drawable.ic_info) { a.startActivity(Intent(a, AboutActivity::class.java)) })
        return a.ui.scroll(col)
    }
}

/** Один розділ налаштувань. */
class SettingsActivity : BaseActivity() {
    private var section = 0
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        section = intent.getIntExtra("section", 0)
        body = screen(getString(SettingsMenu.sections[section].first)) {}
        if (intent.getBooleanExtra("check_update", false) && Updates.available) Updates.checkNow(this)
    }

    override fun onResume() { super.onResume(); build() }
    // Синтезатор для «Прослухати» не тримаємо, коли екран закрито.
    override fun onPause() { super.onPause(); if (section == 10) RoomSpeechSettings.stopPreview() }

    private fun build() {
        body.removeAllViews()
        when (section) {
            0 -> profile(); 1 -> notifications(); 2 -> privacy(); 3 -> chats(); 4 -> voice()
            5 -> startActivity(Intent(this, BackupActivity::class.java)).also { finish() }
            6 -> account(); 7 -> nika(); 8 -> language(); 9 -> help(); 10 -> RoomSpeechSettings.build(this, body) { build() }
        }
    }

    private fun check(key: String, def: Boolean, title: Int, after: (Boolean) -> Unit = {}) =
        body.addView(ui.check(getString(title), m.settingBool(key, def)) { m.setSetting(key, it); after(it) })

    private fun radio(title: Int, key: String, def: String, options: List<Pair<String, Int>>, server: Boolean = false) {
        body.addView(ui.text(getString(title), 18).apply { setPadding(0, ui.dp(12), 0, ui.dp(4)) })
        val g = RadioGroup(this)
        val current = if (server) m.serverSettings().optString(key, def) else m.setting(key, def)
        for ((value, label) in options) {
            g.addView(StateRadio(this).apply {
                text = getString(label); textSize = 17f; setTextColor(p.text); minHeight = ui.dp(48); id = View.generateViewId()
                isChecked = value == current
                setOnClickListener {
                    if (server) task({ m.updateProfile(JSONObject().put(key, value)) }, { }) else m.setSetting(key, value)
                    if (key == "theme" || key == "accent") recreate()
                }
            })
        }
        body.addView(g)
    }

    // 1. Мій профіль
    private fun profile() {
        val name = ui.input(getString(R.string.name_field)).apply { setText(m.myName); contentDescription = getString(R.string.name_field) }
        val about = ui.input(getString(R.string.about_field), multiline = true).apply { setText(m.serverSettings().optString("about")); contentDescription = getString(R.string.about_field) }
        val handle = ui.input(getString(R.string.handle_field)).apply { setText(m.handle); contentDescription = getString(R.string.handle_field) }
        // 11.6: «Збережене» завжди тут, навіть порожнє. У списку чатів воно з'являється, коли в ньому щось є.
        try { m.ensureSaved(getString(R.string.saved_title)) } catch (e: Exception) { }
        // 12 (ніч), розділ 22.5.
        body.addView(Birthdays.row(this) { build() })
        body.addView(ui.row(getString(R.string.saved_title), getString(R.string.saved_sub), R.drawable.ic_folder) {
            startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", ua.lastivka.core.model.ChatKind.SAVED_ID))
        })
        body.addView(ui.divider()); body.addView(ui.space(8))
        body.addView(name); body.addView(ui.space(8)); body.addView(about); body.addView(ui.space(8))
        body.addView(ui.text(getString(R.string.handle_explain), 15, p.text2)); body.addView(handle)
        body.addView(ui.button(getString(R.string.save)) {
            task({ m.updateProfile(JSONObject().put("name", name.text.toString().trim()).put("about", about.text.toString()).put("handle", handle.text.toString().trim().lowercase())) }, { toast(getString(R.string.saved)) })
        })
        body.addView(ui.space(12))
        body.addView(ui.text(getString(R.string.photo_explain), 15, p.text2))
        body.addView(ui.button(getString(R.string.photo_choose), primary = false) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 31)
        })
        if (m.avatarFile(m.userId) != null) body.addView(ui.flatButton(getString(R.string.photo_remove)) { task({ m.removeMyPhoto() }, { toast(getString(R.string.photo_removed)); build() }) })
        body.addView(ui.title(getString(R.string.my_link), 20))
        body.addView(ui.text(getString(R.string.my_link_explain), 15, p.text2))
        body.addView(ui.button(getString(R.string.invite), primary = false) { Invite.show(this) })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != 31 || resultCode != RESULT_OK) return
        task({
            // Зменшуємо до 320 точок: мало місця й інтернету.
            val src = contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it) } ?: throw java.io.IOException("bad_image")
            val side = minOf(src.width, src.height)
            val sq = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val small = android.graphics.Bitmap.createScaledBitmap(sq, 320, 320, true)
            val f = java.io.File(cacheDir, "me.jpg")
            f.outputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
            m.setMyPhoto(f); f.delete()
        }, { toast(getString(R.string.photo_saved)); build() })
    }

    // 2. Сповіщення
    private fun notifications() {
        // Зб. 10: стан сповіщень одразу видно — дозволені, є зв'язок, чи знято обмеження батареї, чи не заважає щось звуку.
        val allowed = Diagnostics.notificationsAllowed(this)
        val online = m.online
        val battery = Diagnostics.batteryUnrestricted(this)
        body.addView(ui.text(getString(R.string.diag_title), 18).apply { setPadding(0, 0, 0, ui.dp(4)) })
        body.addView(ui.row(getString(R.string.diag_allowed), getString(if (allowed) R.string.diag_yes else R.string.diag_no_fix)) { Diagnostics.openNotificationSettings(this) })
        body.addView(ui.row(getString(R.string.diag_online), getString(if (online) R.string.diag_yes else R.string.diag_offline_fix)) { app.connect(); m.reconnectNow(); body.postDelayed({ build() }, 2500) })
        // Зб. 11: як саме приходять сповіщення — через Google, власне з'єднання чи перевірка раз на 15 хвилин.
        val always = m.settingBool("always_connected", false)
        val how = when {
            Push.working(this) && always -> R.string.push_google_and_own
            Push.working(this) -> R.string.push_google
            always -> R.string.push_own
            Push.state(this) == Push.State.NO_GOOGLE -> R.string.push_none_google
            Push.state(this) == Push.State.NO_BUILD -> R.string.push_none_build
            else -> R.string.push_none_wait
        }
        // Рядок лише для читання: не кнопка (нічого не відкриває), тому не натискається.
        body.addView(ui.row(getString(R.string.push_how), getString(how)) {}.apply { isClickable = false; background = null })
        body.addView(ui.row(getString(R.string.diag_battery), getString(if (battery) R.string.diag_yes else R.string.diag_no_fix)) { Diagnostics.askBattery(this) })
        // Зб. 11, пункт 2: на Samsung — кроки про «сплячі програми».
        if (Diagnostics.isSamsung()) body.addView(ui.row(getString(R.string.samsung_title), getString(R.string.samsung_row_sub)) { Diagnostics.samsungSteps(this) })
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val full = Diagnostics.fullScreenAllowed(this)
            body.addView(ui.row(getString(R.string.diag_fullscreen), getString(if (full) R.string.diag_yes else R.string.diag_no_fix)) { Diagnostics.openFullScreenSettings(this) })
        }
        val problems = Diagnostics.soundProblems(this)
        body.addView(ui.text(if (problems.isEmpty()) getString(R.string.diag_sound_ok) else getString(R.string.diag_sound_problems, problems.joinToString("\n• ", "• ")), 15, if (problems.isEmpty()) p.text2 else p.danger))
        body.addView(ui.button(getString(R.string.notif_test)) {
            toast(getString(R.string.notif_test_wait)); say(getString(R.string.notif_test_wait))
            app.main.postDelayed({ app.notifier.test() }, 10_000)
        })
        body.addView(ui.space(12))
        check("notif_sound", true, R.string.notif_sound) { ChannelBook(this).rebuildAll(); build() }
        check("notif_vibrate", true, R.string.notif_vibrate) { ChannelBook(this).rebuildAll() }
        body.addView(ui.row(getString(R.string.snd_title), getString(R.string.snd_sub)) { startActivity(Intent(this, SoundsActivity::class.java)) })
        body.addView(ui.row(getString(R.string.look_title), getString(R.string.look_sub)) { startActivity(Intent(this, LookActivity::class.java).putExtra("mode", "notif")) })
        body.addView(ui.row(getString(R.string.chat_snd_title), getString(R.string.chat_snd_sub)) { startActivity(Intent(this, ChatSoundsActivity::class.java)) })
        radio(R.string.cmt_notif, "cmt_notif", "mine", listOf("all" to R.string.cmt_notif_all, "mine" to R.string.cmt_notif_mine, "none" to R.string.cmt_notif_none))
        radio(R.string.notif_show, "notif_show", "text", listOf("text" to R.string.notif_show_text, "name" to R.string.notif_show_name, "none" to R.string.notif_show_none))
        check("quiet_on", false, R.string.quiet_hours) { build() }
        if (m.settingBool("quiet_on", false)) {
            fun fmt(v: Int) = "%02d:%02d".format(v / 60, v % 60)
            val from = m.setting("quiet_from", "1320").toInt(); val to = m.setting("quiet_to", "420").toInt()
            body.addView(ui.flatButton(getString(R.string.quiet_from, fmt(from))) {
                TimePickerDialog(this, { _, h, mi -> m.setSetting("quiet_from", (h * 60 + mi).toString()); build() }, from / 60, from % 60, true).show()
            })
            body.addView(ui.flatButton(getString(R.string.quiet_to, fmt(to))) {
                TimePickerDialog(this, { _, h, mi -> m.setSetting("quiet_to", (h * 60 + mi).toString()); build() }, to / 60, to % 60, true).show()
            })
        }
        body.addView(ui.space(12))
        check("always_connected", false, R.string.always_connected) { on -> ConnectionService.update(this); if (on) Diagnostics.askBattery(this); build() }
        body.addView(ui.text(getString(R.string.always_connected_explain), 15, p.text2))
        // Зб. 11: коли сигнал іде через Google, постійне з'єднання вже не потрібне — можна берегти заряд.
        if (always && Push.working(this)) {
            body.addView(ui.text(getString(R.string.push_offer_note), 15, p.text2))
            body.addView(ui.button(getString(R.string.push_offer_off), quiet = true) { m.setSetting("always_connected", false); ConnectionService.update(this); build() })
        }
        body.addView(ui.flatButton(getString(R.string.system_notification_settings)) {
            startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
        })
        // 12 (ніч), розділ 22.5: уранці одне сповіщення про день народження друга.
        check("bday_notify", true, R.string.bday_notify)
    }

    // 3. Приватність
    private fun privacy() {
        radio(R.string.who_sees_online, "show_online", "friends", listOf("all" to R.string.everyone, "friends" to R.string.friends_only, "nobody" to R.string.nobody), server = true)
        radio(R.string.who_can_write, "who_can_write", "friends", listOf("all" to R.string.everyone, "friends" to R.string.friends_only), server = true)
        radio(R.string.who_can_add_group, "who_can_add_group", "friends", listOf("friends" to R.string.add_group_friends, "nobody" to R.string.add_group_nobody), server = true)
        radio(R.string.who_can_call, "who_can_call", "friends", listOf("friends" to R.string.call_friends, "nobody" to R.string.call_nobody), server = true)
        check("read_receipts", true, R.string.read_receipts)
        // Зб. 10, 13В: «друкує» бачать лише в відкритому чаті; знак не зберігається на сервері.
        check("show_typing", true, R.string.show_typing)
        check("allow_forward", true, R.string.allow_forward)
        body.addView(ui.text(getString(R.string.allow_forward_note), 14, p.text2))
        body.addView(ui.check(getString(R.string.searchable), m.serverSettings().optBoolean("searchable")) { v -> task({ m.updateProfile(JSONObject().put("searchable", v)) }, {}) })
        body.addView(ui.space(8))
        val blocked = m.store.contacts().filter { it.state == "blocked" }
        body.addView(ui.row(getString(R.string.blocked_list), getString(R.string.blocked_count, blocked.size)) {
            if (blocked.isEmpty()) return@row
            choose(getString(R.string.unblock_q), blocked.map { it.name.ifEmpty { it.id } }) { i -> task({ m.block(blocked[i].id, false) }, { build() }) }
        })
        body.addView(ui.row(getString(R.string.app_lock), getString(if (app.lock.enabled) R.string.on else R.string.off)) { startActivity(Intent(this, LockSettingsActivity::class.java)) })
        body.addView(ui.row(getString(R.string.help_title), getString(if (Help.enabled(this)) R.string.on else R.string.off)) { startActivity(Intent(this, HelpSettingsActivity::class.java)) })
    }

    private fun sceneName(s: String): String = getString(when (s) {
        "karpaty" -> R.string.scene_karpaty; "pole" -> R.string.scene_pole; "vysh_red" -> R.string.scene_vysh_red; "vysh_blue" -> R.string.scene_vysh_blue
        "sonyah" -> R.string.scene_sonyah; "kalyna" -> R.string.scene_kalyna; "tryzub" -> R.string.scene_tryzub; "nich" -> R.string.scene_nich; else -> R.string.scene_none
    })

    // 4. Чати
    private fun chats() {
        body.addView(ui.slider(getString(R.string.text_size), 14, m.setting("text_size", "4").toInt(), { (14 + it * 2).toString() }) { m.setSetting("text_size", it.toString()) })
        radio(R.string.theme, "theme", "system", listOf("system" to R.string.theme_system, "light" to R.string.theme_light, "dark" to R.string.theme_dark))
        // 11.7: українські теми. Звичайна — як було, з кольором теми нижче.
        val scene = m.setting("scene", "")
        body.addView(ui.row(getString(R.string.scene_title), sceneName(scene)) {
            val ids = listOf("") + ua.lastivka.core.Scenes.ALL
            choose(getString(R.string.scene_title), ids.map { sceneName(it) + if (it == scene) ", " + getString(R.string.selected) else "" }) { i ->
                m.setSetting("scene", ids[i]); focusAfterRecreate = getString(R.string.scene_title); lastTapKey = null; recreate()
            }
        })
        if (scene.isEmpty()) radio(R.string.accent_title, "accent", "blue", listOf("blue" to R.string.accent_blue, "green" to R.string.accent_green, "purple" to R.string.accent_purple, "teal" to R.string.accent_teal, "red" to R.string.accent_red))
        check("pattern", true, R.string.chat_pattern)
        check("enter_sends", false, R.string.enter_sends)
        body.addView(ui.row(getString(R.string.msg_look_title), getString(R.string.msg_look_sub)) { startActivity(Intent(this, LookActivity::class.java).putExtra("mode", "msg")) })
        body.addView(ui.row(getString(R.string.quick_replies), getString(R.string.quick_replies_sub)) { editQuickReplies() })
        radio(R.string.link_open_title, "link_open", "system", listOf("system" to R.string.link_system, "browser" to R.string.link_browser, "ask" to R.string.link_ask))
        // 7.1: який саме браузер і чи відкривати посилання в програмі (YouTube, карти), якщо вона є.
        val bs = Links.browsers(this)
        val cur = m.setting("browser_pkg", "")
        body.addView(ui.row(getString(R.string.browser_pick), bs.firstOrNull { it.first == cur }?.second ?: getString(R.string.browser_default)) {
            val names = listOf(getString(R.string.browser_default)) + bs.map { it.second }
            choose(getString(R.string.browser_pick), names) { i -> m.setSetting("browser_pkg", if (i == 0) "" else bs[i - 1].first); build() }
        })
        check("open_in_app", true, R.string.open_in_app)
        check("share_button_a11y", false, R.string.share_button_a11y)
        body.addView(ui.text(getString(R.string.share_button_a11y_sub), 15, p.text2))
        body.addView(ui.row(getString(R.string.rem_list), getString(R.string.rem_list_sub)) { startActivity(Intent(this, RemindersActivity::class.java)) })
        // 12 (ніч), розділ 21.6–21.7: «Емодзі». Від початку нічого само не рухається.
        body.addView(ui.text(getString(R.string.emoji_settings), 18).apply { setTypeface(null, android.graphics.Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true; setPadding(0, ui.dp(16), 0, ui.dp(4)) })
        check("emoji_auto", false, R.string.emoji_auto_setting)
        body.addView(ui.text(getString(R.string.emoji_auto_explain), 15, p.text2))
        body.addView(ui.slider(getString(R.string.emoji_speed), 9, (m.setting("emoji_speed", "5").toIntOrNull() ?: 5) - 1,
            { getString(R.string.emoji_speed_n, it + 1, getString(if (it < 4) R.string.emoji_speed_slow else R.string.emoji_speed_fast)) }) { m.setSetting("emoji_speed", (it + 1).toString()) })
        check("emoji_motion", false, R.string.emoji_motion)
        body.addView(ui.text(getString(R.string.emoji_motion_explain), 15, p.text2))
    }

    /** Список швидких відповідей: торкнутися, щоб прибрати; останній пункт — додати свою. */
    private fun editQuickReplies() {
        val list = QuickReplies.list(this)
        choose(getString(R.string.quick_replies), list.map { getString(R.string.quick_remove, it) } + getString(R.string.quick_add)) { i ->
            if (i == list.size) askLine(getString(R.string.quick_new), getString(R.string.quick_new), getString(R.string.save)) { t ->
                if (t.isNotEmpty()) QuickReplies.save(this, list + t); editQuickReplies()
            } else { QuickReplies.save(this, list.filterIndexed { j, _ -> j != i }); editQuickReplies() }
        }
    }

    // 5. Голосові
    private fun voice() {
        body.addView(ui.slider(getString(R.string.voice_speed), 30, m.setting("voice_speed", "10").toInt(), { "${50 + it * 5} %" }) { m.setSetting("voice_speed", it.toString()) })
        body.addView(ui.slider(getString(R.string.voice_volume), 20, m.setting("voice_volume", "20").toInt(), { "${it * 5} %" }) { m.setSetting("voice_volume", it.toString()) })
        check("voice_autoplay", true, R.string.voice_autoplay)
        check("music_autoplay", true, R.string.music_autoplay)
        check("video_autoplay", false, R.string.video_autoplay)
        check("voice_earpiece", true, R.string.voice_earpiece)
        // Зб. 10, 14В: коли працює диктор, дзвінок і так починається через динамік; цей перемикач — для всіх дзвінків.
        check("call_start_speaker", false, R.string.call_start_speaker)
        // Зб. 11, пункт 8: вимкнено — як раніше, «зайнято», і лишається «Пропущений».
        check("call_waiting", true, R.string.call_waiting_setting)
        check("raise_to_record", false, R.string.raise_to_record)
        // Зб. 10, 13А: від початку запис без слів — лише щиглик і вібрація.
        check("voice_words", false, R.string.voice_words)
        body.addView(ui.text(getString(R.string.raise_to_record_explain), 15, p.text2))
        body.addView(ui.text(getString(R.string.voice_size_info), 15, p.text2))
    }

    // 7. Акаунт
    private fun account() {
        val google = GoogleAuth.connected(this)
        body.addView(ui.row(getString(R.string.google_connect), if (google) getString(R.string.google_connected, getSharedPreferences("google", 0).getString("email", "")) else getString(R.string.google_not_connected)) {
            if (google) confirm(getString(R.string.google_connect), getString(R.string.google_disconnect_q), getString(R.string.disconnect)) { GoogleAuth.disconnect(this); build() }
            else GoogleAuth.start(this, "link")
        })
        body.addView(ui.row(getString(R.string.master_password), getString(if (m.hasMasterPassword) R.string.password_is_set else R.string.password_not_set)) { startActivity(Intent(this, PasswordActivity::class.java)) })
        body.addView(ui.row(getString(R.string.my_devices), getString(R.string.my_devices_sub)) { startActivity(Intent(this, DevicesActivity::class.java)) })
        // Зб. 10, пункти 8, 9 і 10.
        body.addView(ui.row(getString(R.string.accounts_title), getString(R.string.accounts_sub, app.readyMessengers().size)) { startActivity(Intent(this, AccountsActivity::class.java)) })
        body.addView(ui.row(getString(R.string.tfa_title), getString(R.string.tfa_row_sub)) { startActivity(Intent(this, TfaActivity::class.java)) })
        body.addView(ui.row(getString(R.string.hacked_title), getString(R.string.hacked_sub)) { startActivity(Intent(this, HackedActivity::class.java)) })
        body.addView(ui.space(24))
        body.addView(ui.button(getString(R.string.delete_account), danger = true) {
            confirm(getString(R.string.delete_account), getString(R.string.delete_account_warning), getString(R.string.delete_forever)) {
                // Зб. 11, пункт 4: з двофакторним входом — пароль і друге підтвердження.
                guardedAction(this, { pw, t, c ->
                    @Suppress("DEPRECATION")
                    val pd = ProgressDialog.show(this, null, getString(R.string.deleting), true)
                    task({ m.deleteAccount(pw, t, c); app.resetAll() }, { pd.dismiss(); startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)) }, { pd.dismiss(); showError(it) })
                })
            }
        })
    }

    // 8. Ніка
    private fun nika() {
        check("nika_read_aloud", true, R.string.nika_read_aloud)
        check("nika_commands", true, R.string.nika_commands)
        body.addView(ui.text(getString(R.string.nika_explain), 15, p.text2))
        // 12 (ніч), розділ 24: «Помічник Ніка». Без Ніки на телефоні розділу немає. Поля для ключа немає.
        if (NikaHelp.installed(this)) {
            radio(R.string.nh_title, "nika_helper", ua.lastivka.core.NikaHelper.OFF, listOf(
                ua.lastivka.core.NikaHelper.OFF to R.string.nh_off, ua.lastivka.core.NikaHelper.LOCAL to R.string.nh_local, ua.lastivka.core.NikaHelper.KEY to R.string.nh_key))
            body.addView(ui.text(getString(R.string.nh_explain), 15, p.text2))
            val state = ui.text("", 15, p.text2)
            body.addView(state)
            if (NikaHelp.nikaPackage(this) == null) state.text = getString(R.string.nh_old_nika)
            else NikaHelp.request(this, "status", ua.lastivka.core.NikaHelper.LOCAL) { r ->
                val b = NikaHelp.lastStatus
                state.text = when {
                    !r.ok -> getString(R.string.nh_old_nika)
                    b != null && !b.getBoolean("allowed") -> getString(R.string.nh_not_allowed_in_nika)
                    b != null && !b.getBoolean("local_text") -> getString(R.string.nh_no_local_model)
                    else -> getString(R.string.nh_ready)
                }
            }
        }
    }

    // 9. Мова
    private fun language() {
        // Зб. 11, пункт 6: українська, російська, English або як у телефоні.
        val now = Lang.code(this)
        val opts = Lang.CHOICES + (Lang.SYSTEM to R.string.lang_system)
        body.addView(RadioGroup(this).apply {
            for ((c, label) in opts) addView(StateRadio(context).apply {
                text = getString(label); isChecked = c == now; textSize = 17f; setTextColor(p.text); minHeight = ui.dp(48)
                setOnClickListener { if (c != Lang.code(this@SettingsActivity)) { Lang.set(this@SettingsActivity, c); toast(getString(R.string.lang_changed)); recreate() } }
            })
        })
    }

    // 10. Допомога
    private fun help() {
        body.addView(ui.row(getString(R.string.manual), "") { info(getString(R.string.manual), getString(R.string.manual_text)) })
        body.addView(ui.row(getString(R.string.help_lounge_title), "") { info(getString(R.string.help_lounge_title), getString(R.string.help_hall_text)) })
        body.addView(ui.row(getString(R.string.help_rem_title), "") { info(getString(R.string.help_rem_title), getString(R.string.help_rem_text)) })
        body.addView(ui.row(getString(R.string.help_fmt_title), "") { info(getString(R.string.help_fmt_title), getString(R.string.help_fmt_text)) })
        body.addView(ui.row(getString(R.string.help_bday_title), "") { info(getString(R.string.help_bday_title), getString(R.string.help_bday_text)) })
        body.addView(ui.row(getString(R.string.help_once_title), "") { info(getString(R.string.help_once_title), getString(R.string.help_once_text)) })
        body.addView(ui.row(getString(R.string.help_live_title), "") { info(getString(R.string.help_live_title), getString(R.string.help_live_text)) })
        body.addView(ui.row(getString(R.string.help_export_title), "") { info(getString(R.string.help_export_title), getString(R.string.help_export_text)) })
        body.addView(ui.row(getString(R.string.help_tg_title), "") { info(getString(R.string.help_tg_title), getString(R.string.help_tg_text)) })
        body.addView(ui.row(getString(R.string.help_emoji_title), "") { info(getString(R.string.help_emoji_title), getString(R.string.help_emoji_text)) })
        body.addView(ui.row(getString(R.string.help_room_tts_title), "") { info(getString(R.string.help_room_tts_title), getString(R.string.help_room_tts_text)) })
        body.addView(ui.row(getString(R.string.help_nh_title), "") { info(getString(R.string.help_nh_title), getString(R.string.help_nh_text)) })
        body.addView(ui.row(getString(R.string.call_explain_title), "") { info(getString(R.string.call_explain_title), getString(R.string.call_explain)) })
        // Зб. 10, 14Б: якщо після дзвінка звук телефона зник або тихий — повернути все вручну.
        body.addView(ui.row(getString(R.string.restore_sound), getString(R.string.restore_sound_sub)) {
            if (Calls.active) { info(getString(R.string.restore_sound), getString(R.string.restore_sound_in_call)); return@row }
            Calls.restoreByHand(this)
            body.postDelayed({
                val am = getSystemService(android.media.AudioManager::class.java)
                val log = Calls.soundLog(this)
                info(getString(R.string.restore_sound), getString(if (am?.mode == android.media.AudioManager.MODE_NORMAL) R.string.restore_sound_done else R.string.restore_sound_still) + if (log.isEmpty()) "" else "\n\n" + log)
            }, 1800)
        })
        body.addView(ui.row(getString(R.string.write_us), getString(R.string.write_us_sub)) {
            val text = getString(R.string.about_build, BuildInfo.BUILD) + "\nAndroid ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}"
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name)).putExtra(Intent.EXTRA_TEXT, text), getString(R.string.write_us)))
        })
        body.addView(ui.row(getString(R.string.privacy_policy), "") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildInfo.SERVER + "/privacy"))) })
        body.addView(ui.row(getString(R.string.about), getString(R.string.about_build, BuildInfo.BUILD)) { startActivity(Intent(this, AboutActivity::class.java)) })
        // Оновлення (розділ 11): лише в збірці з адресою випусків.
        if (Updates.available) {
            body.addView(ui.text(getString(R.string.upd_section), 18).apply { setPadding(0, ui.dp(16), 0, ui.dp(4)) })
            body.addView(ui.row(getString(R.string.upd_check), getString(R.string.about_build, BuildInfo.BUILD), R.drawable.ic_system_update) { Updates.checkNow(this) })
            check("upd_auto", true, R.string.upd_auto)
            check("upd_wifi", true, R.string.upd_wifi)
        }
    }
}

/** Замок на вхід: код, відбиток пальця, коли замикати. */
class LockSettingsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.app_lock)) {} }
    override fun onResume() { super.onResume(); build() }

    private fun build() {
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.lock_explain)))
        if (!app.lock.enabled) {
            body.addView(ui.button(getString(R.string.lock_turn_on)) { askPin { pin -> app.lock.setPin(pin); app.lock.unlock(); build() } })
            return
        }
        body.addView(ui.check(getString(R.string.lock_fingerprint), m.settingBool("lock_bio", false)) { m.setSetting("lock_bio", it) })
        body.addView(ui.text(getString(R.string.lock_when), 18))
        val g = RadioGroup(this)
        for ((v, label) in listOf("0" to R.string.lock_now, "1" to R.string.lock_1min, "5" to R.string.lock_5min, "60" to R.string.lock_1h)) {
            g.addView(StateRadio(this).apply { text = getString(label); textSize = 17f; setTextColor(p.text); minHeight = ui.dp(48); id = View.generateViewId(); isChecked = m.setting("lock_delay", "0") == v; setOnClickListener { m.setSetting("lock_delay", v) } })
        }
        body.addView(g)
        body.addView(ui.check(getString(R.string.lock_show_name), m.settingBool("lock_show_name", false)) { m.setSetting("lock_show_name", it) })
        body.addView(ui.button(getString(R.string.lock_change_pin), primary = false) { askPin { pin -> app.lock.setPin(pin); build() } })
        body.addView(ui.space(8))
        body.addView(ui.flatButton(getString(R.string.lock_turn_off), p.danger) { app.lock.disable(); build() })
    }

    private fun askPin(done: (String) -> Unit) {
        val box = ui.vertical(20)
        val e = ui.password(getString(R.string.pin_field)).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD; typeface = android.graphics.Typeface.DEFAULT }
        box.addView(ui.text(getString(R.string.pin_explain))); box.addView(e); box.addView(ui.showPassword(e))
        AlertDialog.Builder(this).setTitle(R.string.pin_new).setView(box).setPositiveButton(R.string.save) { _, _ ->
            val pin = e.text.toString()
            if (pin.length in 4..6 && pin.all { it.isDigit() }) done(pin) else toast(getString(R.string.pin_bad))
        }.setNegativeButton(R.string.cancel, null).show()
    }
}

/** Мої пристрої і відповідь на «Хтось заходить у ваш акаунт. Це ви?». */
class DevicesActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.my_devices)) {} }
    override fun onResume() { super.onResume(); load() }

    private fun load() {
        // Спершу «Завантаження», потім список або причина і «Спробувати ще раз».
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.loading), 17))
        task({ try { m.devices() } catch (e: ua.lastivka.core.net.ApiException) { if (e.code == "device_replaced") m.api.get("/v1/devices/pending") else throw e } }, { r -> show(r) }, { e ->
            body.removeAllViews()
            body.addView(ui.text(getString(R.string.devices_error) + " " + errorText(e), 17))
            body.addView(ui.space(8))
            body.addView(ui.button(getString(R.string.try_again)) { load() })
        })
    }

    private fun show(r: org.json.JSONObject) {
        body.removeAllViews()
        if (r.optLong("restricted_until") > System.currentTimeMillis()) {
            body.addView(ui.text(getString(R.string.not_confirmed_note), 16, p.text2))
            body.addView(ui.space(8))
        }
        val pending = r.optJSONObject("pending")
        if (pending != null) {
            val id = pending.optString("device_id")
            body.addView(ui.title(getString(R.string.login_alert_title), 20))
            body.addView(ui.text(getString(R.string.login_alert_text, pending.optString("name"))))
            body.addView(ui.button(getString(R.string.login_alert_yes)) { task({ m.answerLogin(true, id) }, { load() }) })
            body.addView(ui.space(8))
            body.addView(ui.button(getString(R.string.login_alert_no), danger = true) { task({ m.answerLogin(false, id) }, { toast(getString(R.string.login_blocked)); load() }) })
            body.addView(ui.space(12))
        }
        if (r.optBoolean("login_locked")) {
            body.addView(ui.text(getString(R.string.login_unlock_text), 16))
            body.addView(ui.button(getString(R.string.login_unlock), primary = false) { task({ m.unlockLogin() }, { toast(getString(R.string.login_unlocked)); load() }) })
            body.addView(ui.space(12))
        }
        val list = r.optJSONArray("devices") ?: return
        if (intent.getBooleanExtra("after_login", false)) body.addView(ui.text(getString(R.string.devices_after_login), 16))
        body.addView(ui.title(getString(R.string.devices_list), 20))
        val df = android.text.format.DateFormat.getDateFormat(this); val tf = android.text.format.DateFormat.getTimeFormat(this)
        fun whenText(t: Long) = if (t <= 0) "—" else df.format(java.util.Date(t)) + " " + tf.format(java.util.Date(t))
        for (i in 0 until list.length()) {
            val d = list.getJSONObject(i)
            val current = d.optString("device_id") == r.optString("current")
            // Зб. 10: назва, коли додано, коли був у мережі, який цей.
            val parts = mutableListOf(d.optString("name"), when (d.optString("role")) { "active" -> getString(R.string.device_active); "wait" -> getString(R.string.device_waiting); else -> getString(R.string.device_old) })
            if (d.optLong("pending_since") > 0) parts.add(getString(R.string.device_unconfirmed))
            if (current) parts.add(getString(R.string.this_device))
            parts.add(getString(R.string.device_added, whenText(d.optLong("created"))))
            parts.add(getString(R.string.device_last, whenText(d.optLong("last"))))
            body.addView(ui.text(parts.joinToString(", "), 17).apply { isFocusable = true })
        }
        body.addView(ui.space(12))
        if (list.length() > 1) body.addView(ui.button(getString(R.string.logout_others)) {
            confirm(getString(R.string.logout_others), getString(R.string.logout_others_q), getString(R.string.logout_others)) {
                task({ m.logoutOthers() }, { toast(getString(R.string.logout_others_done)); load() })
            }
        })
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.logout_here), danger = true) {
            confirm(getString(R.string.logout_here), getString(R.string.logout_here_q), getString(R.string.logout_here)) {
                task({ try { m.logoutHere() } catch (e: Exception) { }; app.resetAll() }, { startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)) })
            }
        })
    }
}

fun BaseActivity.copy(text: String) {
    getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
    toast(getString(R.string.copied))
}
