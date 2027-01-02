package ua.lastivka.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.security.MessageDigest

/**
 * Зв'язок із Нікою. Ніка й Ластівка — дві окремі програми; код однієї не переноситься в іншу.
 *
 * Ніка під'єднується до служби NikaService і надсилає команди (Message з Bundle "command").
 * Ластівка приймає їх лише від справжньої Ніки: перевіряє, хто надіслав (sendingUid),
 * і відбиток ключа підпису цієї програми. Назви команд — у docs/nika.md (їх погоджує власник).
 */
object Nika {
    val PACKAGES = listOf("ua.nika.app", "ua.nika.smartkey", "ua.nika.smartkey.lite", "ua.nika.smartkey.classic")

    /** Відбитки ключа підпису Ніки (SHA-256). Задаються в android/gradle.properties: lastivka.nikaCert. */
    private val TRUSTED = BuildInfo.NIKA_CERT.split(',').map { it.trim().replace(":", "").lowercase() }.filter { it.isNotEmpty() }

    fun installed(ctx: Context) = PACKAGES.any { try { ctx.packageManager.getPackageInfo(it, 0); true } catch (e: Exception) { false } }

    private fun certOf(ctx: Context, pkg: String): List<String> = try {
        @Suppress("DEPRECATION")
        val sigs = if (android.os.Build.VERSION.SDK_INT >= 28)
            ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.toList() ?: emptyList()
        else ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.toList() ?: emptyList()
        sigs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
    } catch (e: Exception) { emptyList() }

    /**
     * Чи справжня це Ніка. Якщо відбиток ще не задано, перший раз запам'ятовується підпис
     * встановленої Ніки, а далі команди з іншим підписом не приймаються.
     */
    fun trusted(ctx: Context, uid: Int): Boolean {
        val pkgs = ctx.packageManager.getPackagesForUid(uid) ?: return false
        val pkg = pkgs.firstOrNull { it in PACKAGES } ?: return false
        return trustedPackage(ctx, pkg)
    }

    /** 12 (ніч): та сама перевірка підпису для програми за назвою (помічник Ніка, розділ 24). */
    fun trustedPackage(ctx: Context, pkg: String): Boolean {
        if (pkg !in PACKAGES) return false
        val certs = certOf(ctx, pkg)
        if (certs.isEmpty()) return false
        if (TRUSTED.isNotEmpty()) return certs.any { it in TRUSTED }
        val prefs = ctx.getSharedPreferences("nika", 0)
        val pinned = prefs.getString("cert_$pkg", null)
        if (pinned == null) { prefs.edit().putString("cert_$pkg", certs.first()).apply(); return true }
        return pinned in certs
    }

    private val subscribers = ArrayList<Messenger>()

    /** 12 (ніч): поточний стан подій recording, playing, call, room, room_talk, щоб Ніка, яка під'єдналася пізніше, знала його одразу. */
    private val state = LinkedHashMap<String, Boolean>()

    fun subscribe(m: Messenger) {
        synchronized(subscribers) { if (subscribers.none { it.binder == m.binder }) subscribers.add(m) }
        val now = synchronized(state) { state.filterValues { it } }
        for ((name, value) in now) try {
            m.send(Message.obtain().apply { what = 2; data = android.os.Bundle().apply { putString("event", name); putBoolean("value", value) } })
        } catch (e: Exception) { }
    }

    /** Подія для Ніки: запис почався/закінчився, нове повідомлення. */
    fun event(ctx: Context, name: String, value: Any?) {
        val b = android.os.Bundle().apply {
            putString("event", name)
            when (value) { is Boolean -> putBoolean("value", value); is String -> putString("value", value); null -> {} else -> putString("value", value.toString()) }
        }
        if (value is Boolean && name in STATE_EVENTS) synchronized(state) { state[name] = value }
        synchronized(subscribers) {
            val dead = ArrayList<Messenger>()
            for (s in subscribers) try { s.send(Message.obtain().apply { what = 2; data = b }) } catch (e: Exception) { dead.add(s) }
            subscribers.removeAll(dead)
        }
        for (pkg in PACKAGES) {
            val i = Intent("ua.lastivka.EVENT").setPackage(pkg).putExtras(b)
            // 12 (ніч): на Android 14 Ластівка називає себе, і Ніка може перевірити, що подія справді від неї.
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                try { ctx.sendBroadcast(i, null, android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()); continue } catch (e: Exception) { }
            }
            ctx.sendBroadcast(i)
        }
    }

    private val STATE_EVENTS = setOf("recording", "playing", "call", "room", "room_talk")
}

