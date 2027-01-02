package ua.lastivka.app

import android.app.Activity
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import ua.lastivka.core.Event
import ua.lastivka.core.Messenger
import ua.lastivka.core.net.Api
import java.io.File
import java.util.concurrent.Executors

/** Програма: одне ядро на весь час роботи, зв'язок, коли програма відкрита. */
class LastivkaApp : Application() {
    lateinit var vault: Vault
    val pool = Executors.newFixedThreadPool(4)
    val main = Handler(Looper.getMainLooper())
    var started = 0
        private set
    val inForeground get() = started > 0
    /** Відкритий зараз чат: у ньому нові повідомлення озвучуються, а не приходять сповіщенням. */
    @Volatile var openChat: String? = null
    lateinit var lock: AppLock
    lateinit var notifier: Notifier

    // Зб. 11: вибрана мова і для написів самої програми (сповіщення, служби).
    override fun attachBaseContext(base: Context) { super.attachBaseContext(Lang.wrap(base)) }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Lang.applyToApp(this)
        // «Як у телефоні»: змінили мову телефона — слова в програмі теж.
        if (Lang.code(this) == Lang.SYSTEM) languageChanged()
    }

    /**
     * 11.6: мову змінено. Для всіх акаунтів на телефоні: назва «Збереженого», останні повідомлення в списку чатів,
     * назви видів сповіщень у налаштуваннях Android і видимі сповіщення — новою мовою.
     */
    fun languageChanged() {
        val title = getString(R.string.saved_title)
        val list = synchronized(this) { messengers.toList() }
        for ((slot, m) in list) {
            m.savedTitle = title
            bg {
                if (m.isRegistered) {
                    try { m.ensureSaved(title) } catch (e: Exception) { }
                    m.relocalize()
                    main.post { try { notifier.refreshVisible(slot) } catch (e: Exception) { } }
                }
            }
        }
        try { notifier = Notifier(this) } catch (e: Exception) { }
        try { CallNotifier.channel(this) } catch (e: Exception) { }
        try { Updates.renameChannel(this) } catch (e: Exception) { }
        try { for ((_, m) in list) if (m.isRegistered) ChannelBook(this).renameAll(m) } catch (e: Exception) { }
        try { ConnectionService.update(this) } catch (e: Exception) { }
    }

    override fun onCreate() {
        super.onCreate()
        Lang.applyToApp(this)
        if (CrashReport.isReportProcess()) return
        CrashReport.install(this)
        RoomVoice.init(this)
        instance = this
        vault = Vault(this)
        lock = AppLock(this)
        notifier = Notifier(this)
        // Зб. 10, 14Б: якщо програма впала під час дзвінка — звичайний режим звуку.
        try { Calls.recoverAfterCrash(this) } catch (e: Exception) { }
        // 12 (ніч): вранішня перевірка днів народження друзів і нагадування (будильники губляться після оновлення програми).
        try { Birthdays.plan(this); Reminders.plan(this) } catch (e: Exception) { }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { if (started++ == 0) onForeground() }
            override fun onActivityStopped(a: Activity) { if (--started == 0) onBackground() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        scheduleSync(this)
        try { Updates.schedule(this) } catch (e: Exception) { }
        // Зб. 10: з'явився інтернет або змінилася мережа — одразу підключитися і забрати нове.
        try {
            getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = onNetworkChanged()
                override fun onLost(network: android.net.Network) { /* обрив помітить сам сокет */ }
            })
        } catch (e: Exception) { }
        // Розділ 9: Ніка знає, коли грає голосове чи аудіо, щоб не говорити поверх нього.
        var wasPlaying = false
        VoicePlayer.addListener { val now = VoicePlayer.playing; if (now != wasPlaying) { wasPlaying = now; try { Nika.event(this, "playing", now) } catch (e: Exception) { } } }
    }

    // ---------------------------------------------------------------- зб. 10, пункт 10: кілька акаунтів, до п'яти
    // Кожен акаунт — окрема база, ключі, файли й налаштування. Акаунт 0 — той, що був до оновлення (нічого не переноситься).
    // Замок на вхід спільний: він зберігається в першому акаунті списку.
    private val accountPrefs by lazy { getSharedPreferences("accounts", MODE_PRIVATE) }
    private val messengers = HashMap<Int, Messenger>()

    /** Номери акаунтів на телефоні, по порядку. */
    val slots: List<Int> get() {
        val raw = accountPrefs.getString("slots", null) ?: return listOf(0)
        return raw.split(",").mapNotNull { it.toIntOrNull() }.ifEmpty { listOf(0) }
    }
    val current: Int get() = accountPrefs.getInt("current", slots.first()).let { if (it in slots) it else slots.first() }
    val multi: Boolean get() = slots.count { slotReady(it) } > 1

    fun slotKey(name: String, slot: Int) = if (slot == 0) name else "${name}_$slot"
    fun slotReady(slot: Int) = vault.get(slotKey("pickle_key", slot)) != null
    fun pickleKey(slot: Int = current): ByteArray? = vault.get(slotKey("pickle_key", slot))

    @Synchronized fun messengerFor(slot: Int): Messenger {
        messengers[slot]?.let { return it }
        val dbKey = vault.getOrCreate(slotKey("db_key", slot))
        val pickleKey = vault.getOrCreate(slotKey("pickle_key", slot))
        val m = Messenger(SqlStore(this, dbKey, if (slot == 0) "lastivka.db" else "lastivka-$slot.db"),
            Api(System.getProperty("lastivka.test.server") ?: BuildInfo.SERVER), pickleKey, File(filesDir, if (slot == 0) "lastivka" else "lastivka-$slot"))
        m.addListener { e -> onEvent(e, slot) }
        // 11.6: слова, що залежать від мови: назва «Збереженого» і останнє повідомлення в списку чатів.
        m.savedTitle = getString(R.string.saved_title)
        bg { if (m.isRegistered) m.relocalize() }
        m.onDriveDone = { id -> bg { DriveFiles.onDone(this, id) } }
        messengers[slot] = m
        Calls.init(this, m)
        PhoneSpace.attach(this, m)
        return m
    }

    val messenger: Messenger get() = messengerFor(current)
    private val _messenger: Messenger? get() = synchronized(this) { messengers[current] }
    /** Перший акаунт списку: у ньому спільний замок. */
    val primaryMessenger: Messenger get() = messengerFor(slots.firstOrNull { slotReady(it) } ?: current)

    val messengerReady: Boolean get() = slotReady(current)

    /** Слухачі зміни акаунта (головний екран оновлює кнопку з іменем). */
    val accountListeners = ArrayList<() -> Unit>()

    /** Перемкнути акаунт. Повідомлення продовжують приходити на всі акаунти. */
    fun switchAccount(slot: Int) {
        if (slot !in slots || slot == current) return
        accountPrefs.edit().putInt("current", slot).apply()
        openChat = null
        for (l in accountListeners.toList()) try { l() } catch (e: Exception) { }
    }

    /** «Додати акаунт»: новий порожній номер; далі звичайне створення або вхід. Не більше трьох. */
    fun addAccountSlot(): Int? {
        val list = slots.filter { slotReady(it) || it == current }
        if (list.size >= Accounts.MAX) return null
        val n = (0..9).first { it !in slots }
        accountPrefs.edit().putString("slots", (list + n).joinToString(",")).putInt("current", n).apply()
        return n
    }

    /** Порожній номер, з якого так і не створили акаунт: прибрати й повернутися до попереднього. */
    fun dropEmptySlot(back: Int) {
        val s = current
        if (slotReady(s) && messengerFor(s).isRegistered) return
        accountPrefs.edit().putString("slots", slots.filter { it != s }.joinToString(",")).putInt("current", back).apply()
        synchronized(this) { messengers.remove(s) }
    }

    /** Кількість нових повідомлень в акаунті. */
    fun unreadIn(slot: Int): Int = try { messengerFor(slot).store.chats().sumOf { it.unread } } catch (e: Exception) { 0 }
    fun accountName(slot: Int): String = try { messengerFor(slot).store.get("name") ?: "" } catch (e: Exception) { "" }

    /** Після відновлення копії: ключ сесій із копії (для поточного акаунта). */
    @Synchronized fun adoptPickleKey(key: ByteArray) {
        val s = current
        vault.set(slotKey("pickle_key", s), key)
        messengers.remove(s)?.disconnect()
    }

    /** Вийти з поточного акаунта на цьому телефоні: стерти його дані. Інші акаунти лишаються. */
    @Synchronized fun resetAll() {
        val s = current
        messengers.remove(s)?.let { it.disconnect(); it.wipeLocal() } ?: run { if (slotReady(s)) { val m = messengerFor(s); messengers.remove(s); m.disconnect(); m.wipeLocal() } }
        vault.remove(slotKey("pickle_key", s))
        val rest = slots.filter { it != s && slotReady(it) }
        if (rest.isNotEmpty()) accountPrefs.edit().putString("slots", rest.joinToString(",")).putInt("current", rest.first()).apply()
        else accountPrefs.edit().remove("slots").remove("current").apply()
        if (s != 0) { deleteDatabase("lastivka-$s.db"); vault.remove(slotKey("db_key", s)) }
    }

    /** Усі акаунти, у які вже ввійшли. */
    fun readyMessengers(): List<Pair<Int, Messenger>> = slots.filter { slotReady(it) }.map { it to messengerFor(it) }.filter { it.second.isRegistered }

    private fun onEvent(e: Event, slot: Int = current) {
        val notifyOn = try { messengerFor(slot).settingBool("notif_account_on", true) } catch (x: Exception) { true }
        when (e) {
            // 12: чат кімнати «Вітальні» — свої сповіщення (за налаштуваннями кімнати), не як у звичайних чатах.
            is Event.Incoming -> if (e.chat.kind == ua.lastivka.core.Rooms.KIND_ROOM) { if (notifyOn) try { RoomNotify.onEvent(this, slot, messengerFor(slot), e) } catch (x: Exception) { } } else {
                // Зб. 10: сповіщення кожного акаунта можна вимкнути; у сповіщенні сказано, на який акаунт.
                if (notifyOn && (started == 0 || openChat != e.chat.id || slot != current)) notifier.message(e.chat, e.message, e.senderName, slot)
                // Розділ 9: подія для Ніки про нове повідомлення (лише ім'я і чат, без тексту), якщо людина дозволила.
                if (!e.message.silent && _messenger?.settingBool("nika_read_aloud", true) == true) try { Nika.event(this, "new_message", e.chat.title) } catch (x: Exception) { }
            }
            // 11.6: видалене в обох — прибрати з плеєра і зі сповіщення (інші нові повідомлення чату лишаються, без звуку).
            is Event.Deleted -> {
                main.post { try { VoicePlayer.onDeleted(e.chatId, e.msgId) } catch (x: Exception) { } }
                if (e.wasUnread) try { notifier.afterDelete(e.chatId, slot) } catch (x: Exception) { }
            }
            is Event.RoomRequest, is Event.RoomCall, is Event.RoomBoard, is Event.RoomPresence, is Event.RoomDeleted ->
                if (notifyOn) try { RoomNotify.onEvent(this, slot, messengerFor(slot), e) } catch (x: Exception) { }
            // 14: щойно дозволили — коридор відкривається сам, якщо програма відкрита; інакше сповіщення «Вас прийняли».
            is Event.RoomAdded -> if (inForeground && slot == current) main.post { RoomMoves.openHall(this, slot, e.room) }
                else if (notifyOn) try { RoomNotify.onEvent(this, slot, messengerFor(slot), e) } catch (x: Exception) { }
            is Event.RoomMove -> main.post { RoomMoves.onMove(this, slot, e) }
            is Event.LoginAlert -> notifier.loginAlert(e.deviceName, e.deviceId)
            is Event.FriendRequest -> notifier.simple(e.user.hashCode(), getString(R.string.notif_friend_request, e.name), getString(R.string.notif_open_friends))
            is Event.FriendAdded -> if (e.via == "invite") notifier.simple(e.user.hashCode(), getString(R.string.notif_friend_added, e.name), getString(R.string.notif_can_decline))
            is Event.OwnerNotice -> notifier.simple(16, getString(R.string.owner_turn_title), getString(if (e.what == "turn_stop") R.string.owner_turn_stop else R.string.owner_turn_warn, e.gb, e.quota, if (e.provider == "metered") "Metered" else "Cloudflare"))
            is Event.DeviceReplaced -> notifier.simple(7, getString(R.string.replaced_title), getString(R.string.replaced_text))
            is Event.Security -> notifier.simple(15, getString(R.string.security_title), getString(when (e.what) {
                "tfa_on" -> R.string.security_tfa_on; "tfa_off" -> R.string.security_tfa_off; "password_changed" -> R.string.security_password
                "email_changed" -> R.string.security_email; "email_removed" -> R.string.security_email_removed; "logout_others" -> R.string.security_logout_others
                else -> R.string.security_other }))
            else -> {}
        }
    }

    private var retry = 2000L
    private val reconnect = Runnable { connect() }

    private fun onForeground() {
        if (lock.shouldLockOnReturn()) lock.locked = true
        try { if (_messenger != null) DataUsage.sample(this) } catch (e: Exception) { }
        connect()
        // Зб. 11: Firebase — адреса для сигналу від Google в кожному акаунті (мережа лише тоді, коли адреси ще немає).
        if (Push.available(this)) bg { Push.refresh(this) }
        // 11.7: оновлення — не лише раз на кілька годин у фоні, а й коли відкрили програму (не частіше ніж раз на годину).
        if (Updates.available && _messenger?.isRegistered == true) {
            val sp = getSharedPreferences("ui", MODE_PRIVATE); val now = System.currentTimeMillis()
            if (now - sp.getLong("upd_checked", 0) !in 0..3_600_000L) { sp.edit().putLong("upd_checked", now).apply(); bg { try { Updates.background(this) } catch (e: Exception) { } } }
        }
    }

    private fun onBackground() {
        lock.wentBackground()
        try { if (_messenger != null) DataUsage.sample(this) } catch (e: Exception) { }
        // Під час дзвінка зв'язок не рвемо: по ньому йде «завершити».
        // «Завжди на зв'язку» і дзвінок: зв'язок не рвемо (зб. 10, розділ 1).
        main.postDelayed({ if (started == 0 && !Calls.active && !alwaysConnected()) synchronized(this) { messengers.values.toList() }.forEach { it.disconnect() } }, 30_000)
    }

    fun alwaysConnected(): Boolean = try { readyMessengers().any { it.second.settingBool("always_connected", false) } } catch (e: Exception) { false }

    private var lastNetworkChange = 0L
    private fun onNetworkChanged() {
        val m = _messenger ?: return
        if (!m.isRegistered) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastNetworkChange < 3000) return
        lastNetworkChange = now
        if (started > 0 || alwaysConnected() || Calls.active) { main.post { connect(); for ((_, mm) in readyMessengers()) mm.reconnectNow() } }
    }

    /** Зб. 11: до якого часу програма на зв'язку після сигналу від Google (хвилина). */
    @Volatile private var pushWakeUntil = 0L
    private fun pushAwake() = android.os.SystemClock.elapsedRealtime() < pushWakeUntil

    /**
     * Сигнал від Google: з'єднатися з сервером для кожного акаунта й забрати нове (повідомлення, дзвінок).
     * Google дає на це кілька секунд. Дзвінок далі тримає власна служба; без дзвінка через хвилину з'єднання закривається.
     */
    fun wakeFromPush(kind: String, done: () -> Unit) {
        pushWakeUntil = android.os.SystemClock.elapsedRealtime() + 60_000L
        // Сигнал прийшов, хоч з'єднання ніби відкрите: воно «висить» після сну телефона — відкриваємо нове.
        main.post { try { val stale = readyMessengers().filter { it.second.socketOpen }; connect(); for ((_, mm) in stale) mm.reconnectNow() } catch (e: Exception) { } }
        pool.execute {
            try { for ((_, mm) in readyMessengers()) try { mm.sync() } catch (e: Exception) { } } catch (e: Throwable) { }
            done()
        }
        main.postDelayed({
            if (started == 0 && !Calls.active && !alwaysConnected() && !pushAwake()) synchronized(this) { messengers.values.toList() }.forEach { it.disconnect() }
        }, 61_000L)
    }

    fun connect() {
        // Зб. 10: повідомлення і дзвінки приходять на всі акаунти, тож з'єднання — для кожного.
        main.removeCallbacks(reconnect)
        for ((slot, m) in readyMessengers()) {
            if (m.replaced || m.loginWaiting) continue
            // У фоні — лише акаунти з «Завжди на зв'язку» (і поточний під час дзвінка): менше з'єднань, менше батареї.
            if (started == 0 && !m.settingBool("always_connected", false) && !(Calls.active && slot == current) && !pushAwake()) continue
            m.connect { bg { m.sync() } }
            bg { try { m.sync(); retry = 2000L } catch (e: Exception) { main.postDelayed(reconnect, retry); retry = minOf(retry * 2, 60_000L) } }
        }
    }

    fun bg(block: () -> Unit) { pool.execute { try { block() } catch (e: Throwable) { /* мережа або сервер недоступні */ } } }

    companion object {
        lateinit var instance: LastivkaApp

        /** Раз на 15 хвилин телефон перевіряє нові повідомлення, навіть коли програма закрита. */
        fun scheduleSync(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)!!
            if (js.getPendingJob(1) != null) return
            js.schedule(JobInfo.Builder(1, ComponentName(ctx, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build())
        }
    }
}

val Context.app: LastivkaApp get() = applicationContext as LastivkaApp
