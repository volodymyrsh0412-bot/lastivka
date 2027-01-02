package ua.lastivka.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.app.AlertDialog
import android.text.format.DateUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import ua.lastivka.core.Event
import ua.lastivka.core.model.ChatKind
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Чат: старіші повідомлення вище, нові нижче. Відкривається на першому непрочитаному. */
class ChatActivity : BaseActivity() {
    private lateinit var chatId: String
    private var nhUnread = 0
    private var isGroup = false
    private lateinit var list: ListView
    private lateinit var adapter: MessageAdapter
    private lateinit var input: EditText
    private lateinit var actionBtn: ImageButton
    private lateinit var attachBtn: ImageButton
    private lateinit var emojiPanel: EmojiPanel
    private lateinit var subtitle: TextView
    private lateinit var announcer: TextView
    private lateinit var replyBar: LinearLayout
    private lateinit var recordBar: LinearLayout
    private lateinit var previewBar: LinearLayout
    /** Записане голосове, яке ще не надіслано (прослухати перед надсиланням, Б2). */
    private var pendingVoice: Pair<java.io.File, Long>? = null
    private var ear: EarRaise? = null
    /** Запис почався біля вуха: коли телефон опустять, запис закінчиться. */
    private var earRecording = false
    private lateinit var recordTime: TextView
    private var replyTo: Message? = null
    private var replyQuote = ""                       // 12 (ніч), 22.7: відповідь на уривок
    internal val revealed = HashSet<String>()         // повідомлення, де відкрили схований текст
    /** 11.6: повідомлення, на якому стоїть фокус диктора. */
    private var a11yMsg: String? = null
    private var editing: Message? = null
    private val recorder by lazy { VoiceRecorder(this) }
    private val listener: (Event) -> Unit = { e -> runOnUiThread { onEvent(e) } }
    private var firstLoad = true
    private var isSaved = false
    /** Вибрана тема групи (Д): null — усі повідомлення, "" — «Загальна». */
    private var currentTopic: String? = null
    private var commentsOf: String? = null
    private val seenSent = HashSet<String>()
    private var viewCounts: Map<String, Int> = emptyMap()
    private lateinit var pinnedBar: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        // Зб. 10: сповіщення з іншого акаунта — спершу перемкнути акаунт.
        if (intent.hasExtra("account")) app.switchAccount(intent.getIntExtra("account", app.current))
        super.onCreate(savedInstanceState)
        // Зб. 10, 13В: поки диктор говорить (будь-яка подія для нього в цьому вікні), машинка стихає.
        (window.decorView as? ViewGroup)?.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: android.view.accessibility.AccessibilityEvent): Boolean {
                Typewriter.lastSpeech = System.currentTimeMillis()
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        chatId = intent.getStringExtra("chat") ?: run { finish(); return }
        nhUnread = m.store.chat(chatId)?.unread ?: 0 // 12 (ніч): для «Спитай Ніку» — що було непрочитаним, коли чат відкрили
        isGroup = m.store.group(chatId) != null || m.store.chat(chatId)?.kind == ChatKind.GROUP
        isSaved = chatId == ChatKind.SAVED_ID
        // Тему відкрито з екрана тем (3.3): «Назад» повертає до списку тем.
        if (intent.hasExtra("topic")) currentTopic = intent.getStringExtra("topic")
        // 4.1: коментарі (у каналі) і гілка відповідей (у групі) — окремий екран, як чат.
        commentsOf = intent.getStringExtra("comments_of")
        val root = ui.vertical()
        root.addView(header())
        pinnedBar = ui.text("", 15, p.text).apply {
            setBackgroundColor(p.surface); setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)); visibility = View.GONE
            minHeight = ui.dp(48); gravity = Gravity.CENTER_VERTICAL; maxLines = 2
            isClickable = true; isFocusable = true; background = ui.ripple(android.graphics.drawable.ColorDrawable(p.surface)); setOnClickListener { showPinned() }
        }
        root.addView(pinnedBar)
        strip = PlayerStrip(this) { refreshPlaying() }
        root.addView(strip.view)
        // Озвучення нових повідомлень без перестрибування фокуса диктора.
        announcer = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; textSize = 1f; setTextColor(0) }
        root.addView(announcer, LinearLayout.LayoutParams(1, 1))
        list = ListView(this).apply {
            divider = null; setSelector(android.R.color.transparent); transcriptMode = AbsListView.TRANSCRIPT_MODE_NORMAL
            isStackFromBottom = true; setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)); clipToPadding = false
            if (m.settingBool("pattern", true)) background = if (p.scene.isEmpty()) EmbroideryDrawable(p, resources.displayMetrics.density) else SceneDrawable(p, resources.displayMetrics.density, resources.displayMetrics.heightPixels)
        }
        ChatSounds.warm(this)
        adapter = MessageAdapter(this)
        list.adapter = adapter
        // 11.6: на якому повідомленні стоїть фокус диктора — щоб після «видалити в обох» перейти на сусіднє, а не на початок.
        list.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: android.view.accessibility.AccessibilityEvent): Boolean {
                if (event.eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
                    val pos = try { list.getPositionForView(child) } catch (e: Exception) { -1 }
                    a11yMsg = adapter.items.getOrNull(pos)?.msgId
                }
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        // Подвійний дотик — головна дія (грати, відкрити); подвійний дотик з утриманням — меню дій (1.1).
        list.setOnItemClickListener { _, _, pos, _ -> primaryAction(adapter.items[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ -> messageMenu(adapter.items[pos]); true }
        // Порожній чат: напис замість порожнього екрана.
        val listBox = FrameLayout(this)
        listBox.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val empty = ui.text(getString(R.string.empty_chat), 18, p.text2).apply { gravity = Gravity.CENTER; setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24)) }
        listBox.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        list.emptyView = empty
        root.addView(listBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        replyBar = ui.horizontal().apply { setBackgroundColor(p.surface); setPadding(ui.dp(12), ui.dp(4), ui.dp(4), ui.dp(4)); visibility = View.GONE }
        root.addView(replyBar)
        recordBar = recordPanel()
        root.addView(recordBar)
        previewBar = previewPanel()
        root.addView(previewBar)
        val bottom = bottomBar()
        root.addView(bottom)
        // 12 (ніч), розділ 21: панель емодзі на місці клавіатури.
        emojiPanel = EmojiPanel(this, input)
        root.addView(emojiPanel.view)
        // Канал (Е): підписник не пише дописів — замість поля пояснення, як коментувати.
        m.store.group(chatId)?.takeIf { it.channel && !it.isAdmin(m.userId) }?.let {
            bottom.visibility = View.GONE
            root.addView(ui.text(getString(R.string.channel_readonly), 16, p.text2).apply { setBackgroundColor(p.surface); setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) })
        }
        setContentView(root)
        input.setText(m.store.chat(chatId)?.draft ?: "")
        app.main.postDelayed({ handleNika(intent) }, 600)
        // 12 (ніч): відкрити на певному повідомленні (хештег, нагадування).
        intent.getStringExtra("focus")?.let { f -> app.main.postDelayed({ if (!isFinishing) focusMessage(f) }, 500) }
        if (intent.getBooleanExtra("extra_menu", false)) app.main.postDelayed({ if (!isFinishing) moreMenu() }, 400)
    }

    @Deprecated("Activity.onBackPressed")
    override fun onBackPressed() {
        if (::emojiPanel.isInitialized && emojiPanel.isShown) { emojiPanel.hide(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (i.getStringExtra("chat") == chatId) handleNika(i) else { finish(); startActivity(i) }
    }

    /** Команди від Ніки: прослухати останнє голосове, почати запис, надіслати, скасувати. */
    private fun handleNika(i: Intent) {
        when (i.getStringExtra("nika")) {
            "play_last_voice" -> adapter.items.lastOrNull { it.kind == MsgKind.VOICE && !it.outgoing && !it.deleted }?.let { playVoice(it) } ?: say(getString(R.string.no_voice))
            "record_start" -> if (!recorder.recording) startRecording()
            "record_send" -> if (recorder.recording) stopRecording(send = true)
            "record_cancel" -> if (recorder.recording) stopRecording(send = false)
        }
        i.removeExtra("nika")
    }

    override fun onStart() {
        super.onStart()
        strip.start()
        app.openChat = chatId
        m.openChatId = chatId
        app.notifier.cancelChat(chatId)
        m.setComposeContext(chatId, currentTopic, commentsOf)
        commentsOf?.let { c -> bg { m.markCommentsRead(chatId, c) } }
        m.addListener(listener)
        reload()
        if (!isSaved) bg { m.markRead(chatId); if (isGroup) m.markTopicRead(chatId, currentTopic) }
        if (!isGroup && !isSaved) bg { try { m.fetchProfile(chatId); runOnUiThread { updateSubtitle() } } catch (e: Exception) { } }
    }

    override fun onResume() {
        super.onResume()
        if (m.settingBool("raise_to_record", false)) {
            ear = EarRaise(this, { raisedToEar() }, { loweredFromEar() }).also { it.start() }
        }
    }

    override fun onPause() {
        super.onPause()
        ear?.stop(); ear = null
    }

    /** Телефон піднесли до вуха: спершу непрослухане голосове, інакше запис. */
    private fun raisedToEar() {
        vibrateShort()
        val unheard = adapter.items.firstOrNull { it.kind == MsgKind.VOICE && !it.outgoing && !m.isHeard(it) }
        if (unheard != null) { playVoice(unheard, earpiece = true); return }
        if (!recorder.recording && pendingVoice == null) { earRecording = true; startRecording(quiet = true) }
    }

    private fun loweredFromEar() {
        if (earRecording && recorder.recording) { earRecording = false; vibrateShort(); stopRecording(send = true) }
        else if (VoicePlayer.playing) VoicePlayer.stop()
    }

    private fun vibrateShort() {
        try {
            val v = getSystemService(android.os.Vibrator::class.java) ?: return
            v.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) { }
    }

    override fun onStop() {
        super.onStop()
        strip.stop()
        app.openChat = null
        m.openChatId = null
        m.removeListener(listener)
        m.setDraft(chatId, input.text.toString())
        bg { m.sendTyping(chatId, "") }
        Typewriter.stop()
        if (recorder.recording) { recorder.cancel(); endRecordSession() }
    }

    // ---------- зб. 10, 13В: хто друкує
    private val typists = HashMap<String, Pair<String, Long>>()
    private var typingView: TextView? = null

    private fun onTypingEvent(e: Event.Typing) {
        if (e.chatId != chatId) return
        if (e.state.isEmpty()) typists.remove(e.user) else typists[e.user] = e.state to System.currentTimeMillis() + 6000
        showTyping()
        app.main.postDelayed({ showTyping() }, 6100)
    }

    private fun showTyping() {
        val now = System.currentTimeMillis()
        typists.entries.removeAll { it.value.second < now }
        val tv = typingView ?: return
        if (typists.isEmpty()) { tv.visibility = View.GONE; Typewriter.stop(); return }
        val voice = typists.values.all { it.first == "v" }
        val names = typists.keys.map { m.senderName(chatId, it) }
        tv.text = when {
            !isGroup -> getString(if (voice) R.string.typing_voice else R.string.typing)
            names.size == 1 -> getString(if (voice) R.string.typing_voice_who else R.string.typing_who, names[0])
            else -> getString(R.string.typing_many, names.joinToString(", "))
        }
        tv.visibility = View.VISIBLE
        // Машинка — лише коли друкують текст (голосове записують беззвучно).
        if (typists.values.any { it.first == "t" }) Typewriter.start(this) else Typewriter.stop()
    }

    private fun onEvent(e: Event) {
        when (e) {
            is Event.Typing -> onTypingEvent(e)
            is Event.MessagesChanged -> if (e.chatId == chatId) reload()
            // 11.6: повідомлення зникло без напису. Якщо фокус диктора стояв на ньому — на сусіднє; диктор сам нічого не каже.
            is Event.Deleted -> if (e.chatId == chatId) {
                val idx = adapter.items.indexOfFirst { it.msgId == e.msgId }
                val focused = a11yMsg == e.msgId
                if (replyTo?.msgId == e.msgId) clearReply()
                reload()
                if (focused && idx >= 0 && adapter.items.isNotEmpty()) {
                    val n = idx.coerceAtMost(adapter.items.size - 1)
                    list.postDelayed({ list.getChildAt(n - list.firstVisiblePosition)?.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 150)
                }
            }
            is Event.Incoming -> if (e.chat.id == chatId) {
                val what = when (e.message.kind) { MsgKind.VOICE -> getString(R.string.kind_voice); MsgKind.PHOTO -> getString(R.string.kind_photo); MsgKind.FILE -> getString(R.string.kind_file); else -> e.message.text }
                if (!VoicePlayer.playing) announce(getString(R.string.new_from, e.senderName, what))
                ChatSounds.play(this, "received")
                bg { m.markRead(chatId); if (isGroup && (currentTopic == null || currentTopic == e.message.topic)) m.markTopicRead(chatId, e.message.topic) }
                VoicePlayer.append(this, e.message)
            }
            is Event.GroupChanged -> if (e.group == chatId) updateSubtitle()
            else -> {}
        }
    }

    // Зб. 10: під час запису програма мовчить, щоб голос диктора не потрапив у голосове.
    private fun announce(text: String) { if (VoiceRecorder.active) return; Typewriter.lastSpeech = System.currentTimeMillis(); announcer.text = text }

    /** Після запису, коли далі грати нічого, фокус диктора повертається на його повідомлення (1.4). */
    private fun focusMessage(msgId: String) {
        val idx = adapter.items.indexOfFirst { it.msgId == msgId }
        if (idx < 0) return
        list.setSelection(idx)
        list.postDelayed({ list.getChildAt(idx - list.firstVisiblePosition)?.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 300)
    }

    private fun reload() {
        val keepFocus = currentFocus
        m.sweepExpired()
        val pins = m.pinnedMessages(chatId)
        if (pins.isEmpty()) pinnedBar.visibility = View.GONE
        else { pinnedBar.text = getString(R.string.pinned_bar, m.previewText(pins.last()).take(80)); pinnedBar.visibility = View.VISIBLE }
        val g0 = m.store.group(chatId)
        val all = m.messages(chatId)
        val cmt = commentsOf
        adapter.items = all.filter { msg ->
            // 4.1: на екрані коментарів — сам допис і коментарі до нього; у стрічці коментарів немає.
            if (cmt != null) return@filter msg.msgId == cmt || msg.commentOf == cmt
            if (g0 != null && msg.commentOf.isNotEmpty()) return@filter false
            // 6.1: заборонене адміністратором від учасника не показуємо, навіть якщо стара програма його надіслала.
            if (g0 != null && !msg.outgoing && msg.kind != MsgKind.SYSTEM && !g0.isAdmin(msg.sender) && !g0.perm((if (msg.commentOf.isNotEmpty()) "c_" else "m_") + kindKey(msg))) return@filter false
            val t = currentTopic
            t == null || msg.kind == MsgKind.SYSTEM || msg.topic == t
        }
        refreshList()
        // 5.1: канал — рахуємо перегляди (кожен учасник один раз) і показуємо їх, якщо адміністратор увімкнув.
        if (g0?.channel == true && commentsOf == null) {
            val posts = adapter.items.filter { it.commentOf.isEmpty() && it.kind != MsgKind.SYSTEM }.map { it.msgId }
            val fresh = posts.filter { seenSent.add(it) }
            bg {
                m.markPostsSeen(chatId, fresh)
                if (g0.perm("views")) { val v = m.viewCounts(chatId, posts.takeLast(100)); runOnUiThread { viewCounts = v; refreshList() } }
            }
        }
        if (firstLoad) {
            firstLoad = false
            val first = m.firstUnread(chatId)
            val idx = if (first != null) adapter.items.indexOfFirst { it.localId == first.localId } else adapter.items.size - 1
            if (idx >= 0) list.setSelection(idx)
        }
        keepFocus?.let { if (it === input) input.requestFocus() }
        updateSubtitle()
    }

    // ---------- зверху: «Назад», ім'я, коли був у мережі, виклики, «Ще»

    private fun header(): LinearLayout {
        val bar = ui.horizontal().apply { setBackgroundColor(p.blueDark); setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)); minimumHeight = ui.dp(64) }
        val white = 0xFFFFFFFF.toInt()
        bar.addView(ui.icon(R.drawable.ic_arrow_back, getString(R.string.back), white) { finish() })
        val col = ui.vertical().also { headerInfo = it }.apply { setPadding(ui.dp(8), 0, 0, 0); minimumHeight = ui.dp(48); gravity = Gravity.CENTER_VERTICAL; isFocusable = true; background = ui.ripple(null, white); isClickable = true
            setOnClickListener { openInfo() } }
        col.addView(TextView(this).apply { text = if (commentsOf != null) getString(if (m.store.group(chatId)?.channel == true) R.string.comments_screen else R.string.thread_screen, m.chatTitle(chatId))
            else if (isGroup && currentTopic != null) getString(R.string.topic_header, m.chatTitle(chatId), topicName(currentTopic)) else m.chatTitle(chatId); setTextColor(white); textSize = 19f; setTypeface(null, Typeface.BOLD); maxLines = 1
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        subtitle = TextView(this).apply { setTextColor(0xFFDDE7F5.toInt()); textSize = 14f; maxLines = 1 }
        col.addView(subtitle)
        // «друкує…» — окремий рядок; диктор читає його лише тоді, коли людина сама на нього наведе.
        typingView = TextView(this).apply { setTextColor(0xFFFFE08A.toInt()); textSize = 14f; maxLines = 1; visibility = View.GONE; isFocusable = true }
        col.addView(typingView)
        bar.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(ui.icon(R.drawable.ic_more_vert, getString(R.string.extra_menu), white) { moreMenu() })
        // Дзвінки лише один на один і лише з другом (групові кімнати — розділ 10.1, поки що немає).
        if (!isSaved && !isGroup) {
            bar.addView(ui.icon(R.drawable.ic_call, getString(R.string.voice_call), white) { CallActivity.start(this, chatId, false) })
            bar.addView(ui.icon(R.drawable.ic_videocam, getString(R.string.video_call), white) { CallActivity.start(this, chatId, true) })
        }
        return bar
    }

    private var headerInfo: View? = null

    private fun updateSubtitle() {
        val gi = m.store.group(chatId)
        val t = if (isSaved) getString(R.string.saved_sub)
        else if (gi?.channel == true) getString(R.string.channel_sub, gi.members.size)
        else if (isGroup && currentTopic != null) getString(R.string.topic_sub, topicName(currentTopic))
        else if (isGroup) {
            val g = m.store.group(chatId)
            if (g == null) "" else if (g.left) getString(R.string.group_left_status) else resources.getQuantityString(R.plurals.members, g.members.size, g.members.size)
        } else {
            val c = m.store.contact(chatId)
            when {
                c == null -> ""
                c.state == "deleted" -> getString(R.string.account_deleted)
                c.state == "blocked" -> getString(R.string.blocked)
                c.keyChanged -> getString(R.string.key_changed_short)
                c.lastSeen > 0 && System.currentTimeMillis() - c.lastSeen < 2 * 60_000 -> getString(R.string.online)
                c.lastSeen > 0 -> getString(R.string.last_seen, DateUtils.getRelativeTimeSpanString(c.lastSeen))
                else -> ""
            }
        }
        subtitle.text = t
        headerInfo?.contentDescription = listOf(m.chatTitle(chatId), t).filter { it.isNotEmpty() }.joinToString(", ")
        subtitle.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 3.1: «Учасники», «Запросити», «Налаштування групи» відкривають саме своє місце на екрані групи. */
    private fun openGroup(show: String) = startActivity(Intent(this, GroupActivity::class.java).putExtra("group", chatId).putExtra("show", show))

    private fun openInfo() {
        if (m.rooms.isRoom(chatId)) { startActivity(Intent(this, RoomActivity::class.java).putExtra("room", chatId)); return }
        if (isGroup) startActivity(Intent(this, GroupActivity::class.java).putExtra("group", chatId))
        else startActivity(Intent(this, ContactActivity::class.java).putExtra("user", chatId))
    }

    /**
     * «Додатково» (Ґ): одна кнопка біля назви чату. Те саме є дією в рядку списку чатів.
     * У групі — з учасниками й налаштуваннями групи (лише адміністратор), у чаті на двох — без них.
     */
    private fun moreMenu() {
        val chat = m.store.chat(chatId) ?: return
        // 12: чат кімнати «Вітальні» — без тем, учасників і налаштувань групи: усе це на екрані кімнати.
        if (m.rooms.isRoom(chatId)) {
            val ri = listOf(getString(R.string.search_in_chat) to { searchInChat() }, getString(R.string.room_open) to { openInfo() })
            choose(getString(R.string.more), ri.map { it.first }) { ri[it].second() }
            return
        }
        val g = m.store.group(chatId)
        val admin = g?.isAdmin(m.userId) == true
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items.add(getString(R.string.search_in_chat) to { searchInChat() })
        // 3.1: поруч із «Теми» — скільки нових; «Наступна тема з новими» — коли відкрито тему.
        if (isGroup && g?.channel != true && currentTopic != null) m.nextUnreadTopic(chatId, currentTopic)?.let { nt ->
            items.add(0, getString(R.string.topic_next_unread, topicName(nt), m.topicUnread(chatId, nt)) to {
                startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", chatId).putExtra("topic", nt)); finish()
            })
        }
        items.add(getString(R.string.extra_notifications) to {
            val acts = listOf<Pair<String, () -> Unit>>(
                getString(if (chat.isMuted()) R.string.unmute else R.string.mute) to { muteChat(chatId) },
                getString(R.string.chat_sound) to { startActivity(Intent(this, SoundsActivity::class.java).putExtra("chat", chatId)) })
            choose(getString(R.string.extra_notifications), acts.map { it.first }) { acts[it].second() }
        })
        if (isGroup && m.store.group(chatId)?.channel != true) {
            val n = m.topicsUnread(chatId)
            items.add(0, (if (n > 0) getString(R.string.topics_with_new, n) else getString(R.string.topics_title)) to { startActivity(Intent(this, TopicsActivity::class.java).putExtra("group", chatId)) })
        }
        if (isGroup) items.add(getString(R.string.extra_members_n, g?.members?.size ?: 0) to { openGroup("members") })
        // 6.4: де мене згадали або відповіли мені.
        if (isGroup) { val ment = m.mentionsOfMe(chatId); items.add(getString(R.string.mentions_row, ment.size) to {
            if (ment.isEmpty()) info(getString(R.string.mentions_row, 0), getString(R.string.mentions_none))
            else choose(getString(R.string.mentions_row, ment.size), ment.map { "${m.senderName(it.chatId, it.sender)}: ${m.previewText(it).take(80)}" }) { i ->
                val msg = ment[i]
                if (msg.commentOf.isNotEmpty()) startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", chatId).putExtra("comments_of", msg.commentOf))
                else { if (currentTopic != null && msg.topic != currentTopic) { currentTopic = null; reload(); updateSubtitle() }; focusMessage(msg.msgId) }
            }
        }) }
        items.add(getString(R.string.extra_media) to { mediaBrowser() })
        if (NikaHelp.enabled(this)) items.add(getString(R.string.nh_ask_nika) to { askNika() })
        items.add(getString(R.string.pinned_list) to { showPinned() })
        // 12 (ніч), розділ 22.8.
        items.add(getString(R.string.export_title) to { ChatExport.start(this, chatId) })
        val planned = m.scheduled(chatId)
        if (planned.isNotEmpty()) items.add(getString(R.string.scheduled_list, planned.size) to { showScheduled() })
        if (!isSaved) items.add(getString(R.string.autodelete_state, m.ttlText(chat.ttl)) to { autoDelete() })
        if (isGroup && admin) {
            items.add(getString(R.string.extra_invite) to { openGroup("invite") })
            items.add(getString(R.string.extra_group_settings) to { openGroup("settings") })
        } else if (!isGroup && !isSaved) items.add(getString(R.string.extra_invite) to { Invite.show(this) })
        items.add(getString(if (chat.pinned) R.string.unpin else R.string.pin) to { m.setPinned(chatId, !chat.pinned) })
        items.add(getString(R.string.clear_chat) to { confirm(getString(R.string.clear_chat), getString(R.string.clear_chat_q), getString(R.string.clear)) { m.clearChat(chatId) } })
        if (!isSaved) items.add(getString(R.string.extra_report) to { reportChat() })
        if (isGroup && g?.left == false) items.add(getString(R.string.extra_leave) to {
            confirm(getString(R.string.leave_group), getString(R.string.leave_group_q, g.name), getString(R.string.leave)) { task({ m.groupLeave(chatId) }, { finish() }) }
        })
        if (!isGroup && !isSaved) {
            val blocked = m.store.contact(chatId)?.state == "blocked"
            items.add(getString(if (blocked) R.string.unblock else R.string.block) to {
                if (blocked) task({ m.block(chatId, false) }, { toast(getString(R.string.unblocked)) })
                else confirm(getString(R.string.block), getString(R.string.block_q, m.chatTitle(chatId)), getString(R.string.block)) { task({ m.block(chatId, true) }, { toast(getString(R.string.blocked_done)) }) }
            })
            items.add(getString(R.string.safety_code) to { startActivity(Intent(this, ContactActivity::class.java).putExtra("user", chatId).putExtra("code", true)) })
        }
        choose(getString(R.string.extra_menu), items.map { it.first }) { items[it].second() }
    }

    private fun reportChat() {
        val title = if (isGroup) getString(R.string.report_group_title, m.chatTitle(chatId)) else getString(R.string.report_chat_title, m.chatTitle(chatId))
        val e = ui.input(getString(R.string.report_reason), multiline = true)
        AlertDialog.Builder(this).setTitle(title).setView(ui.vertical(20).apply { addView(ui.text(getString(R.string.report_explain), 15, p.text2)); addView(e) })
            .setPositiveButton(R.string.send) { _, _ ->
                val reason = (if (isGroup) getString(R.string.report_group_prefix, m.chatTitle(chatId)) + " " else "") + e.text.toString()
                task({ m.report(chatId, reason) }, { toast(getString(R.string.report_sent)) })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** Файли, фото, голосові й посилання з цього чату, найновіші зверху. */
    private fun mediaBrowser() {
        val all = m.messages(chatId).filter { !it.deleted }.reversed()
        val groups = listOf(
            getString(R.string.media_voice, 0) to all.filter { it.kind == MsgKind.VOICE },
            getString(R.string.media_photo, 0) to all.filter { it.kind == MsgKind.PHOTO },
            getString(R.string.media_files, 0) to all.filter { it.kind == MsgKind.FILE || it.kind == MsgKind.VIDEO },
            getString(R.string.media_links, 0) to all.filter { it.kind == MsgKind.TEXT && Links.find(it.text).isNotEmpty() })
        val labels = listOf(getString(R.string.media_voice, groups[0].second.size), getString(R.string.media_photo, groups[1].second.size),
            getString(R.string.media_files, groups[2].second.size), getString(R.string.media_links, groups[3].second.size))
        choose(getString(R.string.extra_media), labels) { i ->
            val list = groups[i].second
            if (list.isEmpty()) { info(labels[i], getString(R.string.media_empty)); return@choose }
            choose(labels[i], list.map { describe(it) }) { k -> messageMenu(list[k]) }
        }
    }

    // ---------- закріплені, кілька повідомлень, пізніше, без звуку, автовидалення (Б4, Б6, Б7)

    private fun showPinned() {
        val pins = m.pinnedMessages(chatId).reversed()
        if (pins.isEmpty()) { info(getString(R.string.pinned_list), getString(R.string.pinned_none)); return }
        choose(getString(R.string.pinned_list), pins.map { describe(it) }) { i ->
            val idx = adapter.items.indexOfFirst { it.msgId == pins[i].msgId }
            if (idx >= 0) { list.setSelection(idx); list.post { list.getChildAt(idx - list.firstVisiblePosition)?.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) } }
            messageMenu(pins[i])
        }
    }

    private fun selectMany(first: Message) {
        val msgs = adapter.items.filter { it.kind != MsgKind.SYSTEM && !it.deleted }.takeLast(200).reversed()
        val labels = msgs.map { (if (it.msgId == first.msgId) "✓ " else "") + describe(it) }
        pickMany(getString(R.string.select_messages), labels, getString(R.string.next)) { picked0 ->
            val picked = (picked0.map { msgs[it] } + first).distinctBy { it.msgId }.sortedBy { it.ts }
            val mine = picked.filter { it.outgoing }; val others = picked.size - mine.size
            val acts = listOf(getString(R.string.forward), getString(R.string.delete_for_me)) + if (mine.isNotEmpty()) listOf(getString(R.string.delete_for_both)) else emptyList()
            choose(getString(R.string.selected_action, picked.size), acts) { a ->
                if (a == 0) {
                    val chats = m.forwardTargets(chatId)
                    if (chats.isEmpty()) { info(getString(R.string.forward), getString(R.string.no_chats)); return@choose }
                    pickMany(getString(R.string.share_pick), chats.map { it.title }, getString(R.string.send)) { to ->
                        bg { for (t in to) for (msg in picked) try { m.forward(msg, chats[t].id) } catch (e: Exception) { } }
                        toast(getString(R.string.forwarded))
                    }
                } else if (a == 2) confirm(getString(R.string.delete_for_both), if (others == 0) getString(R.string.delete_both_many_q, mine.size) else getString(R.string.delete_both_mixed_q, mine.size, others), getString(R.string.delete)) {
                    // В обох видаляються лише свої; чужі — тільки на цьому телефоні.
                    bg { for (msg in picked) try { if (msg.outgoing) m.deleteForBoth(msg) else m.deleteForMe(msg) } catch (e: Exception) { } }
                } else confirm(getString(R.string.delete_for_me), getString(R.string.delete_selected_q), getString(R.string.delete)) {
                    bg { for (msg in picked) m.deleteForMe(msg) }
                }
            }
        }
    }

    private fun sendSilent() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) { info(getString(R.string.send_silent), getString(R.string.write_first)); return }
        if (!canWrite("text", t)) return
        input.setText("")
        bg { m.sendText(chatId, t, silent = true) }
        ChatSounds.play(this, "sent")
        announce(getString(R.string.send_silent_done))
    }

    private fun sendLater() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) { info(getString(R.string.send_later), getString(R.string.write_first)); return }
        if (!canWrite("text", t)) return
        val cal = java.util.Calendar.getInstance()
        fun at(h: Int, plusDays: Int): Long = java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.DAY_OF_YEAR, plusDays); set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0) }.timeInMillis
        val options = mutableListOf(getString(R.string.later_1h) to System.currentTimeMillis() + 3600_000L)
        if (cal.get(java.util.Calendar.HOUR_OF_DAY) < 20) options.add(getString(R.string.later_evening) to at(20, 0))
        options.add(getString(R.string.later_morning) to at(9, 1))
        choose(getString(R.string.send_later), options.map { it.first } + getString(R.string.later_pick)) { i ->
            if (i < options.size) schedule(t, options[i].second)
            else android.app.DatePickerDialog(this, { _, y, mo, d ->
                android.app.TimePickerDialog(this, { _, h, mi ->
                    val c = java.util.Calendar.getInstance().apply { set(y, mo, d, h, mi, 0) }
                    schedule(t, maxOf(c.timeInMillis, System.currentTimeMillis() + 60_000))
                }, cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE), true).show()
            }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).apply {
                datePicker.minDate = System.currentTimeMillis() - 1000
            }.show()
        }
    }

    private fun whenText(at: Long): String = DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY)

    private fun schedule(text: String, at: Long) {
        input.setText("")
        m.scheduleText(chatId, text, at)
        Scheduler.plan(this)
        announce(getString(R.string.later_done, whenText(at)))
        toast(getString(R.string.later_done, whenText(at)))
    }

    private fun showScheduled() {
        val l = m.scheduled(chatId)
        if (l.isEmpty()) return
        AlertDialog.Builder(this).setTitle(getString(R.string.scheduled_list, l.size))
            .setItems(l.map { "${whenText(it.at)}: ${it.text}" }.toTypedArray()) { _, i ->
                confirm(getString(R.string.scheduled_cancel), getString(R.string.scheduled_cancel_q, l[i].text.take(60), whenText(l[i].at)), getString(R.string.scheduled_cancel)) {
                    m.cancelScheduled(l[i].id); Scheduler.plan(this)
                }
            }.setMessage(null).setNegativeButton(R.string.ok, null).show()
    }

    private fun autoDelete() {
        val opts = listOf(0L, 86400L, 7 * 86400L, 30 * 86400L)
        val names = listOf(R.string.ad_off, R.string.ad_1d, R.string.ad_1w, R.string.ad_1m, R.string.ad_custom).map { getString(it) }
        fun apply(ttl: Long) = task({ m.setChatTtl(chatId, ttl) }, {
            announce(getString(R.string.autodelete_state, m.ttlText(ttl)))
            if (ttl > 0) info(getString(R.string.autodelete), getString(R.string.ad_note))
        }, { info(getString(R.string.autodelete), getString(R.string.only_admin_can)) })
        choose(getString(R.string.autodelete), names) { i ->
            if (i < opts.size) apply(opts[i])
            else askLine(getString(R.string.ad_custom), getString(R.string.ad_hours), getString(R.string.ok)) { t ->
                val h = t.filter { it.isDigit() }.take(5).toLongOrNull() ?: return@askLine
                if (h > 0) apply(h * 3600)
            }
        }
    }

    /** Згадати учасника (Є): вставляє «@Ім'я » у поле. Згаданий отримає сповіщення, навіть якщо вимкнув звук групи. */
    private fun mentionMember() {
        val g = m.store.group(chatId) ?: return
        val others = g.members.filter { it.id != m.userId }
        if (others.isEmpty()) return
        choose(getString(R.string.mention_member), others.map { it.name }) { i ->
            val tag = "@" + others[i].name.trim() + " "
            val pos = input.selectionStart.coerceAtLeast(0)
            input.text.insert(pos, tag); input.requestFocus()
        }
    }

    // ---------- теми (Д) і коментарі каналу (Е)

    private fun topicName(t: String?): String = when (t) { null -> getString(R.string.topic_all); "" -> getString(R.string.topic_general); else -> m.topics(chatId).firstOrNull { it.id == t }?.title ?: getString(R.string.topic_general) }

    private fun pickTopic() {
        val topics = m.topics(chatId)
        val keys: List<String?> = listOf<String?>(null, "") + topics.map { it.id }
        val g = m.store.group(chatId)
        val canCreate = g != null && (g.isAdmin(m.userId) || g.membersAdd)
        val labels = keys.map { topicName(it) } + (if (canCreate) listOf(getString(R.string.topic_new)) else emptyList())
        choose(getString(R.string.topics_title), labels) { i ->
            if (i < keys.size) { currentTopic = keys[i]; reload(); announce(getString(R.string.topic_switched, topicName(currentTopic))) }
            else askLine(getString(R.string.topic_new), getString(R.string.topic_name), getString(R.string.save)) { n ->
                if (n.isNotEmpty()) task({ m.createTopic(chatId, n) }, { t -> currentTopic = t.id; reload(); announce(getString(R.string.topic_switched, t.title)) })
            }
        }
    }

    private fun openComments(post: Message) {
        startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", chatId).putExtra("comments_of", post.msgId).apply { currentTopic?.let { putExtra("topic", it) } })
    }

    private fun showComments(post: Message) {
        val g = m.store.group(chatId) ?: return
        val list = m.comments(chatId, post.msgId)
        val labels = list.map { describe(it) } + (if (g.comments || g.isAdmin(m.userId)) listOf(getString(R.string.comment_write)) else emptyList())
        if (labels.isEmpty()) { info(getString(R.string.comments_row, 0), getString(R.string.comments_off)); return }
        choose(getString(R.string.comments_row, list.size), labels) { i ->
            if (i < list.size) messageMenu(list[i])
            else askLine(getString(R.string.comment_write), getString(R.string.comment_field), getString(R.string.send)) { t ->
                if (t.isNotEmpty()) { bg { m.sendText(chatId, t, commentOf = post.msgId) }; ChatSounds.play(this, "sent") }
            }
        }
    }

    // ---------- швидкі відповіді (Б10)

    private fun quickReply() {
        if (!canWrite()) return
        val list = QuickReplies.list(this)
        val items = list + getString(R.string.quick_add)
        choose(getString(R.string.quick_replies), items) { i ->
            if (i == list.size) askLine(getString(R.string.quick_new), getString(R.string.quick_new), getString(R.string.save)) { t ->
                if (t.isNotEmpty()) { QuickReplies.save(this, list + t); quickReply() }
            } else {
                bg { m.sendText(chatId, list[i]) }
                ChatSounds.play(this, "sent")
                announce(getString(R.string.voice_sent_text, list[i]))
            }
        }
    }

    /** 3.2: пошук за словом, людиною і днями. Знайдене відкривається на своєму місці в чаті. */
    private var searchWho: String? = null
    private var searchDays = 0
    private fun searchInChat() {
        val e = ui.input(getString(R.string.search)).apply { contentDescription = getString(R.string.search_word) }
        val people: List<Pair<String?, String>> = listOf<Pair<String?, String>>(null to getString(R.string.search_anyone), m.userId to getString(R.string.you)) +
            (m.store.group(chatId)?.members?.filter { it.id != m.userId }?.map { it.id to it.name } ?: if (!isGroup && !isSaved) listOf(chatId to m.chatTitle(chatId)) else emptyList())
        val days = listOf(0 to R.string.search_any_time, 1 to R.string.search_today, 7 to R.string.search_week, 30 to R.string.search_month, 365 to R.string.search_year)
        val box = ui.vertical(20)
        box.addView(e)
        lateinit var whoBtn: android.widget.Button
        lateinit var dayBtn: android.widget.Button
        whoBtn = ui.button(getString(R.string.search_who, people.firstOrNull { it.first == searchWho }?.second ?: getString(R.string.search_anyone)), quiet = true) {
            choose(getString(R.string.search_who_title), people.map { it.second }) { i -> searchWho = people[i].first; whoBtn.text = getString(R.string.search_who, people[i].second) }
        }
        dayBtn = ui.button(getString(R.string.search_when, getString(days.first { it.first == searchDays }.second)), quiet = true) {
            choose(getString(R.string.search_when_title), days.map { getString(it.second) }) { i -> searchDays = days[i].first; dayBtn.text = getString(R.string.search_when, getString(days[i].second)) }
        }
        box.addView(whoBtn); box.addView(dayBtn)
        android.app.AlertDialog.Builder(this).setTitle(R.string.search_in_chat).setView(box)
            .setPositiveButton(R.string.find) { _, _ ->
                val from = if (searchDays == 0) 0L else if (searchDays == 1) android.text.format.DateUtils.DAY_IN_MILLIS.let { val c = java.util.Calendar.getInstance(); c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.timeInMillis }
                    else System.currentTimeMillis() - searchDays * 86_400_000L
                val found = m.search(chatId, e.text.toString(), searchWho, from).filter { g -> m.store.group(chatId)?.channel != true || g.commentOf.isEmpty() }
                if (found.isEmpty()) { say(getString(R.string.nothing_found)); info(getString(R.string.search_in_chat), getString(R.string.nothing_found)); return@setPositiveButton }
                choose(getString(R.string.found_n, found.size), found.reversed().map { "${if (it.outgoing) getString(R.string.you) else m.senderName(it.chatId, it.sender)}, ${android.text.format.DateUtils.formatDateTime(this, it.ts, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME)}: ${m.previewText(it).take(80)}" }) { i ->
                    val msg = found.reversed()[i]
                    // Знайдене в іншій темі: показуємо всі повідомлення, щоб воно було в стрічці.
                    if (currentTopic != null && msg.topic != currentTopic) { currentTopic = null; reload(); updateSubtitle() }
                    focusMessage(msg.msgId)
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    // ---------- знизу: «Додати файл», поле, «Голосове» або «Надіслати»

    private fun bottomBar(): LinearLayout {
        val bar = ui.horizontal().apply { setBackgroundColor(p.surface); setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6)) }
        attachBtn = ui.icon(R.drawable.ic_attach_file, getString(R.string.attach), p.blue) { attach() }
        bar.addView(attachBtn)
        bar.addView(ui.icon(R.drawable.ic_mood, getString(R.string.emoji_button), p.blue) { if (emojiPanel.isShown) emojiPanel.hide() else emojiPanel.show() })
        input = ui.input(getString(R.string.message_field), multiline = true).apply {
            // Торкнулися поля — повертається клавіатура, панель емодзі ховається.
            setOnClickListener { if (emojiPanel.isShown) { emojiPanel.hide(); getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(this, 0) } }
            contentDescription = getString(R.string.message_field); maxLines = 6
            // 12 (ніч), розділ 22.7: оформлення виділеного — і в меню над виділеним, і дією доступності.
            customSelectionActionModeCallback = TextLook.selectionMenu(this@ChatActivity, this)
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(R.id.fmt_action, getString(R.string.fmt_action)))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (action == R.id.fmt_action) { TextLook.choose(this@ChatActivity, input); return true }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
            textSize = (14 + m.setting("text_size", "4").toInt() * 2).toFloat()
            imeOptions = if (m.settingBool("enter_sends", false)) EditorInfo.IME_ACTION_SEND else EditorInfo.IME_ACTION_NONE
            if (m.settingBool("enter_sends", false)) inputType = inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv()
            setOnEditorActionListener { _, id, ev -> if (id == EditorInfo.IME_ACTION_SEND || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && m.settingBool("enter_sends", false))) { sendText(); true } else false }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    updateAction()
                    // Зб. 10, 13В: знак «друкує» (ядро саме стежить, щоб не частіше раз на 4 с).
                    val typing = s.isNotBlank()
                    bg { m.sendTyping(chatId, if (typing) "t" else "") }
                    if (typing) ChatSounds.play(this@ChatActivity, "typing_me")
                }
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        }
        bar.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actionBtn = ui.icon(R.drawable.ic_mic, getString(R.string.voice_message), p.blue) { onAction() }
        actionLabel = getString(R.string.voice_message)
        actionBtn.contentDescription = actionLabel   // для перевірок; диктор бере назву з actionLabel нижче
        actionBtn.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.contentDescription = actionLabel
            }
        }
        // Зб. 10: подвійний дотик з утриманням — запис, поки тримаєте палець; відпустили — вибір.
        actionBtn.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> touchDown = true
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { touchDown = false; if (holdActive) onHoldRelease() }
            }
            false
        }
        actionBtn.setOnLongClickListener { onHoldStart(); true }
        bar.addView(actionBtn)
        updateAction()
        return bar
    }

    private fun updateAction() {
        val hasText = input.text.isNotBlank()
        when {
            // Зб. 10, 13А: назва міняється тихо (через опис для диктора), тож диктор не перечитує кнопку сам.
            recorder.recording || recordStarting -> { actionBtn.setImageResource(R.drawable.ic_send); actionLabel = getString(R.string.send_voice) }
            hasText -> { actionBtn.setImageResource(R.drawable.ic_send); actionLabel = getString(if (editing != null) R.string.save_edit else R.string.send) }
            else -> { actionBtn.setImageResource(R.drawable.ic_mic); actionLabel = getString(R.string.voice_message) }
        }
    }

    // ---------- зб. 10: два способи запису голосового
    private var touchDown = false          // палець на кнопці (звичайний дотик або утримання через диктор)
    private var holdActive = false         // іде запис утриманням: відпустили — вибір
    private var longPressMode = false      // диктор дав лише довге натискання без відпускання
    private var recordStarting = false     // запис уже замовлено, але ще не почався (пауза для диктора)
    private var stopAfterStart = false     // відпустили раніше, ніж запис почався

    private var actionLabel = ""

    private fun onAction() {
        if (recordStarting) { stopAfterStart = true; return }
        if (recorder.recording) {
            // Запис після довгого натискання диктора: наступний подвійний дотик зупиняє і дає вибір.
            if (longPressMode) { longPressMode = false; stopRecording(send = true, choice = true) }
            // Звичайний: другий подвійний дотик одразу надсилає, без меню.
            else stopRecording(send = true)
        }
        else if (input.text.isNotBlank()) sendText()
        else startRecording()
    }

    private fun onHoldStart() {
        if (input.text.isNotBlank() && !recorder.recording) return
        if (recorder.recording || recordStarting) {
            // Запис уже йде: утримання зупиняє його; вибір — коли відпустите (або одразу, якщо диктор не передає відпускання).
            if (recordStarting) { stopAfterStart = true; return }
            if (touchDown) { holdActive = true; pendingChoiceStop() } else stopRecording(send = true, choice = true)
            return
        }
        if (touchDown) { holdActive = true; startRecording() } else { longPressMode = true; startRecording() }
    }

    private var stoppedForChoice: Pair<java.io.File, Long>? = null
    private fun pendingChoiceStop() {
        endRecordSession(); recordBar.visibility = View.GONE
        val r = recorder.stop(); ChatSounds.play(this, "rec_end"); updateAction()
        stoppedForChoice = r
        if (r == null) { holdActive = false; announce(getString(R.string.recording_too_short)) }
    }

    private fun onHoldRelease() {
        holdActive = false
        val ready = stoppedForChoice
        if (ready != null) { stoppedForChoice = null; showChoice(ready); return }
        if (recordStarting) { stopAfterStart = true; return }
        if (recorder.recording) stopRecording(send = true, choice = true)
    }

    /** Після запису утриманням: «Надіслати», «Прослухати», «Записати знову», «Видалити». Фокус на «Надіслати». */
    private fun showChoice(r: Pair<java.io.File, Long>) {
        pendingVoice = r
        val items = arrayOf(getString(R.string.send), getString(R.string.voice_listen), getString(R.string.voice_rerecord), getString(R.string.voice_delete)) +
            (if (!isGroup && !isSaved) arrayOf(getString(R.string.once_send_voice)) else emptyArray())
        val d = AlertDialog.Builder(this).setTitle(getString(R.string.voice_choice_title, r.second / 1000)).setItems(items) { _, i ->
            val pv = pendingVoice ?: return@setItems
            when (i) {
                0 -> { pendingVoice = null; sendVoice(pv); actionBtn.post { actionBtn.requestFocus() } }
                1 -> { VoicePlayer.play(this, "preview", pv.first, {}); showChoice(pv) }
                2 -> { pendingVoice = null; pv.first.delete(); startRecording() }
                4 -> { pendingVoice = null; sendVoice(pv, once = true); actionBtn.post { actionBtn.requestFocus() } }
                else -> { pendingVoice = null; pv.first.delete(); announce(getString(R.string.voice_deleted)); actionBtn.post { actionBtn.requestFocus() } }
            }
        }.setOnCancelListener { /* закрили кнопкою «Назад»: запис лишається, можна знову відкрити утриманням */ pendingVoice?.let { pv -> pendingVoice = null; pv.first.delete(); announce(getString(R.string.voice_deleted)) } }.create()
        d.show()
        d.listView?.postDelayed({ d.listView?.getChildAt(0)?.let { it.requestFocus(); it.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) } }, 300)
    }

    /** kind: text, voice, media, files, polls. text — щоб перевірити посилання (6.1, 6.6). */
    private fun canWrite(kind: String = "text", text: String = ""): Boolean {
        if (isGroup) {
            val g = m.store.group(chatId)
            if (g == null || g.left) { info(getString(R.string.app_name), getString(R.string.group_left_status)); return false }
            val cmt = commentsOf
            if (cmt != null) {
                // Коментарі: окремі дозволи (4.5) і «хто може коментувати» (4.6), закритий допис (4.7).
                if (!m.canComment(chatId, cmt)) { info(getString(R.string.app_name), getString(R.string.comments_off)); return false }
                if (!g.isAdmin(m.userId) && kind != "any" && !g.perm("c_$kind")) { info(getString(R.string.app_name), getString(R.string.perm_denied_comment, getString(permLabel(kind)))); return false }
                if (!g.isAdmin(m.userId) && Links.find(text).isNotEmpty() && !g.perm("c_links")) { info(getString(R.string.app_name), getString(R.string.perm_denied_comment, getString(R.string.perm_m_links))); return false }
                return true
            }
            if (g.channel && !g.isAdmin(m.userId)) { info(getString(R.string.app_name), getString(R.string.channel_readonly)); return false }
            if (g.onlyAdminsWrite && !g.isAdmin(m.userId)) { info(getString(R.string.app_name), getString(R.string.only_admins_write)); return false }
            val t = currentTopic
            if (t != null && t.isNotEmpty() && m.topics(chatId).firstOrNull { it.id == t }?.closed == true && !g.isAdmin(m.userId)) { info(getString(R.string.app_name), getString(R.string.topic_closed_write)); return false }
            if (!g.memberMay(m.userId, kind)) { info(getString(R.string.app_name), getString(R.string.perm_denied_kind, getString(permLabel(kind)))); return false }
            if (Links.find(text).isNotEmpty()) {
                if (!g.memberMay(m.userId, "links")) { info(getString(R.string.app_name), getString(R.string.perm_denied_kind, getString(R.string.perm_m_links))); return false }
                if (g.linksBlocked(m.userId, System.currentTimeMillis())) { info(getString(R.string.app_name), getString(R.string.perm_new_links, g.permNum("new_links_h", 24))); return false }
            }
            val wait = m.slowWait(chatId)
            if (wait > 0) { info(getString(R.string.app_name), getString(R.string.slow_wait, wait)); return false }
        }
        return true
    }

    private fun kindKey(msg: Message): String = when (msg.kind) {
        MsgKind.VOICE -> "voice"; MsgKind.PHOTO, MsgKind.VIDEO -> "media"; MsgKind.FILE -> "files"; MsgKind.POLL -> "polls"
        else -> if (Links.find(msg.text).isNotEmpty()) "links" else "text"
    }

    private fun permLabel(kind: String) = when (kind) { "voice" -> R.string.perm_m_voice; "media" -> R.string.perm_m_media; "files" -> R.string.perm_m_files; "polls" -> R.string.perm_m_polls; "links" -> R.string.perm_m_links; else -> R.string.perm_m_text }

    private var guardPassed = ""

    private fun sendText() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || !canWrite("text", text)) return
        // Зб. 10, пункт 9: пароль або код у повідомленні — спершу попередження.
        if (text != guardPassed && editing == null && (PasswordGuard.isPassword(this, text) || PasswordGuard.isCode(text))) {
            val pw = PasswordGuard.isPassword(this, text)
            AlertDialog.Builder(this).setTitle(R.string.guard_title).setMessage(getString(if (pw) R.string.guard_password else R.string.guard_code) + "\n\n" + getString(R.string.anti_scam))
                .setPositiveButton(R.string.guard_dont_send) { _, _ -> input.requestFocus() }
                .setNegativeButton(R.string.guard_send_anyway) { _, _ -> guardPassed = text; sendText() }.show()
            return
        }
        guardPassed = ""
        val ed = editing
        val raw = input.text
        val fmt = TextLook.collect(raw, raw.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0), text.length)
        val q = replyQuote
        input.setText("")
        if (ed != null) { editing = null; bg { m.edit(ed, text) } }
        else { val r = replyTo?.msgId ?: ""; val tp = currentTopic ?: ""; bg { m.sendText(chatId, text, replyTo = r, topic = tp, fmt = fmt, quote = q) }; ChatSounds.play(this, "sent") }
        clearReply()
        // Після надсилання фокус лишається в полі для тексту.
        input.requestFocus()
    }

    // ---------- голосові

    private fun startRecording(quiet: Boolean = false) {
        if (!canWrite("voice")) { holdActive = false; longPressMode = false; return }
        discardPending()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            holdActive = false; longPressMode = false
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        VoicePlayer.stop()
        // Голос диктора не має потрапити в запис: назва кнопки міняється ДО запису, потім пауза, щоб диктор договорив,
        // і лише тоді сигнал і запис. Під час запису програма нічого не озвучує. Мікрофон — з приглушенням відлуння.
        recordStarting = true; stopAfterStart = false
        updateAction()
        // Зб. 10, 13А: без слів (хіба що ввімкнено «Казати словами про запис»). Ніці — знак ще до щиглика, щоб замовкла.
        val words = m.settingBool("voice_words", false)
        try { Nika.event(this, "recording", true) } catch (e: Exception) { }
        bg { m.sendTyping(chatId, "v") }
        if (!quiet && words) announce(getString(R.string.recording_started))
        app.main.postDelayed({
            VoiceRecorder.beep(this) {
                recordStarting = false
                if (!recorder.start()) { holdActive = false; longPressMode = false; updateAction(); ChatSounds.play(this, "error"); info(getString(R.string.error_title), getString(R.string.mic_error)); return@beep }
                recordBar.visibility = View.VISIBLE
                updateAction()
                tick()
                startRecordSession()
                actionBtn.requestFocus()
                // Відпустили палець раніше, ніж запис почався: запис надто короткий.
                if (stopAfterStart) { stopAfterStart = false; holdActive = false; longPressMode = false; stopRecording(send = false) }
            }
        }, if (quiet) 150 else if (words) 1200 else 0)
    }

    private fun tick() {
        if (!recorder.recording) return
        val s = recorder.elapsed / 1000
        recordTime.text = getString(R.string.recording_time, s / 60, s % 60)
        app.main.postDelayed({ tick() }, 1000)
    }

    // ---------- 1.5: двома пальцями двічі під час запису — зупинити і прослухати

    private var recordSession: android.media.session.MediaSession? = null
    private var twoFingerTaps = 0L

    /** Диктор віддає жест «двома пальцями двічі» як кнопку медіа: ловимо її, поки йде запис. */
    private fun startRecordSession() {
        try {
            recordSession = android.media.session.MediaSession(this, "lastivka-rec").apply {
                setCallback(object : android.media.session.MediaSession.Callback() {
                    override fun onMediaButtonEvent(i: Intent): Boolean {
                        val e = if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        if (e?.action == KeyEvent.ACTION_UP && recorder.recording) stopAndListen()
                        return true
                    }
                    override fun onPlay() { if (recorder.recording) stopAndListen() }
                    override fun onPause() { if (recorder.recording) stopAndListen() }
                })
                setPlaybackState(android.media.session.PlaybackState.Builder().setActions(android.media.session.PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1f).build())
                isActive = true
            }
        } catch (e: Exception) { }
    }

    private fun endRecordSession() { try { recordSession?.release() } catch (e: Exception) { }; recordSession = null }

    private fun stopAndListen() {
        if (!recorder.recording) return
        endRecordSession()
        recordBar.visibility = View.GONE
        val r = recorder.stop()
        ChatSounds.play(this, "rec_end")
        updateAction()
        if (r == null) { announce(getString(R.string.recording_too_short)); return }
        showChoice(r)
        app.main.postDelayed({ pendingVoice?.let { VoicePlayer.play(this, "preview", it.first, {}) } }, 700)
    }

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        // Без диктора: два пальці торкнулися двічі за пів секунди.
        if (recorder.recording && e.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2) {
            val now = System.currentTimeMillis()
            if (now - twoFingerTaps < 500) { twoFingerTaps = 0; stopAndListen(); return true }
            twoFingerTaps = now
        }
        return super.dispatchTouchEvent(e)
    }

    private fun stopRecording(send: Boolean, choice: Boolean = false) {
        endRecordSession()
        recordBar.visibility = View.GONE
        if (!send) { recorder.cancel(); announce(getString(R.string.recording_cancelled)); updateAction(); bg { m.sendTyping(chatId, "") }; return }
        val r = recorder.stop()
        // Один звук: при надсиланні — лише «полетіло», «кінець запису» — коли далі вибір.
        if (choice) ChatSounds.play(this, "rec_end")
        updateAction()
        actionBtn.requestFocus()
        if (r == null) { ChatSounds.play(this, "error"); announce(getString(R.string.recording_too_short)); bg { m.sendTyping(chatId, "") }; return }
        // Зб. 10: звичайний запис — одразу надіслати; утримання — вибір.
        if (choice) showChoice(r) else sendVoice(r)
    }

    /** Зб. 10, 13А: один звук «полетіло», без слів; не вийшло — звук помилки і тоді слова. */
    private fun sendVoice(r: Pair<java.io.File, Long>, once: Boolean = false) {
        if (m.settingBool("voice_words", false)) announce(getString(R.string.voice_sent))
        ChatSounds.play(this, "voice_sent")
        bg { m.sendTyping(chatId, "") }
        val chat = chatId
        app.pool.execute {
            try { m.sendMedia(chat, MsgKind.VOICE, r.first, "audio/mp4", "voice.m4a", durationMs = r.second, once = once); r.first.delete() }
            catch (e: Exception) { runOnUiThread { ChatSounds.play(this, "error"); announce(getString(R.string.voice_send_failed)); info(getString(R.string.error_title), getString(R.string.voice_send_failed) + " " + errorText(e)) } }
        }
    }

    // ---------- прослухати перед надсиланням (Б2)

    private fun previewPanel(): LinearLayout = ui.vertical().apply {
        setBackgroundColor(p.surface); setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6)); visibility = View.GONE
        val row1 = ui.horizontal(); val row2 = ui.horizontal()
        fun add(row: LinearLayout, b: View) = row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
        add(row1, ui.button(getString(R.string.voice_listen), primary = false) {
            val pv = pendingVoice ?: return@button
            if (!VoicePlayer.play(this@ChatActivity, "preview", pv.first, {})) info(getString(R.string.voice_message), getString(R.string.voice_play_error))
        })
        add(row1, ui.button(getString(R.string.send)) { val pv = pendingVoice ?: return@button; pendingVoice = null; hidePreview(); sendVoice(pv) })
        add(row2, ui.button(getString(R.string.voice_rerecord), quiet = true) { discardPending(); startRecording() })
        add(row2, ui.button(getString(R.string.voice_delete), danger = true) { discardPending(); announce(getString(R.string.voice_deleted)) })
        addView(row1); addView(row2)
    }

    private fun showPreview(r: Pair<java.io.File, Long>) {
        pendingVoice = r
        previewBar.visibility = View.VISIBLE
        announce(getString(R.string.voice_preview_ready))
        updateAction()
    }

    private fun hidePreview() { previewBar.visibility = View.GONE; VoicePlayer.stop(); updateAction() }

    private fun discardPending() {
        pendingVoice?.first?.delete(); pendingVoice = null
        if (::previewBar.isInitialized) hidePreview()
    }

    private fun recordPanel(): LinearLayout = ui.horizontal().apply {
        setBackgroundColor(p.yellow); setPadding(ui.dp(16), ui.dp(6), ui.dp(8), ui.dp(6)); visibility = View.GONE
        recordTime = TextView(context).apply { textSize = 17f; setTextColor(p.onYellow); setTypeface(null, Typeface.BOLD) }
        addView(recordTime, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ui.flatButton(getString(R.string.cancel), p.onYellow) { stopRecording(send = false) })
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecording()
        else if (requestCode == 1) info(getString(R.string.voice_message), getString(R.string.mic_permission))
        if (requestCode == Extras.REQ_LOCATION) {
            val chat = pendingLocationChat; pendingLocationChat = null
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED } && chat != null) Extras.findAndSend(this, chat)
            else { LiveLocation.pendingMinutes = 0; info(getString(R.string.attach_location), getString(R.string.location_denied)) }
        }
    }

    /** Грати або поставити на паузу голосове чи аудіо. Черга — усі голосові й аудіо цього чату (розділ 1). */
    fun playVoice(msg: Message, earpiece: Boolean = false) {
        if (VoicePlayer.currentId == msg.msgId && VoicePlayer.active) { VoicePlayer.pauseOrResume(); return }
        VoicePlayer.lastError = null
        VoicePlayer.startFrom(this, m.messages(chatId), msg, earpiece)
    }

    /** Головна дія повідомлення для меню й дій диктора: грати, пауза, відкрити. */
    private fun mainAction(msg: Message): Pair<String, () -> Unit>? = when {
        msg.deleted -> null
        m.isOnce(msg) -> getString(R.string.once_view) to { ViewOnce.onOpen(this, msg) }
        MediaKind.isPlayable(msg) -> (if (VoicePlayer.currentId == msg.msgId && VoicePlayer.playing) getString(R.string.pause) else getString(R.string.play)) to { playVoice(msg) }
        MediaKind.isVideo(msg) -> getString(R.string.play) to { primaryAction(msg) }
        msg.kind == MsgKind.PHOTO || msg.kind == MsgKind.FILE -> getString(R.string.open) to { Attachments.open(this, msg) }
        else -> null
    }

    /** Подвійний дотик до повідомлення (1.1): голосове, аудіо й відео грають, фото й файл відкриваються, текст — меню. */
    private fun primaryAction(msg: Message) {
        when {
            msg.deleted || msg.kind == MsgKind.SYSTEM -> messageMenu(msg)
            m.isOnce(msg) -> ViewOnce.onOpen(this, msg)
            MediaKind.isPlayable(msg) -> playVoice(msg)
            MediaKind.isVideo(msg) -> startActivity(Intent(this, VideoActivity::class.java).putExtra("chat", chatId).putExtra("msg", msg.msgId))
            msg.kind == MsgKind.PHOTO || msg.kind == MsgKind.FILE -> Attachments.open(this, msg)
            ua.lastivka.core.TextFormat.hasHidden(msg.extra.optJSONArray("fmt")) && msg.msgId !in revealed -> reveal(msg)
            else -> messageMenu(msg)
        }
    }

    private fun reveal(msg: Message) {
        revealed.add(msg.msgId); adapter.notifyDataSetChanged()
        val hidden = ua.lastivka.core.TextFormat.parts(msg.extra.optJSONArray("fmt")).filter { it.third == "h" && it.second <= msg.text.length }.joinToString(". ") { msg.text.substring(it.first, it.second) }
        announce(hidden)
    }

    // ---------- смужка плеєра під назвою чату (1.2)

    private lateinit var strip: PlayerStrip
    private var lastPlaying = ""

    /**
     * 11.5: почало грати, пауза або перехід до наступного — міняємо лише значок у двох потрібних рядках.
     * Список не перемальовується, тож фокус диктора не злітає, і він не читає повідомлення поверх запису.
     */
    private fun refreshPlaying() {
        val now = if (VoicePlayer.playing) VoicePlayer.currentId ?: "" else ""
        if (now == lastPlaying) return
        val was = lastPlaying; lastPlaying = now
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            val msg = row.getTag(R.id.msg_row) as? Message ?: continue
            if (msg.msgId == was || msg.msgId == now) adapter.markPlaying(row, msg)
        }
    }

    /** Оновити список, не збиваючи фокус диктора: рядок під фокусом лишається тим самим. */
    private fun refreshList() {
        val kept = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.isAccessibilityFocused }
        for (v in kept) v.setHasTransientState(true)
        adapter.notifyDataSetChanged()
        if (kept.isNotEmpty()) list.postDelayed({ for (v in kept) v.setHasTransientState(false) }, 200)
    }

    // ---------- вкладення (версія 2)

    private fun attach() {
        if (BuildInfo.LEVEL < 2) { info(getString(R.string.attach), getString(R.string.files_later)); return }
        if (!canWrite("any")) return
        // 12 (ніч), розділ 22: список справ, один перегляд, місце наживо — у кінці списку, старі пункти на своїх місцях.
        val night = listOfNotNull<Pair<String, () -> Unit>>(
            getString(R.string.todo_attach) to { if (canWrite("polls")) Night12.newTodo(this, chatId) },
            if (!isGroup && !isSaved) getString(R.string.once_attach) to { if (canWrite("media")) ViewOnce.startPick(this, chatId, isGroup) } else null,
            if (!isSaved) getString(R.string.live_attach) to { LiveLocation.start(this, chatId) } else null)
        val nightStart = 8 + if (isGroup) 1 else 0
        val more = listOf(getString(R.string.quick_replies), getString(R.string.attach_poll), getString(R.string.attach_contact), getString(R.string.attach_location),
            getString(R.string.send_later), getString(R.string.send_silent)) + (if (isGroup) listOf(getString(R.string.mention_member)) else emptyList()) +
            night.map { it.first }
        choose(getString(R.string.attach), listOf(getString(R.string.attach_photo), getString(R.string.attach_file)) + more) { i ->
            when (i) {
                2 -> { quickReply(); return@choose }
                3 -> { if (canWrite("polls")) Extras.newPoll(this, chatId); return@choose }
                4 -> { Extras.pickContact(this); return@choose }
                5 -> { Extras.sendLocation(this, chatId); return@choose }
                6 -> { sendLater(); return@choose }
                7 -> { sendSilent(); return@choose }
                8 -> if (isGroup) { mentionMember(); return@choose }
            }
            if (i >= nightStart) { night.getOrNull(i - nightStart)?.second?.invoke(); return@choose }
            if (!canWrite(if (i == 0) "media" else "files")) return@choose
            // 7.2: «Фото або відео» — обидва види; «Файл» — будь-що (аудіо, документи, відео).
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            if (i == 0) pick.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*")) else pick.setType("*/*")
            startActivityForResult(pick, if (i == 0) 10 else 11)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == Extras.REQ_CONTACT) { Extras.onContactPicked(this, chatId, uri); return }
        if (requestCode == ChatExport.REQ) { ChatExport.onResult(this, uri); return }
        if (requestCode == ViewOnce.REQ_PICK) { ViewOnce.pickFor?.let { c -> ViewOnce.pickFor = null; Attachments.send(this, c, uri, photo = true, once = true) }; return }
        Attachments.send(this, chatId, uri, photo = requestCode == 10)
    }

    // ---------- дії з повідомленням

    fun rowActions(msg: Message): List<Pair<String, () -> Unit>> = listOfNotNull(mainAction(msg)) + actionsFor(msg)

    fun actionsFor(msg: Message): List<Pair<String, () -> Unit>> {
        val a = mutableListOf<Pair<String, () -> Unit>>()
        if (msg.kind == MsgKind.SYSTEM) return a
        if (msg.status == MsgStatus.FAILED && msg.outgoing) a.add(getString(R.string.retry) to { bg { m.retry(msg) } })
        if (!msg.deleted) {
            when (msg.kind) {
                MsgKind.POLL -> {
                    a.add(getString(R.string.poll_vote) to { Extras.vote(this, msg) })
                    if (m.myVote(msg).isNotEmpty()) a.add(getString(R.string.poll_unvote) to { bg { m.vote(msg, emptyList()) } })
                }
                MsgKind.TODO -> Night12.todoActions(this, msg, a)
                MsgKind.CONTACT -> {
                    a.add(getString(R.string.contact_call) to { Extras.callContact(this, msg) })
                    a.add(getString(R.string.contact_save) to { Extras.saveContact(this, msg) })
                }
                MsgKind.LOCATION -> if (msg.outgoing && m.liveActive(msg)) a.add(getString(R.string.live_stop_action) to {
                    bg { m.liveStop(msg) }; LiveLocationService.start(this); announce(getString(R.string.live_stopped))
                })
            }
            when (msg.kind) {
                MsgKind.LOCATION -> a.add(getString(R.string.location_open) to {
                    val lat = msg.extra.optDouble("lat"); val lon = msg.extra.optDouble("lon")
                    try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:$lat,$lon?q=$lat,$lon"))) } catch (e: Exception) { Links.open(this, m.mapLink(lat, lon)) }
                })
            }
            // 12 (ніч), розділ 22.6: хештеги.
            for (t in ua.lastivka.core.Hashtags.find(msg.text).take(3)) a.add(getString(R.string.tag_action, t) to { Night12.tagSearch(this, t, chatId) })
            if (msg.kind == MsgKind.TEXT && Links.find(msg.text).isNotEmpty()) {
                a.add(getString(R.string.open_link) to { Links.openFrom(this, msg.text, if (msg.outgoing) null else msg.sender) })
                a.add(getString(R.string.read_full_address) to { Links.readFull(this, msg.text) })
            }
            val gg = m.store.group(chatId)
            if (gg != null && msg.commentOf.isEmpty() && commentsOf == null) {
                val n = m.comments(chatId, msg.msgId).size; val new = m.commentsUnread(chatId, msg.msgId)
                val label = if (gg.channel) (if (new > 0) getString(R.string.comments_row_new, n, new) else getString(R.string.comments_row, n))
                    else (if (n == 0) getString(R.string.thread_start) else if (new > 0) getString(R.string.thread_row_new, n, new) else getString(R.string.thread_row, n))
                if (gg.channel || n > 0 || m.canComment(chatId, msg.msgId)) a.add(label to { openComments(msg) })
                if (gg.isAdmin(m.userId)) a.add(getString(if (m.commentsClosed(chatId, msg.msgId)) R.string.comments_open_post else R.string.comments_close_post) to {
                    val on = m.commentsClosed(chatId, msg.msgId)
                    task({ m.setPostComments(chatId, msg.msgId, on) }, { announce(getString(if (on) R.string.comments_opened else R.string.comments_closed)) })
                })
            }
            // 12 (ніч), розділ 22.1: нагадати про повідомлення (і в «Збереженому» — про записане собі).
            a.add((Reminders.forMessage(this, app.current, chatId, msg.msgId)?.let { getString(R.string.rem_existing, Reminders.whenText(this, it.at)) } ?: getString(R.string.rem_action)) to { Reminders.ask(this, app.current, msg) })
            a.add(getString(R.string.reply) to { setReply(msg) })
            if (msg.kind == MsgKind.TEXT && ua.lastivka.core.TextFormat.sentences(msg.text).size > 1) a.add(getString(R.string.quote_action) to { replyToPart(msg) })
            if (ua.lastivka.core.TextFormat.hasHidden(msg.extra.optJSONArray("fmt")) && msg.msgId !in revealed) a.add(getString(R.string.fmt_show_hidden) to { reveal(msg) })
            if (msg.text.isNotEmpty()) a.add(getString(R.string.copy) to { copy(msg.text) })
            if (!m.isOnce(msg) && (msg.outgoing || !msg.extra.optBoolean("nofwd")) && gg?.memberMay(m.userId, "share") != false) {
                a.add(getString(R.string.forward) to { forward(msg) })
                a.add(getString(R.string.share) to { Share.open(this, msg) })
                // 5.4: поділитися дописом каналу — текст і посилання-запрошення на канал (якщо є).
                if (gg?.channel == true && msg.commentOf.isEmpty()) a.add(getString(R.string.share_post) to {
                    val link = gg.inviteCode.takeIf { it.isNotEmpty() }?.let { "\n\n" + getString(R.string.app_name) + ": " + m.inviteBase.trimEnd('/') + "/g#" + it } ?: ""
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, gg.name + ": " + m.previewText(msg) + link), getString(R.string.share_post)))
                })
            }
            val pinned = m.store.chat(chatId)?.pinList?.contains(msg.msgId) == true
            a.add(getString(if (pinned) R.string.unpin_msg else R.string.pin_msg) to {
                task({ m.pinMessage(msg, !pinned) }, { announce(getString(if (pinned) R.string.unpin_msg else R.string.pin_msg)) }, { info(getString(R.string.pin_msg), getString(R.string.only_admin_can)) })
            })
            a.add(getString(R.string.select_many) to { selectMany(msg) })
            if (msg.outgoing && msg.kind == MsgKind.TEXT) a.add(getString(R.string.edit) to { startEdit(msg) })
            val reactKey = if (msg.commentOf.isNotEmpty()) "c_react" else "m_react"
            if (BuildInfo.LEVEL >= 2 && (gg == null || gg.isAdmin(m.userId) || gg.perm(reactKey))) a.add(getString(R.string.react) to { react(msg) })
            if (msg.media != null && !m.isOnce(msg)) a.add(getString(R.string.save_file) to { Attachments.saveToDownloads(this, msg) })
            // 12 (ніч), розділ 24: помічник Ніка — лише коли людина його ввімкнула і повідомлення можна віддавати.
            val nh = NikaHelp.enabled(this) && ua.lastivka.core.NikaHelper.mayShare(msg, m.store.chat(chatId)?.ttl ?: 0)
            if (nh) nikaActions(msg, a)
            // 7.3: голосове в текст на самому телефоні; де телефон не вміє — пункту немає. З помічником — через Ніку.
            if (!nh && msg.kind == MsgKind.VOICE && Transcribe.available(this)) a.add(getString(R.string.voice_to_text) to {
                say(getString(R.string.voice_to_text_wait))
                task({ m.downloadMedia(msg) }, { f ->
                    Transcribe.run(this, f, { t -> info(getString(R.string.voice_to_text), t) }, { info(getString(R.string.voice_to_text), getString(R.string.voice_to_text_failed)) })
                })
            })
        }
        a.add(getString(R.string.delete_for_me) to { confirm(getString(R.string.delete_for_me), getString(R.string.delete_q), getString(R.string.delete)) { bg { m.deleteForMe(msg) } } })
        if (msg.outgoing && !msg.deleted) a.add(getString(R.string.delete_for_both) to { confirm(getString(R.string.delete_for_both), getString(R.string.delete_both_q), getString(R.string.delete)) { bg { m.deleteForBoth(msg) } } })
        return a
    }

    // ---------- 12 (ніч), розділ 24: «Помічник Ніка»

    private fun nikaActions(msg: Message, a: MutableList<Pair<String, () -> Unit>>) {
        when (msg.kind) {
            MsgKind.PHOTO -> a.add(getString(R.string.nh_photo) to {
                val opts = listOf(getString(R.string.nh_photo_describe), getString(R.string.nh_own_question))
                choose(getString(R.string.nh_photo), opts) { i ->
                    if (i == 0) nikaPhoto(msg, "")
                    else nikaQuestion(getString(R.string.nh_photo)) { q -> nikaPhoto(msg, q) }
                }
            })
            MsgKind.VOICE -> a.add(getString(R.string.voice_to_text) to {
                NikaHelp.ask(this, getString(R.string.voice_to_text), "voice_to_text", Bundle(), { Transcribe.toWav16k(this, m.downloadMedia(msg)) })
            })
        }
        if (msg.text.isNotBlank()) a.add(getString(R.string.nh_translate) to {
            val codes = listOf("", Lang.UK, Lang.RU, Lang.EN, Lang.PL, Lang.DE)
            val names = listOf(getString(R.string.nh_to_app_lang), getString(R.string.lang_uk), getString(R.string.lang_ru), getString(R.string.lang_en), getString(R.string.lang_pl), getString(R.string.lang_de))
            choose(getString(R.string.nh_translate), names) { i ->
                val to = codes[i].ifEmpty { resources.configuration.locales[0].language }
                NikaHelp.ask(this, getString(R.string.nh_translate), "translate", Bundle().apply { putString("text", msg.text); putString("to", to) })
            }
        })
    }

    private fun nikaPhoto(msg: Message, question: String) {
        val b = Bundle().apply { putString("to", resources.configuration.locales[0].language); if (question.isNotBlank()) putString("question", question) }
        NikaHelp.ask(this, getString(R.string.nh_photo), "describe_image", b, { m.downloadMedia(msg) })
    }

    private fun nikaQuestion(title: String, then: (String) -> Unit) {
        val e = ui.input(getString(R.string.nh_question_hint), multiline = true)
        AlertDialog.Builder(this).setTitle(title).setView(ui.vertical(20).apply { addView(e) })
            .setPositiveButton(R.string.nh_ask) { _, _ -> val q = e.text.toString().trim(); if (q.isNotEmpty()) then(q) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Меню чату, «Спитай Ніку»: про що говорили, допомогти відповісти, своє питання. Відповідь сама не надсилається. */
    private fun askNika() {
        val all = adapter.items.toList()
        val from = if (nhUnread > 0) (all.size - nhUnread).coerceAtLeast(0) else -1
        val context = ua.lastivka.core.NikaHelper.context(all, from, m.store.chat(chatId)?.ttl ?: 0,
            { if (it.outgoing) getString(R.string.you) else m.senderName(it.chatId, it.sender) }, { m.previewText(it) })
        if (context.isBlank()) { info(getString(R.string.nh_ask_nika), getString(R.string.nh_nothing_to_ask)); return }
        val lang = resources.configuration.locales[0].language
        fun go(title: String, text: String) = NikaHelp.ask(this, title, "ask", Bundle().apply { putString("text", text); putString("context", context); putString("to", lang) }, insert = { t -> input.setText(t); input.setSelection(input.text.length); input.requestFocus() })
        val opts = listOf(getString(R.string.nh_what_about), getString(R.string.nh_help_reply), getString(R.string.nh_own_question))
        choose(getString(R.string.nh_ask_nika), opts) { i ->
            when (i) {
                0 -> go(opts[0], "Briefly summarize what was discussed in these messages.")
                1 -> go(opts[1], "Suggest a short, friendly reply that I could send to the last message. Write only the reply itself.")
                else -> nikaQuestion(getString(R.string.nh_ask_nika)) { q -> go(getString(R.string.nh_ask_nika), q) }
            }
        }
    }

    private fun messageMenu(msg: Message) {
        val main = mainAction(msg)
        if (main != null) {
            val acts = listOf(main) + actionsFor(msg)
            choose(getString(R.string.message_actions), acts.map { it.first }) { acts[it].second() }; return
        }
        val acts = actionsFor(msg)
        if (acts.isNotEmpty()) choose(getString(R.string.message_actions), acts.map { it.first }) { acts[it].second() }
    }

    private fun setReply(msg: Message, quote: String = "") {
        replyTo = msg; editing = null; replyQuote = quote
        replyBar.removeAllViews()
        val what = quote.ifEmpty { m.previewText(msg) }.take(if (quote.isEmpty()) 60 else 200)
        replyBar.addView(ui.text(getString(R.string.replying_to, m.senderName(msg.chatId, msg.sender), what), 15, p.text2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        replyBar.addView(ui.icon(R.drawable.ic_close, getString(R.string.cancel_reply), p.text) { clearReply() })
        replyBar.visibility = View.VISIBLE
        input.requestFocus()
        announce(getString(R.string.replying_to, m.senderName(msg.chatId, msg.sender), what))
    }

    /** 12 (ніч), 22.7: відповісти на одне речення — вибір по реченнях, зручно з диктором. */
    private fun replyToPart(msg: Message) {
        val text = if (revealed.contains(msg.msgId)) msg.text else ua.lastivka.core.TextFormat.readable(msg.text, msg.extra.optJSONArray("fmt"), getString(R.string.fmt_hidden_word))
        val parts = ua.lastivka.core.TextFormat.sentences(text)
        if (parts.size <= 1) { setReply(msg, parts.firstOrNull() ?: ""); return }
        choose(getString(R.string.quote_pick), parts) { i -> setReply(msg, parts[i]) }
    }

    private fun startEdit(msg: Message) {
        editing = msg; replyTo = null
        replyBar.removeAllViews()
        replyBar.addView(ui.text(getString(R.string.editing), 15, p.text2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        replyBar.addView(ui.icon(R.drawable.ic_close, getString(R.string.cancel_edit), p.text) { clearReply(); input.setText("") })
        replyBar.visibility = View.VISIBLE
        input.setText(msg.text); input.setSelection(input.text.length); input.requestFocus()
        updateAction()
    }

    private fun clearReply() { replyTo = null; editing = null; replyQuote = ""; replyBar.visibility = View.GONE; updateAction() }

    private fun forward(msg: Message) {
        val chats = m.forwardTargets(chatId)
        if (chats.isEmpty()) { info(getString(R.string.forward), getString(R.string.no_chats)); return }
        choose(getString(R.string.forward_to), chats.map { it.title }) { i -> bg { m.forward(msg, chats[i].id) }; toast(getString(R.string.forwarded)) }
    }

    private fun react(msg: Message) {
        val emojis = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
        val names = listOf(R.string.r_like, R.string.r_heart, R.string.r_laugh, R.string.r_wow, R.string.r_sad, R.string.r_thanks).map { getString(it) }
        val mine = msg.reactions.optString(m.userId)
        // 12 (ніч), розділ 21.8: шість теперішніх першими, далі «Інші емодзі» — будь-який з панелі.
        val items = emojis.mapIndexed { i, e -> "$e ${names[i]}" } + getString(R.string.emoji_more_reactions) + if (mine.isNotEmpty()) listOf(getString(R.string.remove_reaction)) else emptyList()
        choose(getString(R.string.react), items) { i ->
            when {
                i < emojis.size -> bg { m.react(msg, emojis[i]) }
                i == emojis.size -> EmojiPicker.show(this) { e -> bg { m.react(msg, e) } }
                else -> bg { m.react(msg, "") }
            }
        }
    }

    // ---------- опис повідомлення для диктора: хто, текст, час, прочитано чи ні

    /** Як диктор читає повідомлення: частини і порядок вибирає людина (А4), від початку як раніше. */
    private val readOrder by lazy { ua.lastivka.core.ReadOrder.decode(m.setting("mf", ""), ua.lastivka.core.ReadOrder.MESSAGE_PARTS, ua.lastivka.core.ReadOrder.messageDefault) }
    private val readStyle by lazy { ua.lastivka.core.TimeStyle.decode(m.setting("mfs", "")) }

    fun describe(msg: Message): String {
        val who = if (msg.outgoing) getString(R.string.you) else if (msg.kind == MsgKind.SYSTEM) "" else m.senderName(msg.chatId, msg.sender)
        val textParts = mutableListOf<String>()
        if (msg.forwarded) textParts.add(getString(R.string.forwarded_mark))
        if (msg.replyTo.isNotEmpty()) m.store.message(chatId, msg.replyTo)?.takeIf { !it.deleted }?.let { textParts.add(getString(R.string.reply_to_mark, msg.extra.optString("rq").ifEmpty { m.previewText(it).take(40) })) }
        val parts = textParts
        parts.add(when {
            msg.deleted -> getString(R.string.message_deleted)
            m.isOnce(msg) -> ViewOnce.describe(this, msg, m.previewText(msg))
            msg.kind == MsgKind.VOICE -> getString(R.string.voice_desc, (msg.media?.duration ?: 0) / 1000) + if (VoicePlayer.currentId == msg.msgId) ", " + getString(R.string.playing) else ""
            msg.kind == MsgKind.PHOTO -> getString(R.string.kind_photo) + if (msg.text.isNotEmpty()) ", " + msg.text else ""
            msg.kind == MsgKind.POLL -> Extras.pollText(this, msg)
            msg.kind == MsgKind.TODO -> Night12.todoText(this, msg)
            msg.kind == MsgKind.CONTACT -> getString(R.string.contact_desc, msg.extra.optString("n"), msg.extra.optString("p"))
            msg.kind == MsgKind.LOCATION -> LiveLocation.describe(this, m, msg) ?: (getString(R.string.location_desc) + ", ± ${msg.extra.optDouble("acc", 0.0).toInt()} м")
            msg.kind == MsgKind.FILE -> getString(R.string.file_desc, msg.media?.name ?: "", Attachments.size(this, msg.media?.size ?: 0)) + if (msg.media?.local.isNullOrEmpty()) ", " + getString(R.string.not_downloaded) else ""
            else -> if (msg.msgId in revealed) msg.text else ua.lastivka.core.TextFormat.readable(msg.text, msg.extra.optJSONArray("fmt"), getString(R.string.fmt_hidden_word))
        })
        if (msg.edited) parts.add(getString(R.string.edited))
        m.store.group(chatId)?.takeIf { it.channel && msg.commentOf.isEmpty() && msg.kind != MsgKind.SYSTEM }?.let { ch ->
            if (ch.perm("sign", false)) parts.add(getString(R.string.post_signed, if (msg.outgoing) m.myName else m.senderName(msg.chatId, msg.sender)))
            if (ch.perm("views")) viewCounts[msg.msgId]?.let { parts.add(getString(R.string.post_views, it)) }
        }
        // 4.2: «Коментарі, 12, нових 3» прямо в рядку допису (у групі — «Відповіді в гілці»).
        val gd = m.store.group(chatId)
        if (gd != null && msg.commentOf.isEmpty() && commentsOf == null) m.comments(chatId, msg.msgId).size.takeIf { it > 0 }?.let { n ->
            val new = m.commentsUnread(chatId, msg.msgId)
            parts.add(if (gd.channel) (if (new > 0) getString(R.string.comments_row_new, n, new) else getString(R.string.comments_row, n))
                else (if (new > 0) getString(R.string.thread_row_new, n, new) else getString(R.string.thread_row, n)))
        }
        val r = msg.reactions
        if (r.length() > 0) parts.add(getString(R.string.reactions_desc, r.keys().asSequence().map { r.getString(it) }.groupBy { it }.map { "${it.key} ${it.value.size}" }.joinToString(" ")))
        if (msg.kind == MsgKind.SYSTEM) return parts.joinToString(", ")
        val read = if (msg.outgoing) getString(when (msg.status) {
            MsgStatus.SENDING -> R.string.st_sending; MsgStatus.SENT -> R.string.st_sent; MsgStatus.DELIVERED -> R.string.st_delivered
            MsgStatus.READ -> R.string.st_read; else -> R.string.st_failed
        }) else if (msg.readAt == 0L) getString(R.string.st_new) else ""
        // Час як раніше («21:44»), якщо людина не вибрала «5 хвилин тому».
        val timeText = if (readStyle.relative) ua.lastivka.core.Phrase.time(msg.ts, System.currentTimeMillis(), true) else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.ts))
        val out = ArrayList<String>()
        for (p in readOrder.enabled) when (p) {
            "name" -> if (who.isNotEmpty()) out.add(who)
            "text" -> out.add(parts.joinToString(", "))
            "time" -> out.add(timeText)
            "read" -> if (read.isNotEmpty()) out.add(read)
        }
        return out.joinToString(", ")
    }
}

/** Повідомлення в чаті: мої праворуч, чужі ліворуч, різного кольору. */
/** Тексти в бульбашці диктор не читає окремо: їх уже сказано в описі рядка. Кнопки лишаються. */
private fun hideTextsFromReader(v: View) {
    if (v is ViewGroup) { v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; for (i in 0 until v.childCount) hideTextsFromReader(v.getChildAt(i)) }
    else if (!v.isClickable) v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

class MessageAdapter(private val a: ChatActivity) : BaseAdapter() {
    var items: List<Message> = emptyList()
    private val ui = a.ui
    private val p = a.p
    private val m = a.m

    override fun getCount() = items.size
    override fun getItem(i: Int) = items[i]
    override fun getItemId(i: Int) = items[i].localId
    override fun hasStableIds() = true

    /** Лише значок «грає / пауза» і дія в меню диктора. */
    fun markPlaying(row: View, msg: Message) {
        row.findViewById<ImageView>(R.id.msg_play)?.setImageResource(if (VoicePlayer.currentId == msg.msgId && VoicePlayer.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        row.accessibilityActions(a.rowActions(msg))
    }

    override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
        val msg = items[i]
        val ts = (14 + m.setting("text_size", "4").toInt() * 2).toFloat()
        // Той самий рядок для того самого повідомлення: фокус диктора лишається на місці.
        val row = ((convert as? LinearLayout)?.takeIf { (it.getTag(R.id.msg_row) as? Message)?.localId == msg.localId }?.apply { removeAllViews() } ?: LinearLayout(a)).apply { setTag(R.id.msg_row, msg); setPadding(0, ui.dp(3), 0, ui.dp(3)); gravity = if (msg.kind == MsgKind.SYSTEM) Gravity.CENTER else if (msg.outgoing) Gravity.END else Gravity.START }
        if (msg.kind == MsgKind.SYSTEM) {
            row.addView(ui.text(msg.text, 14, p.text2).apply { gravity = Gravity.CENTER; background = ui.rounded(p.surface, 10); setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6)) })
            row.contentDescription = msg.text
            return row
        }
        val bubble = ui.vertical().apply {
            background = ui.rounded(if (msg.outgoing) p.bubbleMe else p.bubbleThem, 16)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(6))
        }
        if (!msg.outgoing && a.intent.let { m.store.group(msg.chatId) != null }) bubble.addView(TextView(a).apply { text = m.senderName(msg.chatId, msg.sender); setTextColor(p.blue); textSize = 14f; setTypeface(null, Typeface.BOLD) })
        if (msg.forwarded) bubble.addView(ui.text(a.getString(R.string.forwarded_mark), 13, p.text2))
        // 11.6: відповідь на видалене — звичайне повідомлення, без цитати.
        if (msg.replyTo.isNotEmpty()) m.store.message(msg.chatId, msg.replyTo)?.takeIf { !it.deleted }?.let { r ->
            bubble.addView(ui.text("${m.senderName(r.chatId, r.sender)}: ${msg.extra.optString("rq").ifEmpty { m.previewText(r).take(60) }}", 13, p.text2).apply { background = ui.rounded(p.surface, 8); setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4)) })
        }
        when {
            msg.deleted -> bubble.addView(ui.text(a.getString(R.string.message_deleted), ts.toInt(), p.text2).apply { setTypeface(null, Typeface.ITALIC) })
            // 12 (ніч), 22.3: «один раз» у стрічці не показується — лише напис.
            a.m.isOnce(msg) -> bubble.addView(ui.text(ViewOnce.describe(a, msg, a.m.previewText(msg)), ts.toInt(), p.text2).apply { setTypeface(null, Typeface.ITALIC) })
            msg.kind == MsgKind.VOICE -> {
                val playing = VoicePlayer.currentId == msg.msgId && VoicePlayer.playing
                bubble.addView(ui.horizontal().apply {
                    addView(ImageView(a).apply { id = R.id.msg_play; setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow); imageTintList = ColorStateList.valueOf(p.blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
                    addView(ui.text(a.getString(R.string.voice_short, (msg.media?.duration ?: 0) / 1000), ts.toInt()))
                })
            }
            msg.kind == MsgKind.PHOTO -> {
                val f = msg.media?.local?.takeIf { it.isNotEmpty() }?.let { File(it) }
                if (f != null && f.exists()) bubble.addView(ImageView(a).apply {
                    setImageBitmap(Attachments.thumb(f, ui.dp(220))); adjustViewBounds = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(ui.dp(220), ViewGroup.LayoutParams.WRAP_CONTENT))
                else bubble.addView(ui.text(a.getString(R.string.photo_tap_download), ts.toInt(), p.text2))
                if (msg.text.isNotEmpty()) bubble.addView(ui.text(msg.text, ts.toInt()))
            }
            msg.kind == MsgKind.FILE || msg.kind == MsgKind.VIDEO -> bubble.addView(ui.horizontal().apply {
                addView(ImageView(a).apply { setImageResource(R.drawable.ic_insert_drive_file); imageTintList = ColorStateList.valueOf(p.blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)))
                addView(ui.text("${msg.media?.name}\n${Attachments.size(a, msg.media?.size ?: 0)}" + if (msg.media?.local.isNullOrEmpty()) " · " + a.getString(R.string.download) else "", ts.toInt() - 2))
            })
            msg.kind == MsgKind.POLL || msg.kind == MsgKind.CONTACT || msg.kind == MsgKind.LOCATION || msg.kind == MsgKind.TODO -> bubble.addView(TextView(a).apply {
                text = when (msg.kind) { MsgKind.TODO -> Night12.todoLines(a, msg); MsgKind.POLL -> Extras.pollText(a, msg).replace("; ", "\n"); MsgKind.CONTACT -> a.getString(R.string.contact_desc, msg.extra.optString("n"), msg.extra.optString("p")); else -> a.getString(R.string.location_desc) }
                this.textSize = ts; setTextColor(p.text) })
            else -> bubble.addView(TextView(a).apply { text = TextLook.render(msg.text, msg.extra.optJSONArray("fmt"), msg.msgId in a.revealed, p.text2); this.textSize = ts; setTextColor(p.text); setTextIsSelectable(false); setLineSpacing(0f, 1.1f)
                // 12 (ніч), розділ 21.7: одне емодзі в повідомленні трохи рухається, якщо людина це ввімкнула.
                if (EmojiMotion.allowed(a, m)) EmojiText.single(msg.text)?.let { e -> EmojiMotion.attach(this, e) }
                // Посилання видно (підкреслені), але відкриваються через меню повідомлення — так зручно і з диктором.
                if (Links.find(msg.text).isNotEmpty()) { android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS); movementMethod = null; isClickable = false; isFocusable = false; isLongClickable = false } })
        }
        if (m.store.group(msg.chatId)?.channel == true && msg.commentOf.isEmpty()) m.comments(msg.chatId, msg.msgId).size.takeIf { it > 0 }?.let {
            bubble.addView(ui.text(a.getString(R.string.comments_desc, it), 14, p.blue))
        }
        if (msg.reactions.length() > 0) bubble.addView(ui.text(msg.reactions.keys().asSequence().map { msg.reactions.getString(it) }.groupBy { it }.map { "${it.key} ${it.value.size}" }.joinToString("  "), 14))
        val meta = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.ts)) + (if (msg.edited) " · " + a.getString(R.string.edited) else "") + if (msg.outgoing) " " + when (msg.status) {
            MsgStatus.SENDING -> "🕓"; MsgStatus.SENT -> "✓"; MsgStatus.DELIVERED -> "✓✓"; MsgStatus.READ -> "✓✓ " + a.getString(R.string.st_read_short); else -> "⚠ " + a.getString(R.string.st_failed)
        } else ""
        val metaRow = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        if (!msg.deleted && (msg.outgoing || !msg.extra.optBoolean("nofwd"))) {
            // Значок «Поділитися» для зрячих — у рядку з часом. Для диктора дія є в меню повідомлення;
            // окрема кнопка — лише якщо людина її ввімкне в налаштуваннях чатів.
            val share = ui.icon(R.drawable.ic_share, a.getString(R.string.share), p.text2) { Share.open(a, msg) }
            share.isFocusable = false
            if (!m.settingBool("share_button_a11y", false)) share.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            metaRow.addView(share, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
        }
        metaRow.addView(TextView(a).apply { text = meta; textSize = 12f; setTextColor(p.text2); gravity = Gravity.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = ui.dp(8) })
        bubble.addView(metaRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        row.addView(bubble, lp)
        bubble.layoutParams = (bubble.layoutParams as LinearLayout.LayoutParams).apply { if (msg.outgoing) leftMargin = ui.dp(48) else rightMargin = ui.dp(48) }
        bubble.importantForAccessibility = if (m.settingBool("share_button_a11y", false)) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (m.settingBool("share_button_a11y", false)) hideTextsFromReader(bubble)
        row.contentDescription = a.describe(msg)
        row.accessibilityActions(a.rowActions(msg))
        return row
    }
}
