package ua.lastivka.app

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.LinearLayout
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.RadioGroup
import ua.lastivka.core.Phrase
import ua.lastivka.core.ReadOrder
import ua.lastivka.core.TimeStyle
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.ChatKind
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Види сповіщень, для кожного своя мелодія (частина А1). */
object SoundTypes {
    val ALL = listOf("direct", "group", "channel", "call", "comment")
    fun label(ctx: Context, t: String): String = ctx.getString(when (t) {
        "group" -> R.string.snd_type_group; "channel" -> R.string.snd_type_channel; "call" -> R.string.snd_type_call
        "comment" -> R.string.snd_type_comment; else -> R.string.snd_type_direct
    })
    fun of(chat: Chat): String = when (chat.kind) {
        ChatKind.GROUP -> if (try { LastivkaApp.instance.messenger.store.group(chat.id)?.channel == true } catch (e: Exception) { false }) "channel" else "group"
        "channel" -> "channel"; else -> "direct"
    }
    /** Тип для звуку й вигляду сповіщення: коментар до допису каналу — окремо. */
    fun of(chat: Chat, msg: ua.lastivka.core.model.Message): String = if (msg.commentOf.isNotEmpty()) "comment" else of(chat)
}

/**
 * Канали сповіщень. В Android звук каналу змінити не можна, тому для нової мелодії
 * створюється новий канал (з новим номером), а старий прибирається.
 */
class ChannelBook(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)!!
    private val m get() = ctx.app.messenger

    private fun ver(key: String) = m.setting("chv_$key", "1").toIntOrNull() ?: 1

    fun typeSound(type: String): String = m.setting("snd_$type", "")

    /** Канал для повідомлення цього чату: своя мелодія чату, інакше мелодія виду. */
    fun channelFor(type: String, chat: Chat?): String {
        val own = chat?.sound.orEmpty()
        return if (chat != null && own.isNotEmpty()) ensure("c_${chat.id}", own, chat.title, type)
        else ensure("t_$type", typeSound(type), ctx.getString(R.string.ch_type, SoundTypes.label(ctx, type)), type)
    }

    private fun ensure(key: String, sound: String, name: String, type: String): String {
        val id = "${key}_${ver(key)}"
        if (nm.getNotificationChannel(id) == null) {
            val ch = NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH)
            val usage = if (type == "call") AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT
            val attrs = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            // Зб. 10: «Звук» вимкнено — канал без звуку, навіть якщо вібрація ввімкнена.
            when (if (!m.settingBool("notif_sound", true)) "none" else sound) {
                "none" -> ch.setSound(null, null)
                "" -> ch.setSound(RingtoneManager.getDefaultUri(if (type == "call") RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION), attrs)
                else -> ch.setSound(Uri.parse(sound), attrs)
            }
            ch.enableVibration(m.settingBool("notif_vibrate", true))
            nm.createNotificationChannel(ch)
        }
        return id
    }

    fun setTypeSound(type: String, sound: String) { m.setSetting("snd_$type", sound); rebuild("t_$type") }

    fun setChatSound(chatId: String, sound: String) { m.setChatSound(chatId, sound); rebuild("c_$chatId") }

    /** 11.6: після зміни мови — нові назви видів сповіщень (налаштування людини в каналі лишаються). */
    fun renameAll(mm: ua.lastivka.core.Messenger) {
        for (t in SoundTypes.ALL) {
            val key = "t_$t"
            val id = "${key}_${mm.setting("chv_$key", "1").toIntOrNull() ?: 1}"
            if (nm.getNotificationChannel(id) != null) nm.createNotificationChannel(NotificationChannel(id, ctx.getString(R.string.ch_type, SoundTypes.label(ctx, t)), NotificationManager.IMPORTANCE_HIGH))
        }
    }

    /** Після зміни вібрації: перебудувати всі канали. */
    fun rebuildAll() {
        for (t in SoundTypes.ALL) rebuild("t_$t")
        for (c in m.store.chats()) if (c.sound.isNotEmpty()) rebuild("c_${c.id}")
    }

    private fun rebuild(key: String) {
        try { nm.deleteNotificationChannel("${key}_${ver(key)}") } catch (e: Exception) { }
        m.setSetting("chv_$key", (ver(key) + 1).toString())
    }

    fun soundName(sound: String): String = when (sound) {
        "" -> ctx.getString(R.string.snd_default)
        "none" -> ctx.getString(R.string.snd_none)
        else -> Melodies.of(sound)?.let { Melodies.name(ctx, it) } ?: try { RingtoneManager.getRingtone(ctx, Uri.parse(sound))?.getTitle(ctx) } catch (e: Exception) { null } ?: ctx.getString(R.string.snd_custom)
    }
}