/** Служба для команд Ніки. */
class NikaService : Service() {
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val ctx = this@NikaService
            if (!ctx.app.messengerReady || !ctx.app.messenger.settingBool("nika_commands", true)) return
            if (!Nika.trusted(ctx, msg.sendingUid)) return
            val cmd = msg.data?.getString("command") ?: return
            val reply = msg.replyTo
            fun answer(ok: Boolean, text: String = "") {
                try { reply?.send(Message.obtain().apply { what = 1; data = android.os.Bundle().apply { putString("command", cmd); putBoolean("ok", ok); putString("text", text) } }) } catch (e: Exception) { }
            }
            when (cmd) {
                "subscribe" -> { reply?.let { Nika.subscribe(it) }; answer(true) }
                "open_chats" -> { startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); answer(true) }
                "open_chat" -> {
                    val id = msg.data.getString("chat") ?: ctx.app.messenger.chatList().firstOrNull()?.id
                    if (id != null) startActivity(Intent(ctx, ChatActivity::class.java).putExtra("chat", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    answer(id != null)
                }
                "play_last_voice", "record_start", "record_send", "record_cancel" -> {
                    startActivity(Intent(ctx, NikaActionActivity::class.java).putExtra("command", cmd).putExtra("chat", msg.data.getString("chat")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    answer(true)
                }
                // Розділ 9: плеєр, дзвінок, теми.
                "player_toggle" -> { VoicePlayer.pauseOrResume(); answer(VoicePlayer.active) }
                "player_next" -> answer(VoicePlayer.hasNext().also { if (it) VoicePlayer.next(ctx) })
                "player_prev" -> { VoicePlayer.prev(ctx); answer(VoicePlayer.active) }
                "player_back10" -> { VoicePlayer.seekBy(-10_000); answer(VoicePlayer.active) }
                "player_forward10" -> { VoicePlayer.seekBy(10_000); answer(VoicePlayer.active) }
                "player_close" -> { VoicePlayer.close(); answer(true) }
                "call_answer" -> { if (Calls.state == Calls.State.RINGING_IN) { startActivity(Intent(ctx, CallActivity::class.java).putExtra("accept", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); answer(true) } else answer(false, "no_call") }
                "call_end" -> { val a = Calls.active; if (Calls.state == Calls.State.RINGING_IN) Calls.reject() else Calls.hangUp(); answer(a) }
                "call_mute" -> { if (Calls.active) Calls.toggleMute(); answer(Calls.active, if (Calls.muted) "muted" else "unmuted") }
                "call_speaker" -> { if (Calls.active) Calls.toggleSpeaker(ctx); answer(Calls.active, if (Calls.speakerOn) "speaker" else "earpiece") }
                // 12: кімната «Вітальні». room_mic — увімкнути/вимкнути «Трансляцію» (мікрофон без утримування), room_leave — вийти в коридор.
                "room_mic" -> { if (RoomVoice.active) { RoomVoice.toggleBroadcast(); answer(true, if (RoomVoice.broadcast) "on" else "off") } else answer(false, "no_room") }
                "room_leave" -> { val a = RoomVoice.active; RoomVoice.leave(ctx); answer(a, if (a) "" else "no_room") }
                "call_state" -> answer(true, Calls.state.name.lowercase() + (if (Calls.active) ":" + Calls.name() else ""))
                "open_topics" -> {
                    val id = msg.data.getString("chat")
                    if (id != null && ctx.app.messenger.store.group(id) != null) { startActivity(Intent(ctx, TopicsActivity::class.java).putExtra("group", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); answer(true) } else answer(false, "no_group")
                }
                "last_message" -> {
                    val m = ctx.app.messenger
                    val chat = m.chatList().firstOrNull()
                    answer(chat != null, if (chat == null) "" else "${chat.title}: ${chat.lastText}")
                }
                else -> answer(false, "unknown")
            }
        }
    }
    private val messenger = Messenger(handler)
    override fun onBind(intent: Intent?): IBinder = messenger.binder
}

/**
 * Прозорий екран для команд Ніки, яким потрібен мікрофон або програвач.
 * Відкриває потрібний чат і виконує дію, як людина натиснула б кнопку.
 */
class NikaActionActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val m = app.messenger
        val chat = intent.getStringExtra("chat") ?: m.chatList().firstOrNull()?.id
        if (chat == null) { finish(); return }
        startActivity(Intent(this, ChatActivity::class.java).putExtra("chat", chat).putExtra("nika", intent.getStringExtra("command")).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
