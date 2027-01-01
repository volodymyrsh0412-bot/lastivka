package ua.lastivka.app

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File

/** Що вміє грати плеєр: голосові, аудіофайли і звук відео. */
object MediaKind {
    fun isAudio(m: Message) = m.kind == MsgKind.FILE && (m.media?.mime ?: "").startsWith("audio/")
    fun isVideo(m: Message) = m.kind == MsgKind.VIDEO || (m.kind == MsgKind.FILE && (m.media?.mime ?: "").startsWith("video/"))
    fun isPlayable(m: Message) = !m.deleted && (m.kind == MsgKind.VOICE || isAudio(m))
}

/**
 * Плеєр голосових і аудіо (розділ 1). Звук іде як медіа (гучність — звичайними кнопками), біля вуха —
 * у розмовний динамік. Черга — голосові й аудіо з чату: «Попереднє», «Наступне», підряд за налаштуванням.
 * Грає поза чатом і з погашеним екраном (служба PlayerService з кнопками в сповіщенні й навушниках).
 * На дзвінку (втрата звукового фокуса) стає на паузу. Місце в довгих записах запам'ятовується.
 */
object VoicePlayer : SensorEventListener {
    data class Item(val chatId: String, val msgId: String, val title: String, val music: Boolean)

    private var player: MediaPlayer? = null
    var currentId: String? = null
        private set
    var current: Item? = null
        private set
    /** 11.5: що показує плеєр угорі. Лишається й після кінця запису, доки людина сама не закриє (close). */
    var shown: Item? = null
        private set
    private var queue: List<Item> = emptyList()
    private var onDone: (() -> Unit)? = null
    private var sensorOn = false
    private var near = false
    private var ctxRef: Context? = null
    private var lastFile: File? = null
    private var focus: AudioFocusRequest? = null
    private var forcedEarpiece = false
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    var lastError: String? = null

    val playing: Boolean get() = player?.isPlaying == true
    val active: Boolean get() = player != null && currentId != "preview"
    val position: Int get() = try { player?.currentPosition ?: 0 } catch (e: Exception) { 0 }
    val duration: Int get() = try { player?.duration ?: 0 } catch (e: Exception) { 0 }

    fun addListener(l: () -> Unit) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { main.post { for (l in listeners.toList()) l() } }

    fun speedPercent(ctx: Context): Int = 50 + ctx.app.messenger.setting("voice_speed", "10").toInt() * 5

    /** Швидкість у відсотках (50–200) одразу й у налаштуваннях (той самий повзунок, що в «Голосових»). */
    fun setSpeed(ctx: Context, percent: Int) {
        val p = percent.coerceIn(50, 200)
        ctx.app.messenger.setSetting("voice_speed", ((p - 50) / 5).toString())
        try { player?.let { val was = it.isPlaying; it.playbackParams = it.playbackParams.setSpeed(p / 100f); if (!was) it.pause() } } catch (e: Exception) { }
        changed()
    }

    /** Крок «Швидкість»: 1 → 1,5 → 2 → 1. */
    fun nextSpeed(ctx: Context): Int {
        val now = speedPercent(ctx)
        val next = when { now < 150 -> 150; now < 200 -> 200; else -> 100 }
        setSpeed(ctx, next); return next
    }

    /** Старий виклик: один файл (наприклад, «Прослухати» перед надсиланням). false — не вдалося відтворити. */
    fun play(ctx: Context, id: String, f: File, done: () -> Unit, forceEarpiece: Boolean = false): Boolean =
        playFile(ctx, Item("", id, "", false), f, done, forceEarpiece)