/**
 * 11.7: власні мелодії Ластівки (tools/make_melodies.py), у APK без стиснення. Будь-яку можна поставити на будь-який вид сповіщень і на окремий чат.
 * Зберігається адреса з назвою файлу, а не номером: номери змінюються від збірки до збірки.
 */
object Melodies {
    // 12 (ніч), розділ 23: ще 30 мелодій дописано в кінець, старі номери не змінилися.
    val CALL = (1..20).map { "mel_call_$it" }
    val MSG = (1..20).map { "mel_msg_$it" }
    val GROUP = (1..10).map { "mel_grp_$it" }
    val CHANNEL = (1..10).map { "mel_chn_$it" }
    /** Спершу ті, що зроблені для цього виду. */
    fun list(type: String): List<String> = when (type) {
        "call" -> CALL + MSG + GROUP + CHANNEL; "group", "comment" -> GROUP + MSG + CHANNEL + CALL; "channel" -> CHANNEL + GROUP + MSG + CALL; else -> MSG + GROUP + CHANNEL + CALL
    }
    private fun prefix(ctx: Context) = "android.resource://" + ctx.packageName + "/raw/"
    fun uri(ctx: Context, id: String) = prefix(ctx) + id
    fun of(sound: String): String? = sound.substringAfter("/raw/", "").takeIf { sound.startsWith("android.resource://") && it.startsWith("mel_") }
    fun raw(ctx: Context, id: String): Int = ctx.resources.getIdentifier(id, "raw", ctx.packageName)
    fun name(ctx: Context, id: String): String {
        val kind = when { id.startsWith("mel_call") -> R.string.mel_names_call; id.startsWith("mel_msg") -> R.string.mel_names_msg; id.startsWith("mel_grp") -> R.string.mel_names_grp; else -> R.string.mel_names_chn }
        return ctx.getString(kind).split("|").getOrNull((id.substringAfterLast('_').toIntOrNull() ?: 1) - 1) ?: id
    }
    fun kind(ctx: Context, id: String): String = ctx.getString(when { id.startsWith("mel_call") -> R.string.mel_for_call; id.startsWith("mel_msg") -> R.string.mel_for_msg; id.startsWith("mel_grp") -> R.string.mel_for_grp; else -> R.string.mel_for_chn })

    private var player: android.media.MediaPlayer? = null
    fun stop() { try { player?.stop(); player?.release() } catch (e: Exception) { }; player = null }
    fun play(ctx: Context, id: String) {
        stop(); VoicePlayer.pause()
        try { player = android.media.MediaPlayer.create(ctx, raw(ctx, id))?.apply { setOnCompletionListener { stop() }; start() } } catch (e: Exception) { }
    }
}

