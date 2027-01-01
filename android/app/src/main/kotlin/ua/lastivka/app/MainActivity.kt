package ua.lastivka.app

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import ua.lastivka.core.Event
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.ChatKind
import ua.lastivka.core.model.Contact
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Головний екран: вкладки зверху — Чати, Дзвінки, Друзі, Налаштування. */
class MainActivity : BaseActivity() {
    private var tab = 0
    private var started = false
    private lateinit var content: FrameLayout
    private val tabButtons = ArrayList<LinearLayout>()
    private lateinit var status: TextView
    private var chatAdapter: ChatAdapter? = null
    private var strip: PlayerStrip? = null
    private var friendsView: FriendsView? = null
    private val listener: (Event) -> Unit = { e -> runOnUiThread { onEvent(e) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady || !m.isRegistered) { startActivity(Intent(this, WelcomeActivity::class.java)); finish(); return }
        // Зб. 10: вхід ще чекає підтвердження — спершу екран очікування.
        if (m.loginWaiting) { startActivity(Intent(this, WaitLoginActivity::class.java)); finish(); return }
        try { m.ensureSaved(getString(R.string.saved_title)) } catch (e: Exception) { }
        val root = ui.vertical()
        // Зб. 10, пункт 10: кнопка з іменем поточного акаунта — дотик відкриває вибір.
        accountButton = ui.flatButton("", 0xFFFFFFFF.toInt()) { Accounts.choose(this) }.apply { setBackgroundColor(p.blueDark) }
        root.addView(accountButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        updateAccountButton()
        root.addView(tabBar())
        // 11.5: плеєр під вкладками, праворуч — під «Налаштуваннями».
        strip = PlayerStrip(this).also { root.addView(it.view) }
        status = ui.text("", 15, p.onYellow).apply {
            setBackgroundColor(p.yellow); setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(6)); visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        content = FrameLayout(this)
        if (p.scene.isNotEmpty() && m.settingBool("pattern", true)) content.background = SceneDrawable(p, resources.displayMetrics.density, resources.displayMetrics.heightPixels, soft = true)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        tab = savedInstanceState?.getInt("tab") ?: intent.getIntExtra("tab", 0)
        showTab(tab)
        handleIntent(intent)
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5)
        }
        ConnectionService.update(this)
        askInstantOnce()
    }

    /**
     * Без Firebase і без «Завжди на зв'язку» нове повідомлення може прийти із затримкою до 15 хвилин.
     * Тому один раз після входу питаємо. «Так» вмикає «Завжди на зв'язку», «Пізніше» — нічого не змінює.
     */
    private fun askInstantOnce() {
        // Зб. 11: сигнал уже йде через Google, а «Завжди на зв'язку» увімкнено — один раз пропонуємо вимкнути, щоб берегти заряд.
        if (Push.working(this) && m.settingBool("always_connected", false) && !m.settingBool("push_offer_asked", false)) {
            m.setSetting("push_offer_asked", true)
            android.app.AlertDialog.Builder(this).setMessage(R.string.push_offer_text)
                .setPositiveButton(R.string.push_offer_off) { _, _ -> for ((_, mm) in app.readyMessengers()) mm.setSetting("always_connected", false); ConnectionService.update(this) }
                .setNegativeButton(R.string.later, null).show()
            return
        }
        if (Push.available(this) || m.settingBool("instant_asked", false) || m.settingBool("always_connected", false)) { Diagnostics.callReadinessOnce(this) { offerTfaOnce(this) }; return }
        m.setSetting("instant_asked", true)
        android.app.AlertDialog.Builder(this).setTitle(R.string.instant_title).setMessage(R.string.instant_text)
            .setPositiveButton(R.string.yes) { _, _ -> m.setSetting("always_connected", true); ConnectionService.update(this); Diagnostics.askBattery(this) }
            .setNegativeButton(R.string.later, null).show()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    private fun handleIntent(i: Intent) {
        i.data?.let { Invites.remember(this, it.toString()) }
        if (i.data != null || i.getBooleanExtra("check_invite", false)) {
            val code = Invites.pending(this) ?: return
            task({ m.inviteInfo(code) }, { info ->
                if (!info.optBoolean("valid")) { Invites.clear(this); return@task }
                val text = if (info.optString("kind") == "group") getString(R.string.invite_found_group, info.optString("inviter_name"), info.optString("name"))
                else getString(R.string.invite_found, info.optString("inviter_name"))
                confirm(getString(R.string.invite_title), text, getString(R.string.accept)) {
                    task({ m.acceptInvite(code) }, { r ->
                        Invites.clear(this)
                        if (r.optString("kind") == "group_request") info(getString(R.string.invite_title), getString(R.string.group_request_sent, r.optString("name")))
                        else toast(getString(R.string.invite_accepted))
                        refresh()
                    }, { e -> if ((e as? ua.lastivka.core.net.ApiException)?.code == "banned") info(getString(R.string.invite_title), getString(R.string.group_banned)) else showError(e) })
                }
            }, { })
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", tab) }

    override fun onStart() {
        super.onStart()
        strip?.start()
        m.addListener(listener)
        refresh()
        updateAccountButton()
        // Повернулися з налаштувань або дзвінка: вкладка одразу показує нові значення (ім'я, журнал дзвінків).
        if (started && (tab == 3 || tab == 1)) showTab(tab)
        started = true
        bg { m.refreshContacts(); m.refreshMe() }
    }

    override fun onStop() { super.onStop(); strip?.stop(); m.removeListener(listener) }

    private fun onEvent(e: Event) {
        when (e) {
            is Event.ChatsChanged, is Event.MessagesChanged, is Event.GroupChanged -> { chatAdapter?.reload(); updateAccountButton() }
            is Event.ContactsChanged -> { friendsView?.reload(); chatAdapter?.reload() }
            is Event.Connection -> updateStatus()
            is Event.CallsChanged -> callsList?.let { fillCalls(it) }
            is Event.DeviceReplaced -> updateStatus()
            is Event.LoginAlert -> startActivity(Intent(this, DevicesActivity::class.java))
            else -> {}
        }
    }

    private fun updateStatus() {
        val text = when {
            m.replaced -> getString(R.string.replaced_text)
            !m.online -> getString(R.string.no_connection)
            else -> ""
        }
        status.text = text
        status.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun refresh() { chatAdapter?.reload(); friendsView?.reload(); updateStatus() }

    private var accountButton: android.view.View? = null
    private fun updateAccountButton() {
        val b = accountButton as? android.widget.TextView ?: return
        val name = app.accountName(app.current)
        b.text = getString(R.string.account_button, name)
        b.contentDescription = Accounts.label(this, app.current)
    }

    private fun tabBar(): LinearLayout {
        val bar = ui.horizontal().apply { setBackgroundColor(p.blueDark); setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(2)) }
        val tabs = listOf(R.string.tab_chats to R.drawable.ic_chat, R.string.tab_calls to R.drawable.ic_call, R.string.tab_friends to R.drawable.ic_group, R.string.tab_settings to R.drawable.ic_settings)
        for ((i, t) in tabs.withIndex()) {
            val b = ui.vertical().apply {
                gravity = Gravity.CENTER; minimumHeight = ui.dp(64); isClickable = true; isFocusable = true
                background = ui.ripple(null, 0xFFFFFFFF.toInt())
                addView(ImageView(context).apply { setImageResource(t.second); imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt()); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
                // Напис не впирається в край: поля з обох боків, а з великим шрифтом телефона він сам трохи зменшується.
                setPadding(ui.dp(4), 0, ui.dp(4), 0)
                addView(TextView(context).apply {
                    text = getString(t.first); setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER; maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    // Найбільший розмір — 14 sp (росте з налаштуванням шрифту), найменший — 8 dp, щоб довге слово влізло.
                    val maxPx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics).toInt()
                    setAutoSizeTextTypeUniformWithConfiguration(ui.dp(8), maxOf(maxPx, ui.dp(9)), 1, android.util.TypedValue.COMPLEX_UNIT_PX)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(22)))
                setOnClickListener { showTab(i) }
            }
            tabButtons.add(b)
            bar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return bar
    }

    private fun showTab(i: Int) {
        tab = i
        val names = listOf(R.string.tab_chats, R.string.tab_calls, R.string.tab_friends, R.string.tab_settings)
        for ((j, b) in tabButtons.withIndex()) {
            b.isSelected = j == i
            b.contentDescription = getString(R.string.tab_desc, getString(names[j]), j + 1, 4) + if (j == i) ", " + getString(R.string.selected) else ""
            b.background = if (j == i) ui.ripple(ui.rounded(0x33FFFFFF, 0), 0xFFFFFFFF.toInt()) else ui.ripple(null, 0xFFFFFFFF.toInt())
            (b.getChildAt(1) as TextView).setTypeface(null, if (j == i) Typeface.BOLD else Typeface.NORMAL)
        }
        content.removeAllViews()
        chatAdapter = null; friendsView = null; callsList = null
        when (i) {
            0 -> content.addView(chatsView())
            1 -> content.addView(callsView())
            2 -> content.addView(FriendsView(this).also { friendsView = it }.view)
            3 -> content.addView(SettingsMenu.build(this))
        }
    }

    // ---------------- Чати

    private fun chatsView(): View {
        val frame = FrameLayout(this)
        val col = ui.vertical()
        val search = ui.input(getString(R.string.search)).apply { contentDescription = getString(R.string.search_chats) }
        col.addView(LinearLayout(this).apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8)); addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        val list = ListView(this).apply { divider = null; setSelector(android.R.color.transparent) }
        val empty = ui.text(getString(R.string.no_chats), 17, p.text2).apply { gravity = Gravity.CENTER; setPadding(ui.dp(24), ui.dp(40), ui.dp(24), ui.dp(24)) }
        val adapter = ChatAdapter(this, empty)
        // Папки й архів (Б12): одна кнопка, щоб не гортати зайвого.
        // Зб. 11, пункт 9: кнопка папки тихіша за самі чати — нижча, без рамки, зі значком; місце для дотику 48 dp.
        val folderBtn = android.widget.Button(this).apply {
            text = getString(R.string.folder_button, folderName(adapter.folder)); isAllCaps = false; textSize = 15f; setTextColor(p.text2)
            minHeight = ui.dp(48); minimumHeight = ui.dp(48); gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(ui.dp(12), 0, ui.dp(12), 0); background = ui.ripple(null, p.text); stateListAnimator = null
            val ic = getDrawable(R.drawable.ic_folder)?.mutate()?.apply { setTint(p.text2); setBounds(0, 0, ui.dp(20), ui.dp(20)) }
            setCompoundDrawablesRelative(ic, null, null, null); compoundDrawablePadding = ui.dp(10)
        }
        folderBtn.setOnClickListener { pickFolder(adapter) { folderBtn.text = getString(R.string.folder_button, folderName(adapter.folder)) } }
        if (Help.enabled(this)) col.addView(ui.button(getString(R.string.help_title), danger = true) { Help.press(this) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(4)) })
        col.addView(folderBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(4), 0, ui.dp(12), 0) })
        list.setOnItemLongClickListener { _, _, pos, _ -> val acts = adapter.actions(adapter.items[pos]); choose(getString(R.string.chat_actions), acts.map { it.first }) { acts[it].second() }; true }
        chatAdapter = adapter
        list.adapter = adapter
        list.emptyView = empty
        list.setOnItemClickListener { _, _, pos, _ -> openChat(adapter.items[pos].id) }
        col.addView(empty)
        col.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { adapter.filter = s.toString(); adapter.reload() }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
        frame.addView(col)
        // Кнопка «Створити» внизу праворуч
        val fab = ImageButton(this).apply {
            setImageResource(R.drawable.ic_add); imageTintList = ColorStateList.valueOf(p.onYellow); contentDescription = getString(R.string.create)
            background = ui.ripple(android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(p.yellow) }, p.onYellow)
            elevation = ui.dp(6).toFloat()
            setOnClickListener { createMenu() }
        }
        frame.addView(fab, FrameLayout.LayoutParams(ui.dp(64), ui.dp(64), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, ui.dp(20), ui.dp(20)) })
        return frame
    }

    private fun folderName(f: String) = when (f) {
        "all" -> getString(R.string.folder_all); "personal" -> getString(R.string.folder_personal)
        "groups" -> getString(R.string.folder_groups); "archive" -> getString(R.string.folder_archive); else -> f
    }

    private fun pickFolder(adapter: ChatAdapter, done: () -> Unit) {
        val keys = listOf("all", "personal", "groups") + m.folders() + "archive"
        val labels = keys.map { folderName(it) } + getString(R.string.folder_new) + getString(R.string.folders_manage)
        choose(getString(R.string.folder_button, folderName(adapter.folder)), labels) { i ->
            when {
                i < keys.size -> { adapter.folder = keys[i]; adapter.reload(); done(); say(folderName(keys[i])) }
                i == keys.size -> askLine(getString(R.string.folder_new), getString(R.string.folder_name), getString(R.string.save)) { n ->
                    if (n.isNotEmpty()) { m.addFolder(n); adapter.folder = n.replace("|", "/"); adapter.reload(); done() }
                }
                else -> {
                    val fs = m.folders()
                    if (fs.isEmpty()) { info(getString(R.string.folders_manage), getString(R.string.folder_none)); return@choose }
                    choose(getString(R.string.folders_manage), fs.map { getString(R.string.folder_delete, it) }) { j ->
                        confirm(getString(R.string.folder_delete, fs[j]), getString(R.string.folder_delete_q, fs[j]), getString(R.string.delete)) {
                            m.removeFolder(fs[j]); if (adapter.folder == fs[j]) adapter.folder = "all"; adapter.reload(); done()
                        }
                    }
                }
            }
        }
    }

    fun openChat(id: String) = startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", id))

    private fun createMenu() {
        choose(getString(R.string.create), listOf(getString(R.string.new_chat), getString(R.string.new_group), getString(R.string.new_channel))) { i ->
            when (i) {
                0 -> pickFriend(getString(R.string.new_chat)) { c -> m.ensureDirectChat(c.id); openChat(c.id) }
                1 -> startActivity(Intent(this, GroupCreateActivity::class.java))
                2 -> startActivity(Intent(this, GroupCreateActivity::class.java).putExtra("channel", true))
            }
        }
    }

    fun pickFriend(title: String, onPick: (Contact) -> Unit) {
        val friends = m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }
        if (friends.isEmpty()) { info(title, getString(R.string.no_friends_yet)); return }
        choose(title, friends.map { it.name }) { onPick(friends[it]) }
    }

    // ---------------- Дзвінки

    private var callsList: LinearLayout? = null

    /** Вкладка «Дзвінки»: вхідні, вихідні, пропущені. Один дотик — передзвонити тим самим видом дзвінка. */
    private fun callsView(): View {
        val col = ui.vertical(16)
        col.addView(ui.title(getString(R.string.tab_calls)))
        // Без Firebase дзвінок доходить лише тоді, коли програма на зв'язку (2.7): кажемо про це чесно.
        if (!m.settingBool("always_connected", false) && !Push.working(this))
            col.addView(ui.text(getString(R.string.calls_need_always), 16, p.text2))
        col.addView(ui.button(getString(R.string.calls_new), quiet = true) {
            pickFriend(getString(R.string.calls_new)) { f -> choose(f.name, listOf(getString(R.string.voice_call), getString(R.string.video_call))) { CallActivity.start(this, f.id, it == 1) } }
        })
        val list = ui.vertical().also { callsList = it }
        col.addView(list)
        fillCalls(list)
        return ui.scroll(col)
    }

    private fun callTime(ts: Long): String = if (DateUtils.isToday(ts)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
        else Lang.date(this, "dMMMMHHmm", ts)

    private fun fillCalls(list: LinearLayout) {
        list.removeAllViews()
        val log = m.callLog()
        if (log.isEmpty()) { list.addView(ui.text(getString(R.string.calls_empty), 17, p.text2)); return }
        for (c in log) {
            val name = m.chatTitle(c.peer)
            val kind = getString(if (c.video) R.string.video_call else R.string.voice_call)
            val res = when (c.result) {
                "answered" -> getString(if (c.outgoing) R.string.call_log_out else R.string.call_log_in) + (if (c.duration > 0) ", " + CallActivity.formatDuration(c.duration) else "")
                "missed" -> getString(R.string.call_log_missed)
                "rejected" -> getString(if (c.outgoing) R.string.call_log_declined_by else R.string.call_log_declined)
                "no_answer" -> getString(R.string.call_log_no_answer)
                "busy" -> getString(R.string.call_log_busy)
                "not_allowed" -> getString(R.string.call_log_not_allowed)
                "cancelled" -> getString(R.string.call_log_cancelled)
                else -> getString(R.string.call_log_failed)
            }
            val missed = c.result == "missed"
            val row = ui.horizontal().apply {
                setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10)); minimumHeight = ui.dp(64); background = ui.ripple(null); isClickable = true; isFocusable = true
                contentDescription = "$name, $res, $kind, ${callTime(c.ts)}. " + getString(R.string.call_back_hint)
                setOnClickListener { CallActivity.start(this@MainActivity, c.peer, c.video) }
                setOnLongClickListener {
                    choose(name, listOf(getString(R.string.voice_call), getString(R.string.video_call), getString(R.string.write_message))) { i ->
                        when (i) { 0 -> CallActivity.start(this@MainActivity, c.peer, false); 1 -> CallActivity.start(this@MainActivity, c.peer, true)
                            else -> startActivity(Intent(this@MainActivity, ChatActivity::class.java).putExtra("chat", c.peer)) }
                    }; true
                }
            }
            row.addView(ui.avatar(name, c.peer, photo = m.avatarFile(c.peer)))
            val mid = ui.vertical().apply { setPadding(ui.dp(14), 0, ui.dp(8), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            mid.addView(TextView(this).apply { text = name; textSize = 18f; setTextColor(if (missed) p.danger else p.text); setTypeface(null, Typeface.BOLD) })
            // Зб. 11, пункт 9: стрілка — вихідний, вхідний, пропущений (червоним). Для диктора рядок той самий.
            val arrow = when { missed -> R.drawable.ic_call_missed; c.outgoing -> R.drawable.ic_call_made; else -> R.drawable.ic_call_received }
            val line = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(android.widget.ImageView(this).apply { setImageResource(arrow); imageTintList = android.content.res.ColorStateList.valueOf(if (missed) p.danger else p.text2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)).apply { marginEnd = ui.dp(6) })
            line.addView(TextView(this).apply { text = "$res · $kind · ${callTime(c.ts)}"; textSize = 15f; setTextColor(if (missed) p.danger else p.text2) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            mid.addView(line)
            row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(android.widget.ImageView(this).apply { setImageResource(if (c.video) R.drawable.ic_videocam else R.drawable.ic_call); imageTintList = android.content.res.ColorStateList.valueOf(p.blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)))
            list.addView(row)
        }
        list.addView(ui.button(getString(R.string.calls_clear), quiet = true) { confirm(getString(R.string.calls_clear), getString(R.string.calls_clear_q), getString(R.string.delete)) { m.clearCallLog() } })
    }
}

/** Рядок чату: диктор читає цілим, наприклад «Ірина, 2 нових, голосове, 21:40». */
class ChatAdapter(private val a: BaseActivity, private val empty: View) : BaseAdapter() {
    var items: List<Chat> = emptyList()
    var filter = ""
    var folder = "all"
    private val ui = a.ui
    private val p = a.p

    fun reload() {
        val mm = a.app.messenger
        // 11.6: «Збережене» в чатах лише тоді, коли в ньому щось є (або чернетка); інакше воно лише в «Моєму профілі».
        val shown = mm.chatList().filter { if (it.id == ChatKind.SAVED_ID) it.draft.isNotEmpty() || mm.savedHasContent() else it.lastTs > 0 || it.kind == ChatKind.GROUP || it.draft.isNotEmpty() }
        val all = shown.filter {
            when (folder) {
                "archive" -> it.archived
                "all" -> !it.archived
                "personal" -> !it.archived && it.kind != ChatKind.GROUP
                "groups" -> !it.archived && it.kind == ChatKind.GROUP
                else -> !it.archived && it.folder == folder
            }
        }
        items = if (filter.isBlank()) all else all.filter { it.title.contains(filter, true) || it.lastText.contains(filter, true) }
        notifyDataSetChanged()
    }

    init { reload() }

    override fun getCount() = items.size
    override fun getItem(i: Int) = items[i]
    override fun getItemId(i: Int) = items[i].id.hashCode().toLong()

    override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
        val c = items[i]
        val row = ui.horizontal().apply { setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10)); minimumHeight = ui.dp(72); background = ui.ripple(null) }
        row.addView(ui.avatar(c.title, c.id, photo = a.app.messenger.avatarFile(c.id)))
        val mid = ui.vertical().apply { setPadding(ui.dp(14), 0, ui.dp(8), 0) }
        val top = ui.horizontal()
        top.addView(TextView(a).apply { text = c.title; textSize = 18f; setTextColor(p.text); setTypeface(null, Typeface.BOLD); maxLines = 1 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(a).apply { text = time(c.lastTs); textSize = 14f; setTextColor(p.text2) })
        mid.addView(top)
        val bottom = ui.horizontal()
        val preview = when {
            c.draft.isNotEmpty() -> a.getString(R.string.draft_prefix, c.draft)
            c.lastOutgoing && c.lastText.isNotEmpty() -> a.getString(R.string.you_prefix, c.lastText)
            else -> c.lastText
        }
        bottom.addView(TextView(a).apply { text = preview; textSize = 16f; setTextColor(p.text2); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (c.pinned) bottom.addView(ImageView(a).apply { setImageResource(R.drawable.ic_push_pin); imageTintList = ColorStateList.valueOf(p.text2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)))
        if (c.isMuted()) bottom.addView(ImageView(a).apply { setImageResource(R.drawable.ic_volume_off); imageTintList = ColorStateList.valueOf(p.text2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)))
        if (c.unread > 0) bottom.addView(ui.badge(c.unread))
        mid.addView(bottom)
        row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val parts = mutableListOf(c.title)
        if (c.unread > 0) parts.add(a.resources.getQuantityString(R.plurals.new_count, c.unread, c.unread))
        if (preview.isNotEmpty()) parts.add(preview)
        if (c.lastTs > 0) parts.add(time(c.lastTs))
        if (c.pinned) parts.add(a.getString(R.string.pinned))
        if (c.isMuted()) parts.add(mutedText(a, c))
        mid.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        row.contentDescription = parts.joinToString(", ")
        row.accessibilityActions(actions(c))
        return row
    }

    fun actions(c: Chat): List<Pair<String, () -> Unit>> {
        val m = a.app.messenger
        val l = mutableListOf<Pair<String, () -> Unit>>(
            a.getString(if (c.pinned) R.string.unpin else R.string.pin) to { m.setPinned(c.id, !c.pinned) },
            a.getString(if (c.isMuted()) R.string.unmute else R.string.mute) to { a.muteChat(c.id) { reload() } },
        )
        if (c.id != ChatKind.SAVED_ID) l.add(a.getString(if (c.archived) R.string.archive_out else R.string.archive_in) to {
            m.setArchived(c.id, !c.archived); reload()
            if (!c.archived) a.say(a.getString(R.string.archived_done))
        })
        // «Додатково» (Ґ) прямо з рядка: відкриває чат і одразу його меню.
        l.add(0, a.getString(R.string.extra_menu) to { a.startActivity(android.content.Intent(a, ChatActivity::class.java).putExtra("chat", c.id).putExtra("extra_menu", true)) })
        l.add(a.getString(R.string.folder_move) to {
            val fs = m.folders()
            a.choose(a.getString(R.string.folder_move), listOf(a.getString(R.string.folder_none)) + fs + a.getString(R.string.folder_new)) { i ->
                when {
                    i == 0 -> { m.setFolder(c.id, ""); reload() }
                    i <= fs.size -> { m.setFolder(c.id, fs[i - 1]); reload(); a.say(a.getString(R.string.folder_moved, fs[i - 1])) }
                    else -> a.askLine(a.getString(R.string.folder_new), a.getString(R.string.folder_name), a.getString(R.string.save)) { n ->
                        if (n.isNotEmpty()) { m.addFolder(n); m.setFolder(c.id, n.replace("|", "/")); reload() }
                    }
                }
            }
        })
        return l
    }

    private fun time(ts: Long): String = if (ts == 0L) "" else if (DateUtils.isToday(ts)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
        else Lang.date(a, "dMMM", ts)
}