    private fun playFile(ctx: Context, item: Item, f: File, done: () -> Unit, forceEarpiece: Boolean = false, seekTo: Int = -1): Boolean {
        stop(keepService = true)
        ctxRef = ctx.applicationContext
        val m = ctx.app.messenger
        val speed = speedPercent(ctx) / 100f
        val vol = m.setting("voice_volume", "20").toInt() / 20f
        forcedEarpiece = forceEarpiece
        val voice = !item.music
        val earpiece = forceEarpiece || (voice && m.settingBool("voice_earpiece", true) && near)
        val mp = MediaPlayer()
        mp.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(if (voice) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC).build())
        try {
            mp.setDataSource(f.absolutePath)
            mp.prepare()
        } catch (e: Exception) {
            mp.release(); lastError = e.javaClass.simpleName
            if (item.msgId != "preview") { current = null; currentId = null; stopService(); changed() }
            return false
        }
        try { mp.setWakeMode(ctx.applicationContext, PowerManager.PARTIAL_WAKE_LOCK) } catch (e: Exception) { }
        mp.setVolume(vol, vol)
        try { mp.playbackParams = mp.playbackParams.setSpeed(speed) } catch (e: Exception) { }
        val saved = if (seekTo >= 0) seekTo else savedPosition(ctx, item.msgId, mp.duration)
        if (saved > 0) try { mp.seekTo(saved) } catch (e: Exception) { }
        mp.setOnCompletionListener { finished(ctx, item) }
        requestFocus(ctx)
        mp.start()
        player = mp; currentId = item.msgId; current = item; onDone = done; lastFile = f
        if (item.msgId != "preview") shown = item
        if (voice && (forceEarpiece || m.settingBool("voice_earpiece", true))) startSensor(ctx)
        if (item.msgId != "preview") PlayerService.update(ctx)
        changed()
        return true
    }

    private fun finished(ctx: Context, item: Item) {
        savePosition(ctx, item.msgId, 0, 0)
        val done = onDone
        val idx = queue.indexOfFirst { it.msgId == item.msgId }
        val m = ctx.app.messenger
        // 11.6: видалені в обох у черзі пропускаємо.
        val next = if (idx >= 0) queue.drop(idx + 1).firstOrNull { q -> m.store.message(q.chatId, q.msgId)?.deleted == false } else null
        val autoplay = next != null && if (next.music) m.settingBool("music_autoplay", true) else m.settingBool("voice_autoplay", true)
        stop(keepService = autoplay)
        done?.invoke()
        if (autoplay) startItem(ctx, next!!)
        else stopService()
    }

    /** Почати чергу з повідомлення msg: у черзі голосові й аудіо цього чату по порядку. */
    fun startFrom(ctx: Context, chatMessages: List<Message>, msg: Message, forceEarpiece: Boolean = false) {
        val m = ctx.app.messenger
        queue = chatMessages.filter { MediaKind.isPlayable(it) }.map { Item(it.chatId, it.msgId, titleFor(ctx, it), MediaKind.isAudio(it)) }
        val item = queue.firstOrNull { it.msgId == msg.msgId } ?: Item(msg.chatId, msg.msgId, titleFor(ctx, msg), MediaKind.isAudio(msg))
        startItem(ctx, item, forceEarpiece)
        @Suppress("UNUSED_VARIABLE") val unused = m
    }

    /** 11.6: повідомлення видалили в обох — якщо воно грає, зупинити; з черги прибрати. */
    fun onDeleted(chatId: String, msgId: String) {
        if (queue.none { it.msgId == msgId } && currentId != msgId && shown?.msgId != msgId) return
        queue = queue.filter { it.msgId != msgId }
        if (currentId == msgId) { stop(); stopService() }
        if (shown?.msgId == msgId) shown = null
        changed()
    }

    /** Нове голосове прийшло, поки грає черга цього чату: воно теж заграє по черзі. */
    fun append(ctx: Context, msg: Message) {
        if (!MediaKind.isPlayable(msg) || queue.isEmpty() || queue.first().chatId != msg.chatId || queue.any { it.msgId == msg.msgId }) return
        queue = queue + Item(msg.chatId, msg.msgId, titleFor(ctx, msg), MediaKind.isAudio(msg))
        changed()
    }

    fun titleFor(ctx: Context, msg: Message): String {
        val m = ctx.app.messenger
        return if (MediaKind.isAudio(msg)) msg.media?.name?.ifEmpty { null } ?: m.previewText(msg)
        else ctx.getString(R.string.player_voice_from, if (msg.outgoing) ctx.getString(R.string.you) else m.nameOf(msg.sender))
    }

    private fun startItem(ctx: Context, item: Item, forceEarpiece: Boolean = false) {
        val app = ctx.app
        val msg = app.messenger.store.message(item.chatId, item.msgId)
        if (msg == null || msg.deleted) { if (shown?.msgId == item.msgId) shown = null; changed(); return }
        ctxRef = ctx.applicationContext
        current = item; currentId = item.msgId; shown = item; changed()
        app.pool.execute {
            val f = try { app.messenger.downloadMedia(msg) } catch (e: Exception) { null }
            main.post {
                if (currentId != item.msgId) return@post // людина вже вибрала інше
                if (f == null) { lastError = "download"; current = null; currentId = null; stopService(); changed(); return@post }
                try { app.messenger.markHeard(msg) } catch (e: Exception) { }
                playFile(ctx, item, f, {}, forceEarpiece)
            }
        }
    }

    private fun at(): Int { val id = (if (currentId == "preview") null else currentId) ?: shown?.msgId; return queue.indexOfFirst { it.msgId == id } }
    fun next(ctx: Context) { val i = at(); if (i >= 0 && i + 1 < queue.size) startItem(ctx, queue[i + 1]) }
    fun prev(ctx: Context) {
        // Як у плеєрах: якщо вже грає понад 3 секунди — на початок, інакше попереднє.
        if (position > 3000) { seekTo(0); return }
        val i = at(); if (i > 0) startItem(ctx, queue[i - 1]) else if (player != null) seekTo(0) else shown?.let { startItem(ctx, it) }
    }
    fun hasNext() = at().let { it >= 0 && it + 1 < queue.size }
    fun hasPrev() = at() > 0

    fun seekBy(ms: Int) { val p = player ?: return; seekTo((p.currentPosition + ms).coerceIn(0, maxOf(0, p.duration - 200))) }
    fun seekTo(ms: Int) { try { player?.seekTo(ms) } catch (e: Exception) { }; changed() }

    fun stop(keepService: Boolean = false) {
        val ctx = ctxRef
        player?.let { p ->
            if (ctx != null && currentId != null && currentId != "preview") try { savePosition(ctx, currentId!!, p.currentPosition, p.duration) } catch (e: Exception) { }
            try { p.stop() } catch (e: Exception) { }; p.release()
        }
        player = null
        if (!keepService) { currentId = null; current = null; stopService() }
        abandonFocus()
        stopSensor()
        changed()
    }

    /** «Закрити»: зупинити і сховати смужку плеєра. */
    fun close() { queue = emptyList(); shown = null; stop() }

    /** «Тільки звук» відео: грає як аудіо, з назвою і в плеєрі. */
    fun playSoundOf(ctx: Context, msg: Message, f: File, pos: Int) { playFile(ctx, Item(msg.chatId, msg.msgId, msg.media?.name?.ifEmpty { null } ?: ctx.app.messenger.previewText(msg), true), f, {}, seekTo = pos) }

    // Зб. 10, 12А: коли нічого не грає, службу не чіпаємо (інакше Android кладе програму).
    fun pause() { val p = player ?: return; if (p.isPlaying) { p.pause(); ctxRef?.let { c -> savePosition(c, currentId ?: "", p.currentPosition, p.duration) } }; if (current != null) ctxRef?.let { PlayerService.update(it) }; changed() }
    fun resume() { val p = player ?: return; if (!p.isPlaying) { ctxRef?.let { c -> requestFocus(c) }; p.start() }; if (current != null) ctxRef?.let { PlayerService.update(it) }; changed() }

    fun pauseOrResume(): Boolean {
        val p = player
        if (p == null || currentId == "preview") {
            // Запис уже дограв або плеєр зупинили: грає знову те, що в плеєрі.
            val s = shown ?: return false; val c = ctxRef ?: return false
            startItem(c, s); return true
        }
        if (p.isPlaying) pause() else resume()
        return p.isPlaying
    }

    // ---------- місце в довгих записах

    private fun savedPosition(ctx: Context, id: String, dur: Int): Int {
        if (dur < 3 * 60_000) return 0
        val p = ctx.app.messenger.setting("pos_$id", "0").toIntOrNull() ?: 0
        return if (p in 1 until dur - 5000) p else 0
    }

    private fun savePosition(ctx: Context, id: String, pos: Int, dur: Int) {
        if (id.isEmpty() || id == "preview") return
        val m = ctx.app.messenger
        if (dur >= 3 * 60_000 && pos in 5000 until dur - 5000) m.setSetting("pos_$id", pos.toString())
        else if (m.setting("pos_$id", "").isNotEmpty()) m.setSetting("pos_$id", "0")
    }

    // ---------- звуковий фокус: дзвінок або інша програма — пауза

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> main.post { pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.setVolume(0.3f, 0.3f)
            AudioManager.AUDIOFOCUS_GAIN -> ctxRef?.let { c -> val v = c.app.messenger.setting("voice_volume", "20").toInt() / 20f; player?.setVolume(v, v) }
        }
    }

    private fun requestFocus(ctx: Context) {
        if (focus != null) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener(focusListener, main).build()
        am.requestAudioFocus(f); focus = f
    }

    private fun abandonFocus() {
        val f = focus ?: return
        ctxRef?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f)
        focus = null
    }

    // ---------- біля вуха

    private var screenLock: PowerManager.WakeLock? = null

    private fun startSensor(ctx: Context) {
        if (sensorOn) return
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return
        val s = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL)
        sensorOn = true
    }

    private fun stopSensor() {
        if (!sensorOn) return
        ctxRef?.getSystemService(SensorManager::class.java)?.unregisterListener(this)
        sensorOn = false
        screenOff(false)
    }

    /** Біля вуха екран гасне, щоб щокою нічого не натиснути. */
    private fun screenOff(on: Boolean) {
        val ctx = ctxRef ?: return
        try {
            if (on) {
                if (screenLock == null) {
                    val pm = ctx.getSystemService(PowerManager::class.java) ?: return
                    if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
                    screenLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "lastivka:ear")
                }
                if (screenLock?.isHeld == false) screenLock?.acquire(30 * 60_000L)
            } else { screenLock?.let { if (it.isHeld) it.release() } }
        } catch (e: Exception) { }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val nowNear = e.values[0] < (e.sensor.maximumRange.coerceAtMost(5f))
        if (nowNear != near) {
            near = nowNear
            screenOff(near)
            // Біля вуха: перемкнути звук на розмовний динамік з того ж місця.
            val p = player ?: return
            val pos = p.currentPosition
            val item = current ?: return
            val f = lastFile ?: return
            val done = onDone ?: {}
            val ctx = ctxRef ?: return
            playFile(ctx, item, f, done, forcedEarpiece, seekTo = pos)
        }
    }

    override fun onAccuracyChanged(s: Sensor, a: Int) {}

    private fun stopService() { ctxRef?.let { PlayerService.stop(it) } }
}