/** Вибір мелодії для виду сповіщень (extra "type") або для одного чату (extra "chat"). */
class SoundsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private val book by lazy { ChannelBook(this) }
    private var type = ""
    private var chatId = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        type = intent.getStringExtra("type") ?: ""
        chatId = intent.getStringExtra("chat") ?: ""
        body = screen(getString(if (chatId.isNotEmpty()) R.string.chat_sound else R.string.snd_title)) {}
    }

    // Список перебудовується щоразу, коли людина повертається: біля кожного виду одразу нова мелодія.
    override fun onResume() { super.onResume(); build() }

    private fun current(): String = if (chatId.isNotEmpty()) m.store.chat(chatId)?.sound.orEmpty() else book.typeSound(type)

    private fun build() {
        body.removeAllViews()
        if (type.isEmpty() && chatId.isEmpty()) {
            // Список видів: особисті, групи, канали, дзвінки, коментарі.
            for (t in SoundTypes.ALL) body.addView(ui.row(SoundTypes.label(this, t), book.soundName(book.typeSound(t))) {
                startActivity(Intent(this, SoundsActivity::class.java).putExtra("type", t))
            })
            return
        }
        val title = if (chatId.isNotEmpty()) m.chatTitle(chatId) else SoundTypes.label(this, type)
        val cur = current()
        body.addView(ui.title(title, 20))
        body.addView(ui.text(if (chatId.isNotEmpty() && cur.isEmpty()) getString(R.string.snd_as_all) else book.soundName(cur), 17, p.text2))
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.mel_title)) { pickMelody(title, cur) })
        body.addView(ui.text(getString(R.string.mel_sub), 15, p.text2))
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.snd_phone), primary = false) {
            val ringtoneType = if (type == "call") RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION
            val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, ringtoneType)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, title)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                // Стандартний звук — передаємо стандартну мелодію телефона; null означав би «Без звуку».
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, when { cur == "none" -> null; cur.isEmpty() -> RingtoneManager.getDefaultUri(ringtoneType); else -> Uri.parse(cur) })
            try { startActivityForResult(i, REQ_RINGTONE) } catch (e: Exception) { showError(e) }
        })
        body.addView(ui.text(getString(R.string.snd_explain), 15, p.text2))
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.snd_own_file), primary = false) {
            if (Build.VERSION.SDK_INT < 29) { info(getString(R.string.snd_custom), getString(R.string.snd_own_old)); return@button }
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), REQ_FILE)
        })
        body.addView(ui.space(8))
        body.addView(ui.flatButton(getString(R.string.snd_none)) { save("none") })
        body.addView(ui.flatButton(getString(if (chatId.isNotEmpty()) R.string.snd_as_all else R.string.snd_default)) { save("") })
    }

    /** Список власних мелодій: вибрана одразу грає; «Поставити» зберігає, «Скасувати» лишає, як було. */
    private fun pickMelody(title: String, cur: String) {
        val ids = Melodies.list(type.ifEmpty { m.store.chat(chatId)?.let { SoundTypes.of(it) } ?: "direct" })
        var at = ids.indexOf(Melodies.of(cur))
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(ids.map { Melodies.name(this, it) + ", " + Melodies.kind(this, it) }.toTypedArray(), at) { _, i -> at = i; Melodies.play(this, ids[i]) }
            .setPositiveButton(R.string.mel_set) { _, _ -> if (at >= 0) save(Melodies.uri(this, ids[at])) }
            .setNegativeButton(R.string.cancel, null).setOnDismissListener { Melodies.stop() }.show()
    }

    override fun onStop() { super.onStop(); Melodies.stop() }

    private fun save(sound: String) {
        if (chatId.isNotEmpty()) book.setChatSound(chatId, sound) else book.setTypeSound(type, sound)
        toast(getString(R.string.snd_saved))
        build()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_RINGTONE -> {
                @Suppress("DEPRECATION") val uri: Uri? = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                save(when {
                    uri == null -> "none"
                    RingtoneManager.isDefault(uri) -> ""
                    else -> uri.toString()
                })
            }
            REQ_FILE -> {
                val src = data.data ?: return
                task({ copyToNotifications(src) }, { save(it) })
            }
        }
    }

    /** Свій файл: копія в загальну папку звуків сповіщень, щоб Android міг його грати. */
    private fun copyToNotifications(src: Uri): String {
        if (Build.VERSION.SDK_INT < 29) throw IllegalStateException(getString(R.string.snd_own_old))
        val name = contentResolver.query(src, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "lastivka-${System.currentTimeMillis()}.ogg"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, contentResolver.getType(src) ?: "audio/ogg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_NOTIFICATIONS + "/Ластівка")
            put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val dst = contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IllegalStateException("no_media")
        contentResolver.openInputStream(src)!!.use { i -> contentResolver.openOutputStream(dst)!!.use { o -> i.copyTo(o) } }
        contentResolver.update(dst, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        return dst.toString()
    }

    companion object { const val REQ_RINGTONE = 41; const val REQ_FILE = 42 }
}

/** Вимкнути звук чату на час (частина А2). Після закінчення звук вмикається сам. */
fun BaseActivity.muteChat(chatId: String, after: () -> Unit = {}) {
    val chat = m.store.chat(chatId) ?: return
    val items = mutableListOf<Pair<String, () -> Unit>>()
    val now = System.currentTimeMillis()
    fun set(until: Long) { m.muteUntil(chatId, until); toast(getString(if (until == 0L) R.string.unmuted else R.string.muted_done)); after() }
    if (chat.isMuted()) items.add(getString(R.string.unmute) to { set(0) })
    items.add(getString(R.string.mute_1h) to { set(now + 3600_000L) })
    items.add(getString(R.string.mute_8h) to { set(now + 8 * 3600_000L) })
    items.add(getString(R.string.mute_1d) to { set(now + 24 * 3600_000L) })
    items.add(getString(R.string.mute_1w) to { set(now + 7 * 24 * 3600_000L) })
    items.add(getString(R.string.mute_date) to {
        val c = Calendar.getInstance()
        DatePickerDialog(this, { _, y, mo, d ->
            TimePickerDialog(this, { _, h, mi ->
                val t = Calendar.getInstance().apply { set(y, mo, d, h, mi, 0) }.timeInMillis
                set(if (t > System.currentTimeMillis()) t else 0)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply { datePicker.minDate = System.currentTimeMillis() }.show()
    })
    items.add(getString(R.string.mute_forever) to { set(Long.MAX_VALUE) })
    choose(getString(R.string.mute_title), items.map { it.first }) { items[it].second() }
}

/** «звук вимкнено до 18:00» або «звук вимкнено до 5 січня 18:00». Порожньо, якщо звук є. */
fun mutedText(ctx: Context, chat: Chat): String {
    if (!chat.isMuted()) return ""
    if (chat.muted || chat.mutedUntil == Long.MAX_VALUE) return ctx.getString(R.string.muted_forever)
    val now = System.currentTimeMillis()
    val sameDay = SimpleDateFormat("yyyyMMdd", Locale.US).let { it.format(Date(now)) == it.format(Date(chat.mutedUntil)) }
    val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(chat.mutedUntil))
    val text = if (sameDay) t else Phrase.date(chat.mutedUntil, now, true) + " " + t
    return ctx.getString(R.string.muted_until, text)
}

/** Звуки в чаті (частина А5): кожен окремим перемикачем, гучність повзунком. Звуки свої. */
object ChatSounds {
    // Зб. 10, 13Б–Г: окремі звуки для тексту й голосового, машинка (співрозмовник друкує / коли друкую я).
    val KINDS = listOf("sent", "voice_sent", "received", "rec_start", "rec_end", "error", "typing_peer", "typing_me")
    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()

    fun label(ctx: Context, k: String) = ctx.getString(when (k) {
        "sent" -> R.string.chat_snd_sent; "received" -> R.string.chat_snd_received; "rec_start" -> R.string.chat_snd_rec_start
        "rec_end" -> R.string.chat_snd_rec_end; "voice_sent" -> R.string.chat_snd_voice_sent
        "typing_peer" -> R.string.chat_snd_typing_peer; "typing_me" -> R.string.chat_snd_typing_me; else -> R.string.chat_snd_error
    })

    /**
     * 11.6: на кожну дію п'ять звуків. Перший — той, що був до 11.6 (від початку вибраний він, тож після оновлення нічого не змінюється).
     * «Співрозмовник друкує» і «Коли друкую я» мають спільний набір, але вибір у кожного свій.
     * Звуки зробив tools/make_sounds.py; у APK вони лежать без стиснення (інакше Android їх не відкриває).
     */
    private val SETS = mapOf(
        "sent" to intArrayOf(R.raw.snd_sent, R.raw.snd_sent_2, R.raw.snd_sent_3, R.raw.snd_sent_4, R.raw.snd_sent_5),
        "received" to intArrayOf(R.raw.snd_received, R.raw.snd_received_2, R.raw.snd_received_3, R.raw.snd_received_4, R.raw.snd_received_5),
        "rec_start" to intArrayOf(R.raw.snd_rec_start, R.raw.snd_rec_start_2, R.raw.snd_rec_start_3, R.raw.snd_rec_start_4, R.raw.snd_rec_start_5),
        "rec_end" to intArrayOf(R.raw.snd_rec_end, R.raw.snd_rec_end_2, R.raw.snd_rec_end_3, R.raw.snd_rec_end_4, R.raw.snd_rec_end_5),
        "voice_sent" to intArrayOf(R.raw.snd_voice_sent, R.raw.snd_voice_sent_2, R.raw.snd_voice_sent_3, R.raw.snd_voice_sent_4, R.raw.snd_voice_sent_5),
        "typing" to intArrayOf(R.raw.snd_typing, R.raw.snd_typing_2, R.raw.snd_typing_3, R.raw.snd_typing_4, R.raw.snd_typing_5),
        "error" to intArrayOf(R.raw.snd_error, R.raw.snd_error_2, R.raw.snd_error_3, R.raw.snd_error_4, R.raw.snd_error_5),
    )
    private val NAMES = mapOf(
        "sent" to intArrayOf(R.string.snd_sent_1, R.string.snd_sent_2, R.string.snd_sent_3, R.string.snd_sent_4, R.string.snd_sent_5),
        "received" to intArrayOf(R.string.snd_received_1, R.string.snd_received_2, R.string.snd_received_3, R.string.snd_received_4, R.string.snd_received_5),
        "rec_start" to intArrayOf(R.string.snd_rec_start_1, R.string.snd_rec_start_2, R.string.snd_rec_start_3, R.string.snd_rec_start_4, R.string.snd_rec_start_5),
        "rec_end" to intArrayOf(R.string.snd_rec_end_1, R.string.snd_rec_end_2, R.string.snd_rec_end_3, R.string.snd_rec_end_4, R.string.snd_rec_end_5),
        "voice_sent" to intArrayOf(R.string.snd_voice_sent_1, R.string.snd_voice_sent_2, R.string.snd_voice_sent_3, R.string.snd_voice_sent_4, R.string.snd_voice_sent_5),
        "typing" to intArrayOf(R.string.snd_typing_1, R.string.snd_typing_2, R.string.snd_typing_3, R.string.snd_typing_4, R.string.snd_typing_5),
        "error" to intArrayOf(R.string.snd_error_1, R.string.snd_error_2, R.string.snd_error_3, R.string.snd_error_4, R.string.snd_error_5),
    )
    const val CHOICES = 5
    private fun set(k: String) = if (k.startsWith("typing")) "typing" else k
    /** Вибраний звук дії: 1–5 (1 — той, що був). Зберігається в налаштуваннях акаунта, як і прапорці. */
    fun choice(ctx: Context, k: String) = (ctx.app.messenger.setting("cs_pick_$k", "1").toIntOrNull() ?: 1).coerceIn(1, CHOICES)
    fun setChoice(ctx: Context, k: String, n: Int) = ctx.app.messenger.setSetting("cs_pick_$k", n.coerceIn(1, CHOICES).toString())
    fun soundName(ctx: Context, k: String, n: Int): String = ctx.getString(NAMES.getValue(set(k))[n - 1])
    private fun key(k: String, n: Int) = "${set(k)}_$n"

    private val ready = HashSet<Int>()
    /** Звук попросили зіграти раніше, ніж він завантажився: зіграє, щойно буде готовий (якщо минуло небагато часу). */
    private class Late(val until: Long, val v: Float, val rate: Float)
    private val late = HashMap<Int, Late>()

    /**
     * Звуки йдуть як медіа: системний потік (звуки дотиків) на багатьох телефонах вимкнено або дуже тихий,
     * тож їх не було чути зовсім (звіт власника, 1 січня 2027). Гучність — повзунок «Звуки в чаті» і гучність медіа.
     */
    @Synchronized private fun load(ctx: Context): SoundPool {
        pool?.let { return it }
        val p = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        p.setOnLoadCompleteListener { sp, id, status ->
            if (status == 0) synchronized(this) {
                ready.add(id)
                late.remove(id)?.let { if (android.os.SystemClock.elapsedRealtime() < it.until) sp.play(id, it.v, it.v, 1, 0, it.rate) }
            }
        }
        for ((set, files) in SETS) for ((i, res) in files.withIndex()) ids["${set}_${i + 1}"] = p.load(ctx.applicationContext, res, 1)
        pool = p
        return p
    }

    /** Завантажити звуки наперед (коли відкрито чат), щоб перший теж було чути. */
    fun warm(ctx: Context) { try { load(ctx) } catch (e: Exception) { android.util.Log.w("LastivkaSounds", "load: $e") } }

    @Synchronized private fun fire(p: SoundPool, id0: String, v: Float, rate: Float) {
        val id = ids[id0] ?: return
        if (id in ready) p.play(id, v, v, 1, 0, rate)
        else late[id] = Late(android.os.SystemClock.elapsedRealtime() + 700, v, rate)
    }

    fun enabled(ctx: Context, k: String) = ctx.app.messenger.settingBool("cs_$k", k != "typing_me")
    fun volume(ctx: Context) = (ctx.app.messenger.setting("cs_volume", "100").toIntOrNull() ?: 100).coerceIn(0, 100)
    /** Окрема гучність машинки (від початку тихо). */
    fun typingVolume(ctx: Context) = (ctx.app.messenger.setting("cs_typing_volume", "30").toIntOrNull() ?: 30).coerceIn(0, 100)

    fun play(ctx: Context, k: String) {
        try {
            if (!ctx.app.messengerReady || !enabled(ctx, k)) return
            val v = (if (k.startsWith("typing")) typingVolume(ctx) * volume(ctx) / 100 else volume(ctx)) / 100f
            if (v <= 0f) return
            val p = load(ctx)
            // Машинка трохи різна щоразу: інша висота, як у справжньої.
            val rate = if (k.startsWith("typing")) 0.9f + (Math.random() * 0.25).toFloat() else 1f
            fire(p, key(k, choice(ctx, k)), v, rate)
        } catch (e: Exception) { /* звук не обов'язковий */ }
    }

    /** «Прослухати»: звук грає навіть тоді, коли його вимкнено; машинку — кілька ударів. */
    fun preview(ctx: Context, k: String, n: Int = choice(ctx, k)) {
        try {
            val id = key(k, n)
            val p = load(ctx)
            val v = (if (k.startsWith("typing")) typingVolume(ctx) * volume(ctx) / 100 else volume(ctx)).coerceAtLeast(20) / 100f
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            val times = if (k.startsWith("typing")) listOf(0L, 170L, 300L, 520L, 640L, 900L) else listOf(0L)
            for (t in times) h.postDelayed({ fire(p, id, v, if (k.startsWith("typing")) 0.9f + (Math.random() * 0.25).toFloat() else 1f) }, t + 150)
        } catch (e: Exception) {
            // Не мовчати: сказати, що звук не завантажився.
            android.util.Log.w("LastivkaSounds", "preview: $e")
            android.widget.Toast.makeText(ctx, ctx.getString(R.string.chat_snd_failed, e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * Зб. 10, 13В: друкарська машинка, поки співрозмовник друкує у відкритому чаті. Мовчить, коли я записую голосове,
 * слухаю або говорю по дзвінку, і стихає, поки говорить диктор (будь-яка подія для диктора в чаті — пауза 1,5 с).
 */
object Typewriter {
    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private var ctx: Context? = null
    @Volatile var lastSpeech = 0L
    private val tick = object : Runnable {
        override fun run() {
            val c = ctx ?: return
            val quiet = VoiceRecorder.active || VoicePlayer.playing || Calls.active || System.currentTimeMillis() - lastSpeech < 1500
            if (!quiet) ChatSounds.play(c, "typing_peer")
            // Нерівні паузи між ударами, інколи довша — як людина друкує.
            h.postDelayed(this, (110 + Math.random() * 170).toLong() + if (Math.random() < 0.12) 450L else 0L)
        }
    }
    fun start(c: Context) { if (ctx != null) return; ctx = c.applicationContext; h.post(tick) }
    fun stop() { ctx = null; h.removeCallbacks(tick) }
}

/**
 * Вигляд сповіщення (А3) і читання повідомлень у чаті (А4): які частини і в якому порядку.
 * extra "mode": "notif" або "msg".
 */
class LookActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private var mode = "notif"
    private var type = "direct"
    private var focusPart = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra("mode") ?: "notif"
        body = screen(getString(if (mode == "msg") R.string.msg_look_title else R.string.look_title)) {}
        build()
    }

    private val orderKey get() = if (mode == "msg") "mf" else "nf_$type"
    private val styleKey get() = if (mode == "msg") "mfs" else "nfs_$type"
    private val all get() = if (mode == "msg") ReadOrder.MESSAGE_PARTS else ReadOrder.NOTIF_PARTS.filter { type != "direct" || it != "title" }
    private fun default() = if (mode == "msg") ReadOrder.messageDefault else ReadOrder.notifDefault(type)
    private fun order(): ReadOrder {
        val o = ReadOrder.decode(m.setting(orderKey, ""), if (mode == "msg") ReadOrder.MESSAGE_PARTS else ReadOrder.NOTIF_PARTS, default())
        return ReadOrder(o.parts.filter { it.first in all })
    }
    private fun style() = TimeStyle.decode(m.setting(styleKey, ""))

    private fun partLabel(p: String) = getString(when (p) {
        "name" -> R.string.part_name; "title" -> R.string.part_title; "text" -> R.string.part_text
        "date" -> R.string.part_date; "time" -> R.string.part_time; else -> R.string.part_read
    })

    private fun build() {
        body.removeAllViews()
        if (mode == "notif") {
            val g = RadioGroup(this)
            for (t in listOf("direct", "group", "channel")) g.addView(StateRadio(this).apply {
                text = SoundTypes.label(this@LookActivity, t); textSize = 17f; setTextColor(p.text); minHeight = ui.dp(48); id = View.generateViewId()
                isChecked = t == type
                setOnClickListener { type = t; build() }
            })
            body.addView(g)
        }
        val o = order()
        val list = ui.vertical()
        var focusView: View? = null
        for ((i, part) in o.parts.withIndex()) {
            val row = ui.horizontal().apply { minimumHeight = ui.dp(52) }
            val cb = StateCheck(this).apply {
                text = partLabel(part.first); textSize = 17f; setTextColor(p.text); isChecked = part.second; minHeight = ui.dp(52)
                setOnCheckedChangeListener { _, v -> m.setSetting(orderKey, order().toggle(part.first, v).encode()) }
                accessibilityActions(listOfNotNull(
                    if (i > 0) getString(R.string.move_up) to { move(part.first, -1) } else null,
                    if (i < o.parts.size - 1) getString(R.string.move_down) to { move(part.first, 1) } else null))
            }
            if (part.first == focusPart) focusView = cb
            row.addView(cb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // Кнопки для зрячих. Для диктора ті самі дії є в меню дій рядка.
            row.addView(ui.icon(R.drawable.ic_arrow_up, getString(R.string.move_up)) { move(part.first, -1) }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isEnabled = i > 0; alpha = if (i > 0) 1f else 0.3f })
            row.addView(ui.icon(R.drawable.ic_arrow_down, getString(R.string.move_down)) { move(part.first, 1) }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isEnabled = i < o.parts.size - 1; alpha = if (i < o.parts.size - 1) 1f else 0.3f })
            list.addView(row)
        }
        body.addView(list)
        body.addView(ui.space(8))
        val s = style()
        body.addView(ui.check(getString(R.string.style_date_words), s.dateWords) { m.setSetting(styleKey, style().copy(dateWords = it).encode()) })
        body.addView(ui.check(getString(R.string.style_relative), s.relative) { m.setSetting(styleKey, style().copy(relative = it).encode()) })
        if (mode == "notif") body.addView(ui.check(getString(R.string.style_from), s.fromWord) { m.setSetting(styleKey, style().copy(fromWord = it).encode()) })
        body.addView(ui.space(8))
        body.addView(ui.button(getString(R.string.example)) {
            val text = example()
            announceText(text)
            info(getString(R.string.example), text)
        })
        if (mode == "notif") { body.addView(ui.space(8)); body.addView(ui.text(getString(R.string.lock_hides), 15, p.text2)) }
        focusView?.let { v -> v.post { v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) } }
    }

    private fun move(part: String, delta: Int) {
        m.setSetting(orderKey, order().move(part, delta).encode())
        focusPart = part
        build()
        announceText(getString(if (delta < 0) R.string.moved_up else R.string.moved_down))
    }

    private fun example(): String {
        val now = System.currentTimeMillis()
        val values = mapOf("name" to getString(R.string.example_name), "text" to getString(R.string.example_text),
            "title" to (if (mode == "notif" && type != "direct") getString(R.string.example_group) else ""), "read" to getString(R.string.st_read))
        return Phrase.compose(order(), style(), values, now - 5 * 60_000L, now)
    }
}

/** Стан для диктора (Android 11+) без падіння на старих версіях. */
fun View.stateDescriptionCompat(text: String) { if (Build.VERSION.SDK_INT >= 30) stateDescription = text }

/** Сказати через диктор, не переводячи фокус. */
fun View.announceText(text: String) { announceForAccessibility(text) }
fun BaseActivity.announceText(text: String) { window.decorView.announceForAccessibility(text) }

/** Звуки в чаті: перемикач для кожного і спільна гучність повзунком (А5). */
class ChatSoundsActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = screen(getString(R.string.chat_snd_title)) {}
        // Зб. 10, 13Г: перемикач для кожного звуку і біля нього «Прослухати».
        for (k in ChatSounds.KINDS) {
            val row = ui.horizontal()
            row.addView(ui.check(ChatSounds.label(this, k), ChatSounds.enabled(this, k)) { v -> m.setSetting("cs_$k", v) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ui.flatButton(getString(R.string.listen)) { ChatSounds.preview(this, k) }.apply { contentDescription = getString(R.string.listen_to, ChatSounds.label(this@ChatSoundsActivity, k)) })
            body.addView(row)
            // 11.6: кнопка з назвою вибраного звуку — відкриває список із п'яти.
            lateinit var pick: android.widget.Button
            pick = ui.flatButton(getString(R.string.chat_snd_pick, ChatSounds.soundName(this, k, ChatSounds.choice(this, k)))) { pickSound(k) { pick.text = getString(R.string.chat_snd_pick, ChatSounds.soundName(this, k, ChatSounds.choice(this, k))); describe(pick, k) } }
            describe(pick, k)
            body.addView(pick)
        }
        body.addView(ui.space(8))
        body.addView(ui.slider(getString(R.string.chat_snd_volume), 100, ChatSounds.volume(this), { "$it %" }) { v ->
            m.setSetting("cs_volume", v.toString())
        })
        body.addView(ui.slider(getString(R.string.chat_snd_typing_volume), 100, ChatSounds.typingVolume(this), { "$it %" }) { v ->
            m.setSetting("cs_typing_volume", v.toString())
        })
    }

    private fun describe(b: android.view.View, k: String) {
        b.contentDescription = getString(R.string.chat_snd_pick_for, ChatSounds.label(this, k), ChatSounds.soundName(this, k, ChatSounds.choice(this, k)))
    }

    /** Список із п'яти звуків: вибраний одразу грає, диктор каже «вибрано». Вибір зберігається для цього акаунта. */
    private fun pickSound(k: String, done: () -> Unit) {
        val names = (1..ChatSounds.CHOICES).map { ChatSounds.soundName(this, k, it) }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle(ChatSounds.label(this, k))
            .setSingleChoiceItems(names, ChatSounds.choice(this, k) - 1) { _, which ->
                ChatSounds.setChoice(this, k, which + 1)
                ChatSounds.preview(this, k, which + 1)
                say(getString(R.string.selected))
                done()
            }
            .setPositiveButton(R.string.ok, null).show()
    }
}