/**
 * Служба плеєра: грає з погашеним екраном і поза чатом. Кнопки в сповіщенні, на замкненому екрані
 * й у навушниках (MediaSession). Диктор Ніка може керувати тими самими командами.
 */
class PlayerService : Service() {
    private var session: MediaSession? = null
    private val listener: () -> Unit = { refresh() }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "lastivka").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { VoicePlayer.resume() }
                override fun onPause() { VoicePlayer.pause() }
                override fun onSkipToNext() { VoicePlayer.next(this@PlayerService) }
                override fun onSkipToPrevious() { VoicePlayer.prev(this@PlayerService) }
                override fun onFastForward() { VoicePlayer.seekBy(10_000) }
                override fun onRewind() { VoicePlayer.seekBy(-10_000) }
                override fun onStop() { VoicePlayer.close() }
                override fun onSeekTo(pos: Long) { VoicePlayer.seekTo(pos.toInt()) }
            })
            isActive = true
        }
        VoicePlayer.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            A_TOGGLE -> VoicePlayer.pauseOrResume()
            A_NEXT -> VoicePlayer.next(this)
            A_PREV -> VoicePlayer.prev(this)
            A_CLOSE -> { VoicePlayer.close(); return START_NOT_STICKY }
        }
        refresh()
        return START_NOT_STICKY
    }

    private fun refresh() {
        val item = VoicePlayer.current
        val stopAsked = Fg.takeStop(PlayerService::class.java)
        if (item == null || stopAsked) {
            // Після startForegroundService() спершу startForeground(), а вже потім зупинка (зб. 10, 12А).
            Fg.placeholder(this, ID, Notifier.CH_PLAYER, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            stopForeground(true); stopSelf(); return
        }
        val playing = VoicePlayer.playing
        val s = session ?: return
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, VoicePlayer.position.toLong(), VoicePlayer.speedPercent(this) / 100f).build())
        s.setMetadata(android.media.MediaMetadata.Builder().putString(android.media.MediaMetadata.METADATA_KEY_TITLE, item.title)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, VoicePlayer.duration.toLong()).build())
        fun act(icon: Int, label: Int, action: String) = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), getString(label),
            PendingIntent.getService(this, action.hashCode(), Intent(this, PlayerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val open = PendingIntent.getActivity(this, 11, Intent(this, ChatActivity::class.java).putExtra("chat", item.chatId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, Notifier.CH_PLAYER).setSmallIcon(R.drawable.ic_notify).setContentTitle(item.title)
            .setContentText(getString(if (playing) R.string.playing else R.string.player_paused)).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(playing).setShowWhen(false)
            .addAction(act(R.drawable.ic_skip_previous, R.string.player_prev, A_PREV))
            .addAction(act(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (playing) R.string.pause else R.string.play, A_TOGGLE))
            .addAction(act(R.drawable.ic_skip_next, R.string.player_next, A_NEXT))
            .addAction(act(R.drawable.ic_close, R.string.player_close, A_CLOSE))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .setDeleteIntent(PendingIntent.getService(this, 99, Intent(this, PlayerService::class.java).setAction(A_CLOSE), PendingIntent.FLAG_IMMUTABLE))
            .build()
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
        } catch (e: Exception) { /* Android не дозволив — грає, поки програма відкрита */ }
    }

    override fun onDestroy() {
        Fg.destroyed(PlayerService::class.java)
        VoicePlayer.removeListener(listener)
        session?.release(); session = null
        super.onDestroy()
    }

    companion object {
        const val ID = 7
        const val A_TOGGLE = "ua.lastivka.player.TOGGLE"
        const val A_NEXT = "ua.lastivka.player.NEXT"
        const val A_PREV = "ua.lastivka.player.PREV"
        const val A_CLOSE = "ua.lastivka.player.CLOSE"
        fun update(ctx: Context) {
            try {
                val i = Intent(ctx, PlayerService::class.java)
                if (VoicePlayer.current == null) { if (Fg.running(PlayerService::class.java)) stop(ctx); return }
                Fg.start(ctx, PlayerService::class.java, i)
            } catch (e: Exception) { }
        }
        fun stop(ctx: Context) { Fg.stop(ctx, PlayerService::class.java) }
    }
}
