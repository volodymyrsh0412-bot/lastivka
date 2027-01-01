package ua.lastivka.app

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import ua.lastivka.core.Event

/**
 * Дзвінки (розділ 2): голос і відео один на один через WebRTC.
 * Опис з'єднання (SDP) іде зашифрованим повідомленням, тож відбиток ключа DTLS у ньому перевірено
 * тим самим шифруванням, що й чат: голос і відео шифруються з кінця в кінець, сервер їх не бачить.
 */
object Calls {
    enum class State { IDLE, PREPARING, RINGING_OUT, RINGING_IN, CONNECTING, CONNECTED, ENDED }

    /**
     * Зб. 11, пункт 8: одна розмова — одна «лінія». Ліній не більше двох: поточна ([cur]) і друга ([other]) —
     * на утриманні або вхідна, поки триває розмова. Третьому — «зайнято».
     */
    class Leg(val peer: String, val video: Boolean, val outgoing: Boolean, val m: ua.lastivka.core.Messenger) {
        @Volatile var state = State.PREPARING
        var callId = ""
        var pc: PeerConnection? = null
        var audioSource: AudioSource? = null
        var audioTrack: AudioTrack? = null
        var remoteAudio: AudioTrack? = null
        var remoteVideo: VideoTrack? = null
        var remoteSdp = ""
        var connectedAt = 0L
        /** 0 — з'єдную, 1 — у співрозмовника дзвонить, 2 — знака немає, 3 — співрозмовник зараз розмовляє. */
        var ringStage = 0
        /** Я поставив цю розмову на утримання. */
        var held = false
        /** Мене поставили на утримання. */
        var remoteHeld = false
        var turn = false; var turnProvider = ""; var turnReason = ""
        @Volatile var relayBytes = 0L
        var lowered = false
        var endTone = ""
        var gatherDone: ((String) -> Unit)? = null
        @Volatile var alive = true
        val timeoutOut = Runnable { if (state == State.RINGING_OUT) finish(this, "timeout", app.getString(R.string.call_no_answer)) }
        val timeoutIn = Runnable {
            if (state == State.RINGING_IN) { CallNotifier.missed(app, nameOf(this)); finish(this, "timeout", "") }
        }
        val noRingSign = Runnable { if (state == State.RINGING_OUT && ringStage == 0) { ringStage = 2; changed() } }
        val connectTimeout = Runnable { if (state == State.CONNECTING) finish(this, "failed", failText(this)) }
        val disconnectTimeout = Runnable { if (state == State.CONNECTED && pc?.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) finish(this, "failed", failText(this)) }
        val holdBeep = object : Runnable { override fun run() { if (alive && remoteHeld && cur === this@Leg) Tones.holdBeep(); if (alive && remoteHeld) main.postDelayed(this, 20_000) } }
        val statsTick = object : Runnable { override fun run() { pollStats(this@Leg); if (alive && state == State.CONNECTED) main.postDelayed(this, 10_000) } }
    }

    @Volatile var cur: Leg? = null; private set
    @Volatile var other: Leg? = null; private set
    /** Стан, коли ліній немає: IDLE або ENDED (екран ще показує «Завершено»). */
    @Volatile private var idle = State.IDLE

    val state: State get() = cur?.state ?: idle
    val peer: String get() = cur?.peer ?: lastPeer
    val callId: String get() = cur?.callId ?: ""
    val video: Boolean get() = cur?.video ?: lastVideo
    val outgoing: Boolean get() = cur?.outgoing ?: false
    val connectedAt: Long get() = cur?.connectedAt ?: 0L
    val ringStage: Int get() = cur?.ringStage ?: 0
    val turn: Boolean get() = cur?.turn ?: false
    val held: Boolean get() = cur?.held ?: false
    val remoteHeld: Boolean get() = cur?.remoteHeld ?: false
    var remoteVideo: VideoTrack? = null; private set
    private var lastPeer = ""
    private var lastVideo = false

    var muted = false; private set
    var cameraOn = true; private set
    var frontCamera = true; private set
    /** Чому дзвінок закінчився (текст для людини), порожньо — звичайне завершення. */
    var endText = ""; private set
    /** 11.7: кому запропонувати голосовий дзвінок замість відео, яке не з'єдналося (порожньо — нікому). */
    var voiceInstead = ""
    /** Людина сама вибрала, куди йде звук: тоді програма більше нічого не перемикає. */
    var manualRoute = false; private set

    val active get() = cur != null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { for (l in listeners.toList()) l() }

    private lateinit var app: LastivkaApp
    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var capturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var cameraLeg: Leg? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var ring: android.media.Ringtone? = null
    private var proximityLock: PowerManager.WakeLock? = null

    fun eglContext(): EglBase.Context? = egl?.eglBaseContext

    private val msgr: ua.lastivka.core.Messenger get() = cur?.m ?: app.messenger

    fun init(a: LastivkaApp, m: ua.lastivka.core.Messenger) {
        app = a
        m.addListener { e ->
            when (e) {
                is Event.CallOffer -> main.post { onOffer(e, m) }
                is Event.CallAnswer -> main.post { legOf(m, e.callId)?.let { onAnswer(it, e) } }
                is Event.CallEnded -> main.post { legOf(m, e.callId)?.let { onRemoteEnd(it, e) } }
                is Event.CallRinging -> main.post { legOf(m, e.callId)?.let { onPeerRinging(it, 1) } }
                is Event.CallWaiting -> main.post { legOf(m, e.callId)?.let { onPeerRinging(it, 3) } }
                is Event.CallHold -> main.post { legOf(m, e.callId)?.let { onRemoteHold(it, e.on) } }
                else -> {}
            }
        }
    }

    private fun legOf(m: ua.lastivka.core.Messenger, id: String): Leg? = listOfNotNull(cur, other).firstOrNull { it.m === m && it.callId == id && id.isNotEmpty() }

    /** Зб. 11: модуль звуку WebRTC (AudioTrack і AudioRecord усередині). Звільняється, коли ліній не лишилося. */
    private var adm: JavaAudioDeviceModule? = null
    private val rtcLock = Any()
    private var rtcInit = false

    /** 12: одна фабрика WebRTC на дзвінки й кімнату «Вітальні». */
    fun sharedFactory(ctx: Context): PeerConnectionFactory = synchronized(rtcLock) { if (!::app.isInitialized) app = ctx.applicationContext as LastivkaApp; ensureFactory(ctx) }

    private fun ensureFactory(ctx: Context): PeerConnectionFactory {
        factory?.let { return it }
        if (!rtcInit) { PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions()); rtcInit = true }
        try { egl?.release() } catch (ex: Exception) { }
        val e = EglBase.create()
        egl = e
        val a = JavaAudioDeviceModule.builder(ctx.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true)
            // 12: «Мікрофон від голосу» в кімнаті — рівень звуку з мікрофона (лише число гучності, нікуди не йде).
            .setSamplesReadyCallback { s -> RoomVoice.onSamples(s.data) }
            .createAudioDeviceModule()
        adm = a
        return PeerConnectionFactory.builder().setAudioDeviceModule(a)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(e.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(e.eglBaseContext))
            .createPeerConnectionFactory().also { factory = it }
    }

    /** Чи йде зараз звичайна телефонна розмова: тоді наш дзвінок не дзвонить, а відповідає «зайнято». */
    fun phoneBusy(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        return am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE
    }

    // ------------------------------------------------------------ вихідний

    fun start(ctx: Context, to: String, withVideo: Boolean) {
        if (active) return
        resetUi()
        val leg = Leg(to, withVideo, true, app.messenger)
        cur = leg; lastPeer = to; lastVideo = withVideo; cameraOn = withVideo
        fun still() = leg.alive && leg.state == State.PREPARING
        changed(); started(ctx)
        app.bg {
            try {
                if (!still()) return@bg
                createPc(ctx, leg)
                if (!still()) return@bg
                leg.pc!!.createOffer(sdpCreate(leg) { offer ->
                    if (!still()) return@sdpCreate
                    leg.pc?.setLocalDescription(sdpSet(leg) { gatherThen(leg) { local ->
                        app.bg {
                            try {
                                // Перевірка перед startCall: завершили під час підготовки — нікому не дзвонимо.
                                if (!still()) return@bg
                                val id = leg.m.startCall(to, local, withVideo)
                                // І після: якщо завершили, поки запит ішов, — одразу кладемо слухавку в того, кому дзвонили.
                                if (!still()) { leg.m.endCall(to, id, "cancelled"); return@bg }
                                leg.callId = id
                                leg.state = State.RINGING_OUT; changed()
                                main.postDelayed(leg.timeoutOut, 45_000)
                                // Знака «дзвоню» немає 8 секунд — кажемо чесно, що телефон співрозмовника поки не відповідає.
                                main.postDelayed(leg.noRingSign, 8_000)
                            } catch (ex: Exception) { fail(leg, app.getString(R.string.call_failed_send)) }
                        }
                    } }, offer)
                }, MediaConstraints())
            } catch (ex: Throwable) { fail(leg, app.getString(R.string.call_failed_start)) }
        }
    }

    private fun onPeerRinging(leg: Leg, stage: Int) {
        if (leg.state != State.RINGING_OUT || leg.ringStage == stage) return
        main.removeCallbacks(leg.noRingSign)
        val first = leg.ringStage == 0 || leg.ringStage == 2
        leg.ringStage = stage; changed()
        if (first && leg === cur) Tones.ringback()
    }

    private fun onAnswer(leg: Leg, e: Event.CallAnswer) {
        if (leg.state != State.RINGING_OUT) return
        main.removeCallbacks(leg.timeoutOut); main.removeCallbacks(leg.noRingSign)
        Tones.stop()
        leg.state = State.CONNECTING; changed()
        leg.pc?.setRemoteDescription(sdpSet(leg) {}, SessionDescription(SessionDescription.Type.ANSWER, e.sdp))
        main.postDelayed(leg.connectTimeout, if (leg.video) 18_000 else 25_000)
    }

    // ------------------------------------------------------------ вхідний

    internal fun onOffer(e: Event.CallOffer, m: ua.lastivka.core.Messenger) {
        val c = cur
        if (c == null) {
            if (phoneBusy(app)) { app.bg { m.endCall(e.peer, e.callId, "busy") }; return }
            resetUi()
            val leg = Leg(e.peer, e.video, false, m).apply { callId = e.callId; remoteSdp = e.sdp; state = State.RINGING_IN }
            cur = leg; lastPeer = e.peer; lastVideo = e.video; cameraOn = e.video
            changed()
            // Телефон спить з вимкненим екраном — тримаємо процесор, поки дзвонить, щоб мелодія і таймер спрацювали.
            try { app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lastivka:ring")?.acquire(55_000) } catch (x: Exception) { }
            main.postDelayed(leg.timeoutIn, 50_000)
            val quiet = Notifier(app).quietNow(m)
            CallNotifier.incoming(app, quiet)
            if (app.inForeground) try { app.startActivity(Intent(app, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (x: Exception) { }
            startSession()
            if (!quiet) startRinging()
            app.bg { try { m.callRinging(e.peer, e.callId) } catch (x: Exception) { } }
            return
        }
        // Зб. 11, пункт 8: другий виклик під час розмови (якщо людина не вимкнула; третій — «зайнято»).
        val allowSecond = other == null && c.state != State.RINGING_IN && (c.state == State.CONNECTED || c.state == State.CONNECTING) &&
            app.messenger.settingBool("call_waiting", true) && !phoneBusy(app)
        if (!allowSecond) { app.bg { m.endCall(e.peer, e.callId, "busy") }; return }
        val leg = Leg(e.peer, e.video, false, m).apply { callId = e.callId; remoteSdp = e.sdp; state = State.RINGING_IN }
        other = leg
        main.postDelayed(leg.timeoutIn, 50_000)
        val quiet = Notifier(app).quietNow(m)
        // Тихий короткий сигнал (лише в нас) і один раз «Дзвонить Петро»; без мелодії і без екрана поверх розмови.
        if (!quiet) { Tones.waiting(); announce(secondText(leg)) }
        CallNotifier.second(app, leg, quiet)
        app.bg { try { m.callWaiting(e.peer, e.callId) } catch (x: Exception) { } }
        changed()
    }

    /** «Дзвонить Петро», і на який акаунт, якщо їх кілька. */
    fun secondText(leg: Leg): String {
        val t = app.getString(R.string.call_second_ringing, nameOf(leg))
        val acc = accountOf(leg)
        return if (acc.isEmpty()) t else t + ", " + app.getString(R.string.notif_for_account, acc)
    }

    fun accept(ctx: Context) {
        val leg = cur ?: return
        if (leg.state != State.RINGING_IN) return
        stopRinging(); main.removeCallbacks(leg.timeoutIn); CallNotifier.cancel(app)
        answer(ctx, leg)
        started(ctx)
    }

    /** Лише для перевірок на комп'ютері (Robolectric): лінія «з'єднується» одразу, без WebRTC. */
    internal var testNoMedia = false

    private fun answer(ctx: Context, leg: Leg) {
        leg.state = State.CONNECTING; changed()
        if (testNoMedia) { leg.state = State.CONNECTED; leg.connectedAt = SystemClock.elapsedRealtime(); changed(); return }
        app.bg {
            try {
                if (!leg.alive) return@bg
                createPc(ctx, leg)
                leg.pc!!.setRemoteDescription(sdpSet(leg) {
                    leg.pc?.createAnswer(sdpCreate(leg) { ans ->
                        leg.pc?.setLocalDescription(sdpSet(leg) { gatherThen(leg) { local ->
                            app.bg { try { leg.m.answerCall(leg.peer, leg.callId, local) } catch (ex: Exception) { fail(leg, app.getString(R.string.call_failed_send)) } }
                        } }, ans)
                    }, MediaConstraints())
                }, SessionDescription(SessionDescription.Type.OFFER, leg.remoteSdp))
                main.postDelayed(leg.connectTimeout, if (leg.video) 18_000 else 25_000)
            } catch (ex: Throwable) { fail(leg, app.getString(R.string.call_failed_start)) }
        }
    }

    fun reject() { cur?.takeIf { it.state == State.RINGING_IN }?.let { finish(it, "rejected", "") } }

    /** «Відповісти повідомленням»: коротка відповідь і відхилити дзвінок. */
    fun replyWithMessage(text: String) {
        val leg = cur ?: return
        reject()
        app.bg { leg.m.sendText(leg.peer, text) }
    }

    internal fun onRemoteEnd(leg: Leg, e: Event.CallEnded) {
        if (!leg.alive) return
        if (leg.outgoing && leg.state == State.RINGING_OUT && (e.reason == "busy" || e.reason == "rejected")) leg.endTone = "busy"
        val name = nameOf(leg)
        val text = when (e.reason) {
            "rejected" -> app.getString(R.string.call_rejected_by, name)
            "busy" -> app.getString(R.string.call_busy, name)
            "not_allowed" -> app.getString(R.string.call_not_allowed, name)
            "failed" -> app.getString(if (leg.video && leg.connectedAt == 0L) R.string.call_failed_video else R.string.call_failed_connect)
            else -> if (leg.state == State.RINGING_IN) app.getString(R.string.call_missed_from, name) else ""
        }
        if (leg.state == State.RINGING_IN) CallNotifier.missed(app, name)
        cleanupLeg(leg, text)
    }

    // ------------------------------------------------------------ під час дзвінка

    fun hangUp() {
        val leg = cur ?: return
        finish(leg, if (leg.state == State.CONNECTED || leg.state == State.CONNECTING) "ended" else "cancelled", "")
    }

    fun toggleMute() { muted = !muted; applyTracks(cur); changed() }

    /** Мікрофон, звук і відео лінії: на утриманні (будь-якого боку) все зупинено в обидва боки. */
    private fun applyTracks(leg: Leg?) {
        leg ?: return
        val paused = leg.held || leg.remoteHeld || leg !== cur
        try { leg.audioTrack?.setEnabled(!paused && !muted) } catch (e: Exception) { }
        try { leg.remoteAudio?.setEnabled(!paused) } catch (e: Exception) { }
        if (leg === cameraLeg) try { videoTrack?.setEnabled(!paused && cameraOn) } catch (e: Exception) { }
        try { leg.remoteVideo?.setEnabled(!paused) } catch (e: Exception) { }
    }

    fun toggleCamera() {
        val leg = cur ?: return
        if (!leg.video || cameraLeg !== leg) return
        cameraOn = !cameraOn; applyTracks(leg)
        try { if (cameraOn) capturer?.startCapture(640, 480, 24) else capturer?.stopCapture() } catch (e: Exception) { }
        changed()
    }

    fun flipCamera() { capturer?.switchCamera(null); frontCamera = !frontCamera; changed() }

    // ------------------------------------------------------------ зб. 11, пункт 8: утримання і друга лінія

    private fun setHeld(leg: Leg, on: Boolean) {
        if (leg.held == on) return
        leg.held = on
        applyTracks(leg)
        app.bg { try { leg.m.callHold(leg.peer, leg.callId, on) } catch (e: Exception) { } }
    }

    /** «Утримати» / «Повернутися до розмови» під час звичайної розмови. */
    fun toggleHold() {
        val leg = cur ?: return
        if (leg.state != State.CONNECTED) return
        setHeld(leg, !leg.held); changed()
    }

    /** «Утримати й відповісти»: поточна розмова на утримання, другий виклик — поточний. */
    fun holdAndAnswer(ctx: Context) {
        val c = cur ?: return; val o = other ?: return
        if (o.state != State.RINGING_IN) return
        main.removeCallbacks(o.timeoutIn); CallNotifier.cancelSecond(app)
        setHeld(c, true)
        other = c; cur = o
        applyTracks(c)
        answer(ctx, o)
        changed()
    }

    /** «Завершити й відповісти»: поточну завершити, другий виклик прийняти. */
    fun endAndAnswer(ctx: Context) {
        val c = cur ?: return; val o = other ?: return
        if (o.state != State.RINGING_IN) return
        main.removeCallbacks(o.timeoutIn); CallNotifier.cancelSecond(app)
        // Спершу друга лінія стає поточною, тоді завершення першої не закриє звук і службу.
        other = null; cur = o
        finishQuiet(c, "ended")
        answer(ctx, o)
        changed()
    }

    /** «Відхилити» другий виклик: у того, хто дзвонив, — «відхиляє», у нас — нічого більше. */
    fun rejectSecond() { other?.takeIf { it.state == State.RINGING_IN }?.let { finish(it, "rejected", "") } }

    /** «Перемкнути»: розмова на утриманні стає поточною, поточна — на утримання. */
    fun switchCalls() {
        val c = cur ?: return; val o = other ?: return
        if (o.state != State.CONNECTED || c.state != State.CONNECTED) return
        setHeld(c, true)
        cur = o; other = c
        setHeld(o, false); applyTracks(o); applyTracks(c)
        changed()
    }

    internal fun onRemoteHold(leg: Leg, on: Boolean) {
        if (leg.remoteHeld == on) return
        leg.remoteHeld = on
        applyTracks(leg)
        if (leg === cur) announce(app.getString(if (on) R.string.call_you_held else R.string.call_resumed))
        main.removeCallbacks(leg.holdBeep)
        if (on) main.postDelayed(leg.holdBeep, 15_000)
        changed()
    }

    /** Подвійний дотик двома пальцями і кнопка навушників. */
    fun mediaKey() {
        main.post {
            val o = other; val c = cur
            when {
                o != null && o.state == State.RINGING_IN -> holdAndAnswer(app)
                c != null && c.state == State.RINGING_IN -> {
                    if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && (!c.video || app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)) accept(app)
                    else try { app.startActivity(Intent(app, CallActivity::class.java).putExtra("accept", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
                }
                c != null -> hangUp()
            }
        }
    }

    private fun announce(text: String) {
        try {
            val am = app.getSystemService(AccessibilityManager::class.java)
            if (am?.isEnabled != true) return
            val ev = android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT)
            ev.text.add(text); ev.packageName = app.packageName; ev.className = javaClass.name
            am.sendAccessibilityEvent(ev)
        } catch (e: Exception) { }
    }

    fun name(): String = cur?.let { nameOf(it) } ?: try { app.messenger.chatTitle(lastPeer) } catch (e: Exception) { "" }
    fun nameOf(leg: Leg): String = try { leg.m.chatTitle(leg.peer) } catch (e: Exception) { "" }
    fun otherName(): String = other?.let { nameOf(it) } ?: ""
    /** На який акаунт дзвінок (порожньо, якщо акаунт один). */
    fun accountName(): String = cur?.let { accountOf(it) } ?: ""
    private fun accountOf(leg: Leg): String = try { if (!app.multi) "" else app.slots.firstOrNull { app.slotReady(it) && app.messengerFor(it) === leg.m }?.let { app.accountName(it) } ?: "" } catch (e: Exception) { "" }

    // ------------------------------------------------------------ звук: динамік, навушники, Bluetooth

    data class Route(val id: Int, val label: String)

    fun routes(ctx: Context): List<Route> {
        val am = ctx.getSystemService(AudioManager::class.java)!!
        val out = ArrayList<Route>()
        out.add(Route(-1, ctx.getString(R.string.call_route_phone)))
        out.add(Route(-2, ctx.getString(R.string.call_route_speaker)))
        val seen = HashSet<Int>()
        for (d in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            val label = when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> ctx.getString(R.string.call_route_wired)
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> ctx.getString(R.string.call_route_bt, d.productName?.toString().orEmpty()).trim()
                AudioDeviceInfo.TYPE_USB_HEADSET -> ctx.getString(R.string.call_route_usb)
                else -> null
            } ?: continue
            if (seen.add(d.type)) out.add(Route(d.id, label))
        }
        return out
    }

    var routeLabel = ""; private set

    /** Вибір людини (кнопки «Динамік», «Звук через…», Ніка): після нього програма сама не перемикає. */
    fun setRoute(ctx: Context, r: Route) { manualRoute = true; applyRoute(ctx, r) }

    private fun applyRoute(ctx: Context, r: Route) {
        if (!active) return
        val am = ctx.getSystemService(AudioManager::class.java)!!
        routeLabel = r.label
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = am.availableCommunicationDevices
            val target = when (r.id) {
                -1 -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                -2 -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                else -> devices.firstOrNull { it.id == r.id } ?: devices.firstOrNull { d -> am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.id == r.id && it.type == d.type } }
            }
            if (target != null) { routed = true; am.setCommunicationDevice(target) } else am.clearCommunicationDevice()
        } else {
            routed = true
            @Suppress("DEPRECATION")
            when (r.id) {
                -2 -> { am.stopBluetoothSco(); am.isBluetoothScoOn = false; am.isSpeakerphoneOn = true }
                -1 -> { am.stopBluetoothSco(); am.isBluetoothScoOn = false; am.isSpeakerphoneOn = false }
                else -> {
                    val bt = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.id == r.id && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    am.isSpeakerphoneOn = false
                    if (bt) { am.startBluetoothSco(); am.isBluetoothScoOn = true }
                }
            }
        }
        updateProximity(ctx)
        changed()
    }

    val speakerOn: Boolean get() {
        val am = app.getSystemService(AudioManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 31) am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        else @Suppress("DEPRECATION") am.isSpeakerphoneOn
    }

    fun toggleSpeaker(ctx: Context) {
        val r = routes(ctx)
        setRoute(ctx, if (speakerOn) r.first { it.id == -1 } else r.first { it.id == -2 })
    }

    /** Біля вуха екран гасне (лише коли звук іде в слухавку телефона, без відео). */
    private fun updateProximity(ctx: Context) {
        val want = active && !video && !speakerOn && routeLabel.let { it.isEmpty() || it == ctx.getString(R.string.call_route_phone) }
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        if (want && proximityLock == null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "lastivka:call").also { it.acquire(4 * 60 * 60 * 1000L) }
        } else if (!want) { proximityLock?.let { if (it.isHeld) it.release() }; proximityLock = null }
    }

    // ------------------------------------------------------------ WebRTC

    private fun iceServers(leg: Leg): List<PeerConnection.IceServer> {
        // 11.7: посередник лише для голосу і лише коли напряму не вийшло (так працює ICE); відео — тільки напряму.
        val j = leg.m.iceServers(voice = !leg.video)
        leg.turn = j.optBoolean("turn")
        leg.turnProvider = j.optString("provider"); leg.turnReason = j.optString("turn_reason")
        val list = ArrayList<PeerConnection.IceServer>()
        val arr = j.optJSONArray("ice_servers") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val urls = when (val u = o.opt("urls")) { is JSONArray -> (0 until u.length()).map { u.getString(it) }; is String -> listOf(u); else -> emptyList() }
            if (urls.isEmpty()) continue
            val b = PeerConnection.IceServer.builder(urls)
            o.optString("username").takeIf { it.isNotEmpty() }?.let { b.setUsername(it) }
            o.optString("credential").takeIf { it.isNotEmpty() }?.let { b.setPassword(it) }
            list.add(b.createIceServer())
        }
        if (list.isEmpty()) list.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer())
        return list
    }

    private fun createPc(ctx: Context, leg: Leg) {
        val servers = iceServers(leg)   // мережа — поза замком, щоб завершення дзвінка не чекало на неї
        synchronized(rtcLock) {
            if (!leg.alive) throw IllegalStateException("cancelled")
            val f = ensureFactory(ctx)
            val cfg = PeerConnection.RTCConfiguration(servers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            }
            leg.pc = f.createPeerConnection(cfg, observer(leg)) ?: throw IllegalStateException("peer connection")
            // 12: кімната «Вітальні» могла зупинити запис (мікрофон у ній вимкнено) — для дзвінка запис завжди увімкнено.
            leg.pc?.setAudioRecording(true); RoomVoice.onCallStarting()
            leg.audioSource = f.createAudioSource(MediaConstraints())
            leg.audioTrack = f.createAudioTrack("a0", leg.audioSource).also { leg.pc!!.addTrack(it, listOf("s0")) }
            if (leg.video && cameraLeg == null && other == null) startCamera(ctx, f, leg)
        }
        // Режим звуку і вихід — лише в головному потоці і лише якщо лінія ще жива; для другої лінії звук уже налаштовано.
        main.post { if (leg.alive && focus == null) setupAudio(ctx) ; applyTracks(leg) }
    }

    private fun startCamera(ctx: Context, f: PeerConnectionFactory, leg: Leg) {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { cameraOn = false; return }
        val en = if (Camera2Enumerator.isSupported(ctx)) Camera2Enumerator(ctx) else Camera1Enumerator(true)
        val name = en.deviceNames.firstOrNull { en.isFrontFacing(it) } ?: en.deviceNames.firstOrNull() ?: run { cameraOn = false; return }
        frontCamera = en.isFrontFacing(name)
        val cap = en.createCapturer(name, null) ?: run { cameraOn = false; return }
        val helper = SurfaceTextureHelper.create("lastivka-camera", egl!!.eglBaseContext)
        val src = f.createVideoSource(false)
        cap.initialize(helper, ctx.applicationContext, src.capturerObserver)
        cap.startCapture(640, 480, 24)
        capturer = cap; textureHelper = helper; videoSource = src; cameraLeg = leg
        videoTrack = f.createVideoTrack("v0", src).also { leg.pc!!.addTrack(it, listOf("s0")) }
    }

    private fun stopCamera() {
        try { capturer?.stopCapture() } catch (e: Exception) { }
        try { capturer?.dispose() } catch (e: Exception) { }
        try { videoSource?.dispose() } catch (e: Exception) { }
        try { textureHelper?.dispose() } catch (e: Exception) { }
        capturer = null; videoSource = null; textureHelper = null; videoTrack = null; cameraLeg = null
    }

    fun attachLocal(r: SurfaceViewRenderer) { videoTrack?.addSink(r) }
    fun detachLocal(r: SurfaceViewRenderer) { videoTrack?.removeSink(r) }
    fun attachRemote(r: SurfaceViewRenderer) { cur?.remoteVideo?.addSink(r) }
    fun detachRemote(r: SurfaceViewRenderer) { listOfNotNull(cur, other).forEach { it.remoteVideo?.removeSink(r) } }

    /** Чекає, поки зберуться всі кандидати (до 6 секунд), і віддає повний опис: так вистачає одного повідомлення. */
    private fun gatherThen(leg: Leg, done: (String) -> Unit) {
        val p = leg.pc ?: return
        if (p.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) { done(p.localDescription.description); return }
        leg.gatherDone = done
        main.postDelayed({ flushGather(leg) }, 6_000)
    }
    private fun flushGather(leg: Leg) {
        val d = leg.gatherDone ?: return
        leg.gatherDone = null
        leg.pc?.localDescription?.description?.let { d(it) }
    }

    private fun failText(leg: Leg) = app.getString(when {
        leg.video -> R.string.call_failed_video
        leg.turn -> R.string.call_failed_connect
        leg.turnReason == "limit" -> R.string.call_failed_turn_limit
        else -> R.string.call_failed_no_turn
    })

    /**
     * Зб. 11, пункт 3: раз на 10 секунд дивимося, чи йде розмова через посередника. Якщо так — рахуємо байти
     * (для ліміту гігабайтів) і для відео зменшуємо якість.
     */
    private fun pollStats(leg: Leg) {
        val p = leg.pc ?: return
        if (leg.state != State.CONNECTED) return
        try {
            p.getStats { report ->
                val map = report.statsMap
                val pair = map.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId")?.let { map[it as String] }
                    ?: map.values.firstOrNull { it.type == "candidate-pair" && it.members["state"] == "succeeded" && it.members["nominated"] == true }
                if (pair != null) {
                    fun type(id: Any?) = map[id as? String ?: ""]?.members?.get("candidateType") as? String
                    val relay = type(pair.members["localCandidateId"]) == "relay" || type(pair.members["remoteCandidateId"]) == "relay"
                    if (relay) {
                        leg.relayBytes = ((pair.members["bytesSent"] as? Number)?.toLong() ?: 0) + ((pair.members["bytesReceived"] as? Number)?.toLong() ?: 0)
                        if (leg.video && !leg.lowered) main.post { lowerVideo(leg) }
                    }
                }
            }
        } catch (e: Exception) { }
    }

    /** Відео через посередника: 320×240, 15 кадрів, до 300 кбіт/с — менше гігабайтів і стійкіше. */
    private fun lowerVideo(leg: Leg) {
        if (leg.lowered || !leg.alive) return
        leg.lowered = true
        if (cameraLeg === leg) try { capturer?.changeCaptureFormat(320, 240, 15) } catch (e: Exception) { }
        try {
            leg.pc?.senders?.firstOrNull { it.track()?.kind() == "video" }?.let { snd ->
                val prm = snd.parameters
                for (enc in prm.encodings) enc.maxBitrateBps = 300_000
                snd.parameters = prm
            }
        } catch (e: Exception) { }
    }

    private fun observer(leg: Leg) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) main.post { flushGather(leg) }
        }
        override fun onIceCandidate(c: IceCandidate?) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(d: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        override fun onTrack(t: RtpTransceiver?) {
            val track = t?.receiver?.track()
            main.post {
                if (track is VideoTrack) { leg.remoteVideo = track; if (leg === cur) remoteVideo = track }
                if (track is AudioTrack) leg.remoteAudio = track
                applyTracks(leg); changed()
            }
        }
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
            main.post {
                if (!leg.alive) return@post
                when (s) {
                    PeerConnection.PeerConnectionState.CONNECTED -> if (leg.state == State.CONNECTING || leg.state == State.CONNECTED) {
                        main.removeCallbacks(leg.connectTimeout); main.removeCallbacks(leg.disconnectTimeout)
                        if (leg.state != State.CONNECTED) {
                            leg.state = State.CONNECTED; leg.connectedAt = SystemClock.elapsedRealtime(); app.bg { leg.m.callConnected(leg.callId) }
                            main.postDelayed(leg.statsTick, 3_000)
                            // Відповіли — короткий сигнал і вібрація.
                            if (leg.outgoing) { Tones.answered(); try { app.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(70, 120)) } catch (e: Exception) { } }
                        }
                        changed()
                    }
                    PeerConnection.PeerConnectionState.DISCONNECTED -> main.postDelayed(leg.disconnectTimeout, 10_000)
                    PeerConnection.PeerConnectionState.FAILED -> finish(leg, "failed", failText(leg))
                    else -> {}
                }
            }
        }
    }

    private fun sdpCreate(leg: Leg, onCreate: (SessionDescription) -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = onCreate(d)
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) { fail(leg, app.getString(R.string.call_failed_start)) }
        override fun onSetFailure(e: String?) {}
    }

    private fun sdpSet(leg: Leg, onSet: () -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) {}
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) { fail(leg, app.getString(R.string.call_failed_start)) }
    }

    private fun fail(leg: Leg, text: String) = main.post { if (leg.alive) finish(leg, "failed", text) }

    // ------------------------------------------------------------ MediaSession

    private var session: android.media.session.MediaSession? = null

    /**
     * Поки дзвонить або триває розмова, активна сесія «грає». Диктор (подвійний дотик двома пальцями — «Грати/Пауза»)
     * і кнопка навушників приходять сюди: дзвонить — прийняти, є другий виклик — утримати й відповісти, розмова — завершити.
     */
    private fun startSession() {
        if (session != null) return
        try {
            session = android.media.session.MediaSession(app, "lastivka-call").apply {
                setCallback(object : android.media.session.MediaSession.Callback() {
                    override fun onMediaButtonEvent(i: Intent): Boolean {
                        val k = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        if (k == null || k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount > 0) return true
                        when (k.keyCode) {
                            android.view.KeyEvent.KEYCODE_HEADSETHOOK, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> mediaKey()
                        }
                        return true
                    }
                    override fun onPlay() { mediaKey() }
                    override fun onPause() { mediaKey() }
                })
                setPlaybackState(android.media.session.PlaybackState.Builder()
                    .setActions(android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_PAUSE)
                    .setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1f).build())
                isActive = true
            }
        } catch (e: Exception) { session = null }
    }

    private fun stopSession() { try { session?.isActive = false; session?.release() } catch (e: Exception) { }; session = null }

    // ------------------------------------------------------------ початок і кінець

    private fun started(ctx: Context) {
        VoicePlayer.pause()
        startSession()
        try { Nika.event(ctx, "call", true) } catch (e: Exception) { }
        CallService.start(ctx)
    }

    private fun finish(leg: Leg, reason: String, text: String) {
        if (!leg.alive) return
        val p = leg.peer; val id = leg.callId; val m = leg.m
        if (id.isNotEmpty()) app.bg { m.endCall(p, id, reason) }
        cleanupLeg(leg, text)
    }

    /** Завершити лінію без сигналу і без екрана «Завершено» (коли одразу відповідаємо на другий виклик). */
    private fun finishQuiet(leg: Leg, reason: String) {
        val p = leg.peer; val id = leg.callId; val m = leg.m
        if (id.isNotEmpty()) app.bg { m.endCall(p, id, reason) }
        disposeLeg(leg)
    }

    /** Закрити з'єднання однієї лінії і все, що належить лише їй. */
    private fun disposeLeg(leg: Leg) {
        leg.alive = false
        for (r in listOf(leg.timeoutOut, leg.timeoutIn, leg.noRingSign, leg.connectTimeout, leg.disconnectTimeout, leg.holdBeep, leg.statsTick)) main.removeCallbacks(r)
        leg.gatherDone = null
        // Скільки пройшло через посередника — серверу, щоб не перевищити безкоштовний ліміт.
        val used = leg.relayBytes; val prov = leg.turnProvider
        if (used > 0 && prov.isNotEmpty()) app.bg { leg.m.reportTurnUsage(prov, used) }
        synchronized(rtcLock) {
            if (cameraLeg === leg) stopCamera()
            try { leg.pc?.close(); leg.pc?.dispose() } catch (e: Exception) { }
            try { leg.audioSource?.dispose() } catch (e: Exception) { }
            leg.pc = null; leg.audioSource = null; leg.audioTrack = null; leg.remoteAudio = null; leg.remoteVideo = null
        }
    }

    private fun cleanupLeg(leg: Leg, text: String) {
        if (!leg.alive) return
        if (leg === other) {
            // Друга лінія: завершилась сама або її відхилили — поточна розмова триває як була.
            disposeLeg(leg); other = null; CallNotifier.cancelSecond(app)
            changed(); return
        }
        // Поточна лінія. Якщо є друга — вона сама продовжується (або стає звичайним вхідним, якщо ще дзвонить).
        val o = other
        val hadAudio = leg.state != State.RINGING_IN
        val tone = if (!hadAudio || o != null) "" else leg.endTone.ifEmpty { "end" }
        Tones.stop()
        disposeLeg(leg)
        if (o != null) {
            other = null; cur = o; CallNotifier.cancelSecond(app)
            if (o.state == State.RINGING_IN) {
                CallNotifier.incoming(app, Notifier(app).quietNow(o.m))
                if (!Notifier(app).quietNow(o.m)) startRinging()
            } else {
                if (o.held) setHeld(o, false)
                applyTracks(o)
                announce(app.getString(R.string.call_resumed_with, nameOf(o)))
            }
            remoteVideo = o.remoteVideo
            changed(); return
        }
        // Ліній не лишилося.
        endText = text
        // 11.7: відео не з'єдналося напряму — тому, хто дзвонив, пропонуємо голос; другий чує, що може прийти голосовий дзвінок.
        val noVideo = leg.video && leg.connectedAt == 0L && text == app.getString(R.string.call_failed_video)
        voiceInstead = if (noVideo && leg.outgoing && leg.m === app.messenger) leg.peer else ""
        if (noVideo && !leg.outgoing) endText = app.getString(R.string.call_failed_video_in, nameOf(leg))
        cur = null; idle = State.ENDED; remoteVideo = null
        stopRinging(); CallNotifier.cancel(app); CallNotifier.cancelSecond(app); stopSession()
        releaseRtc()
        val wait = when (tone) { "busy" -> Tones.busy(); "end" -> Tones.ended(); else -> 0 }
        if (wait == 0) restoreAudio(app)
        else main.postDelayed({ if (!active) restoreAudio(app) }, wait + 150L)
        updateProximity(app)
        // 11.7: служба живе, доки звук справді не повернеться. Інакше Samsung, щойно дзвінок скінчився на заблокованому екрані,
        // ховав програму й присипляв її, і вона не встигала віддати звук диктору.
        if (hadAudio) CallService.settle(app) else CallService.stop(app)
        try { Nika.event(app, "call", false) } catch (e: Exception) { }
        changed()
    }

    /** Закрити модуль звуку WebRTC (його AudioTrack і AudioRecord) і фабрику. Наступний дзвінок створить нові. */
    fun releaseRtc() = synchronized(rtcLock) {
        if (cur != null || other != null || RoomVoice.active) return@synchronized
        stopCamera()
        try { factory?.dispose() } catch (e: Exception) { }
        factory = null
        try { adm?.release() } catch (e: Exception) { }
        adm = null
    }

    private fun resetUi() {
        muted = false; cameraOn = true; frontCamera = true; endText = ""; routeLabel = ""; manualRoute = false
    }

    // ------------------------------------------------------------ звук дзвінка: режим, фокус, динамік для диктора

    private var focus: android.media.AudioFocusRequest? = null
    /** Звичайний телефонний дзвінок поставив нашу розмову на утримання — після нього продовжуємо. */
    private var systemHold = false

    private fun headsetRoute(ctx: Context): Route? = routes(ctx).firstOrNull { it.id >= 0 }
    /** «Звук через…» потрібен лише з навушниками чи Bluetooth. */
    fun hasHeadset(ctx: Context) = headsetRoute(ctx) != null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { f ->
        main.post {
            val c = cur ?: return@post
            when (f) {
                // Зб. 11, пункт 8: звичайний телефонний дзвінок (або інша програма зв'язку) забрав звук — наша розмова на утримання.
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (c.state == State.CONNECTED && !c.held) {
                    systemHold = true; setHeld(c, true); changed()
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (systemHold) {
                    systemHold = false
                    // Після звичайного дзвінка телефон міг змінити режим і вихід — ставимо наші знову.
                    val am = app.getSystemService(AudioManager::class.java)
                    try { am?.mode = AudioManager.MODE_IN_COMMUNICATION } catch (e: Exception) { }
                    val r = routes(app)
                    applyRoute(app, headsetRoute(app) ?: r.first { it.id == if (speakerOn || c.video) -2 else -1 })
                    if (cur === c && c.held) setHeld(c, false)
                    changed()
                }
            }
        }
    }

    private fun setupAudio(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        app.getSharedPreferences("calls", Context.MODE_PRIVATE).edit().putBoolean("audio_busy", true).apply()
        restoreGen++; hush()
        try {
            focus = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(focusListener, main).build().also { am.requestAudioFocus(it) }
        } catch (e: Exception) { }
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        manualRoute = false
        val r = routes(ctx)
        val head = headsetRoute(ctx)
        // Голосовий дзвінок починається у слухавку, як звичайний телефон, з диктором так само (рішення власника, 1 січня 2027).
        // Динамік — лише для відео або коли людина сама ввімкнула «Починати дзвінок через динамік». Датчик вихід звуку не перемикає.
        val toSpeaker = head == null && (video || msgr.settingBool("call_start_speaker", false))
        applyRoute(ctx, head ?: r.first { it.id == if (toSpeaker) -2 else -1 })
    }

    /** Звичайний режим і звичайний вихід звуку. Кличеться після кінця останньої розмови і після запуску, якщо програма впала. */
    fun restoreAudio(ctx: Context, byHand: Boolean = false) {
        systemHold = false
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        Tones.release()
        val sp = ctx.getSharedPreferences("calls", Context.MODE_PRIVATE)
        sp.edit().putBoolean("audio_busy", false).apply()
        /*
         * Samsung (One UI) після дзвінка будь-якого месенджера ще секунди три веде голос диктора у слухавку, а тоді відпускає сам.
         * Після «Ластівки» не відпускав: ми скидали вихід, динамік і Bluetooth, поки телефон ще був у режимі розмови, і то кілька разів.
         * Тепер: звичайний режим → чекаємо, поки він справді настане → один раз скидаємо лише те, що самі змінили → 4 секунди нічого не чіпаємо.
         */
        val gen = ++restoreGen
        hush()
        try { if (calm(am) && am.mode != AudioManager.MODE_NORMAL) am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
        try { focus?.let { am.abandonAudioFocusRequest(it) } } catch (e: Exception) { }
        focus = null
        waitNormal(ctx, am, gen, 0, byHand)
        // Для перевірок на віртуальному телефоні: який режим звуку насправді після дзвінка (0 — звичайний).
        main.postDelayed({ if (gen == restoreGen) try { android.util.Log.i("LastivkaAudio", audioState(am)) } catch (e: Exception) { } }, 1500)
    }

    /** Ми самі вибирали вихід звуку (інакше після дзвінка скидати нічого). */
    private var routed = false
    private var restoreGen = 0

    /** Не йде справжня телефонна розмова. */
    private fun calm(am: AudioManager) = am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_RINGTONE

    private var backAt = 0L
    /** Технічний запис останнього повернення звуку: видно лише у вікні «Повернути звук телефона», коли щось пішло не так. */
    private val backLog = StringBuilder()
    private fun backNote(am: AudioManager, what: String) {
        if (backLog.length < 600) backLog.append((SystemClock.elapsedRealtime() - backAt) / 100 / 10f).append(' ').append(what).append(" m").append(am.mode).append(" o").append(readerOut(am)).append("; ")
    }
    fun soundLog(ctx: Context): String = ctx.getSharedPreferences("calls", Context.MODE_PRIVATE).getString("back_log", "").orEmpty()

    private fun waitNormal(ctx: Context, am: AudioManager, gen: Int, waited: Long, byHand: Boolean) {
        if (active || gen != restoreGen) return
        if (waited == 0L) { backAt = SystemClock.elapsedRealtime(); backLog.setLength(0); backNote(am, "end") }
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION && waited < 6000) {
            // Одне повторення, якщо телефон за дві секунди так і не вийшов із режиму розмови.
            if (waited == 2000L) try { am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
            main.postDelayed({ waitNormal(ctx, am, gen, waited + 200, byHand) }, 200); return
        }
        main.postDelayed({
            if (active || gen != restoreGen) return@postDelayed
            giveBackRoute(am); backNote(am, "clear")
            // Чотири секунди Samsung відпускає сам; дивимося щосекунди й закінчуємо, щойно звук повернувся.
            watchBack(ctx, am, gen, if (byHand) 3 else 0)
        }, 300)
    }

    private fun stuck(ctx: Context, am: AudioManager) = Build.VERSION.SDK_INT >= 33 && am.mode == AudioManager.MODE_NORMAL && headsetRoute(ctx) == null && readerOut(am) == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

    private fun watchBack(ctx: Context, am: AudioManager, gen: Int, n: Int) {
        main.postDelayed({
            if (active || gen != restoreGen) return@postDelayed
            when {
                !stuck(ctx, am) && n >= 1 -> soundBack(ctx, am, "ok")
                n < 4 -> watchBack(ctx, am, gen, n + 1)
                else -> freeReader(ctx, am, gen, 0)
            }
        }, 1000)
    }

    /** Звук повернувся (або ми зробили все, що могли): запис і кінець служби. */
    private fun soundBack(ctx: Context, am: AudioManager, how: String) {
        backNote(am, how); hush()
        // Запис потрібен лише тоді, коли не обійшлося без допомоги.
        ctx.getSharedPreferences("calls", Context.MODE_PRIVATE).edit().putString("back_log", if (how == "ok" && !backLog.contains("try")) "" else backLog.toString()).apply()
        if (!active) CallService.stop(ctx)
    }

    /** Один раз віддаємо лише те, що змінили самі. */
    private fun giveBackRoute(am: AudioManager) {
        if (!routed) return
        routed = false
        if (Build.VERSION.SDK_INT >= 31) try { am.clearCommunicationDevice() } catch (e: Exception) { }
        else @Suppress("DEPRECATION") {
            try { if (am.isBluetoothScoOn) { am.stopBluetoothSco(); am.isBluetoothScoOn = false } } catch (e: Exception) { }
            try { if (am.isSpeakerphoneOn) am.isSpeakerphoneOn = false } catch (e: Exception) { }
        }
    }

    /**
     * Samsung так і не відпустив диктора зі слухавки: ненадовго просимо динамік, відпускаємо й перевіряємо; щоразу довше.
     * Поки просимо, грає тиша: без звуку від програми Android такого прохання не слухає. Кожна друга спроба ще й коротко
     * вмикає режим розмови й одразу вимикає: тоді телефон мусить наново вибрати, куди вести звук. Разом до восьми спроб.
     */
    private fun freeReader(ctx: Context, am: AudioManager, gen: Int, tries: Int) {
        if (active || gen != restoreGen) return
        if (!stuck(ctx, am)) { soundBack(ctx, am, "ok"); return }
        if (tries >= 8 || !calm(am)) { soundBack(ctx, am, "stuck"); return }
        backNote(am, "try")
        val withMode = tries % 2 == 1
        try {
            playSilence()
            if (withMode) am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
        } catch (e: Exception) { }
        main.postDelayed({
            if (active || gen != restoreGen) return@postDelayed
            try { am.clearCommunicationDevice() } catch (e: Exception) { }
            if (withMode) try { am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
            main.postDelayed({ if (gen == restoreGen) hush() }, 300)
            main.postDelayed({ freeReader(ctx, am, gen, tries + 1) }, 2500)
        }, longArrayOf(1000, 700, 2500, 1200, 5000, 2000, 8000, 3000)[tries])
    }

    private var silence: android.media.AudioTrack? = null
    private fun playSilence() {
        hush()
        val zero = ByteArray(16000)
        silence = android.media.AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(16000).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(zero.size).setTransferMode(android.media.AudioTrack.MODE_STATIC).build()
            .apply { write(zero, 0, zero.size); setLoopPoints(0, zero.size / 2, -1); play() }
    }
    private fun hush() { try { silence?.pause(); silence?.release() } catch (e: Exception) { }; silence = null }

    /** Куди Android зараз веде голос диктора: тип виходу (1 — слухавка, 2 — динамік), -1 — невідомо. */
    private fun readerOut(am: AudioManager): Int = try {
        if (Build.VERSION.SDK_INT >= 33) am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).firstOrNull()?.type ?: -1 else -1
    } catch (e: Exception) { -1 }

    fun audioState(am: AudioManager?): String {
        am ?: return "немає AudioManager"
        @Suppress("DEPRECATION")
        val sp = if (Build.VERSION.SDK_INT >= 31) am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else am.isSpeakerphoneOn
        @Suppress("DEPRECATION")
        val sco = am.isBluetoothScoOn
        val dev = if (Build.VERSION.SDK_INT >= 31) am.communicationDevice?.type?.toString() ?: "-" else "-"
        return "mode=${am.mode} speaker=$sp sco=$sco device=$dev adm=${adm != null} factory=${factory != null}"
    }

    /** «Повернути звук телефона» (Налаштування → Допомога): те саме, що після дзвінка, вручну. Повертає стан після. */
    fun restoreByHand(ctx: Context): String {
        if (active) return ""
        releaseRtc()
        Tones.stop()
        // Звук міг не повернутися, бо «наш» вихід уже забуто: примусово віддаємо його ще раз.
        routed = true
        restoreAudio(ctx, byHand = true)
        return audioState(ctx.getSystemService(AudioManager::class.java))
    }

    /** Програма впала під час дзвінка: після запуску повертаємо звичайний звук. */
    fun recoverAfterCrash(ctx: Context) {
        if (active) return
        if (ctx.getSharedPreferences("calls", Context.MODE_PRIVATE).getBoolean("audio_busy", false)) restoreAudio(ctx)
    }

    /** Лише для знімків екрана в тестах: стан без справжнього з'єднання. */
    internal fun preview(s: State, who: String, withVideo: Boolean, a: LastivkaApp, second: State? = null, secondWho: String = "") {
        app = a
        if (s == State.IDLE || s == State.ENDED) { cur = null; other = null; idle = s; lastPeer = who; return }
        cur = Leg(who, withVideo, s == State.RINGING_OUT, a.messenger).apply { state = s; callId = "preview-a"; if (s == State.CONNECTED) connectedAt = SystemClock.elapsedRealtime() - 83_000 }
        other = second?.let { st -> Leg(secondWho, false, false, a.messenger).apply { state = st; callId = "preview-b"; held = st == State.CONNECTED } }
        lastPeer = who; lastVideo = withVideo
    }

    /** Після показу кінця екран дзвінка кличе це, щоб наступний дзвінок почався з чистого стану. */
    fun clearEnded() { if (cur == null && idle == State.ENDED) { idle = State.IDLE; changed() } }

    // ------------------------------------------------------------ мелодія

    private fun startRinging() {
        val am = app.getSystemService(AudioManager::class.java)
        if (am?.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        val vib = app.getSystemService(Vibrator::class.java)
        if (am?.ringerMode != AudioManager.RINGER_MODE_SILENT) vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 900), 0))
        if (am?.ringerMode == AudioManager.RINGER_MODE_VIBRATE) return
        // Коли працює диктор, мелодія починається за 3 секунди: спершу він встигає прочитати, хто дзвонить.
        val reader = app.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        main.postDelayed({
            if (state != State.RINGING_IN) return@postDelayed
            val chosen = try { ChannelBook(app).typeSound("call") } catch (e: Exception) { "" }
            if (chosen == "none") return@postDelayed
            val uri = if (chosen.isEmpty()) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) else android.net.Uri.parse(chosen)
            ring = (RingtoneManager.getRingtone(app, uri) ?: RingtoneManager.getRingtone(app, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)))?.apply {
                audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                if (Build.VERSION.SDK_INT >= 28 && reader) volume = 0.6f
                play()
            }
        }, if (reader) 3000 else 0)
    }

    private fun stopRinging() {
        try { ring?.stop() } catch (e: Exception) { }
        ring = null
        app.getSystemService(Vibrator::class.java)?.cancel()
    }
}

/**
 * Зб. 10, 14А: гудки, як у телефоні (ToneGenerator). Потік «розмова», тож звук іде туди ж, куди й голос
 * (слухавка, динамік, навушники), а гучність міняють звичайні кнопки гучності на екрані дзвінка.
 */
object Tones {
    private var gen: android.media.ToneGenerator? = null
    private fun g(): android.media.ToneGenerator? = gen ?: try { android.media.ToneGenerator(AudioManager.STREAM_VOICE_CALL, 85).also { gen = it } } catch (e: Exception) { null }
    /** Довгі гудки, поки в співрозмовника дзвонить. */
    fun ringback() { try { g()?.startTone(android.media.ToneGenerator.TONE_SUP_RINGTONE) } catch (e: Exception) { } }
    /** Зайнято: короткі гудки 3 секунди. Повертає, скільки мілісекунд грає. */
    fun busy(): Int { return try { g()?.startTone(android.media.ToneGenerator.TONE_SUP_BUSY, 3000); 3000 } catch (e: Exception) { 0 } }
    fun answered() { try { g()?.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 250) } catch (e: Exception) { } }
    /** Зб. 11, пункт 8: другий виклик — тихий короткий сигнал (як «очікування виклику» в телефоні). */
    fun waiting() { try { g()?.startTone(android.media.ToneGenerator.TONE_SUP_CALL_WAITING, 600) } catch (e: Exception) { } }
    /** Мене тримають на утриманні: зрідка тихий сигнал. */
    fun holdBeep() { try { g()?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150) } catch (e: Exception) { } }
    /** Завершено: окремий сигнал (три низхідні ноти). */
    fun ended(): Int { return try { g()?.startTone(android.media.ToneGenerator.TONE_CDMA_CALLDROP_LITE, 700); 700 } catch (e: Exception) { 0 } }
    fun stop() { try { gen?.stopTone() } catch (e: Exception) { } }
    /** Після дзвінка генератор гудків звільняється, щоб не тримати потік розмови. */
    fun release() { try { gen?.stopTone(); gen?.release() } catch (e: Exception) { }; gen = null }
}

/** Сповіщення про вхідний дзвінок: на весь екран (і на екрані блокування), з кнопками «Прийняти» і «Відхилити». */
object CallNotifier {
    const val CH_CALLS = "calls2"
    private const val ID = 77

    const val CH_ONGOING = "call_ongoing"
    fun channel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)!!
        // Зб. 10, 14Б: помітне сповіщення «Триває дзвінок» (без звуку, але не згорнуте, як службові).
        nm.createNotificationChannel(NotificationChannel(CH_ONGOING, ctx.getString(R.string.ch_call_ongoing), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); enableVibration(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_CALLS, ctx.getString(R.string.ch_calls), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // мелодію грає сама програма, щоб диктор встиг прочитати ім'я
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
    }

    fun incoming(ctx: Context, quiet: Boolean) {
        channel(ctx)
        val name = Calls.name()
        val open = Intent(ctx, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val full = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val accept = PendingIntent.getActivity(ctx, 2, Intent(open).putExtra("accept", true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val reject = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, CallReceiver::class.java).setAction("reject"), PendingIntent.FLAG_IMMUTABLE)
        val title = ctx.getString(if (Calls.video) R.string.call_incoming_video else R.string.call_incoming_voice, name)
            .let { t -> Calls.accountName().let { acc -> if (acc.isEmpty()) t else ctx.getString(R.string.notif_for_account, acc) + ", " + t } }
        val b = Notification.Builder(ctx, CH_CALLS).setSmallIcon(R.drawable.ic_call)
            .setContentTitle(title).setContentText(ctx.getString(if (quiet) R.string.call_quiet_hours else R.string.call_tap_to_answer))
            .setCategory(Notification.CATEGORY_CALL).setOngoing(true).setAutoCancel(false).setContentIntent(full)
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.call_reject), reject).build())
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.call_accept), accept).build())
        if (!quiet) b.setFullScreenIntent(full, true)
        ctx.getSystemService(NotificationManager::class.java)!!.notify(ID, b.build())
    }

    fun cancel(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)!!.cancel(ID)

    /** Зб. 11, пункт 8: другий виклик під час розмови — тихе сповіщення без екрана поверх розмови, з трьома кнопками. */
    fun second(ctx: Context, leg: Calls.Leg, quiet: Boolean) {
        channel(ctx)
        fun act(code: Int, a: String) = PendingIntent.getBroadcast(ctx, code, Intent(ctx, CallReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CH_ONGOING).setSmallIcon(R.drawable.ic_call)
            .setContentTitle(Calls.secondText(leg)).setContentText(ctx.getString(if (quiet) R.string.call_quiet_hours else R.string.call_second_sub))
            .setCategory(Notification.CATEGORY_CALL).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(ctx, 9, Intent(ctx, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.call_hold_answer), act(10, "hold_answer")).build())
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.call_end_answer), act(11, "end_answer")).build())
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.call_reject), act(12, "reject_second")).build())
            .build()
        ctx.getSystemService(NotificationManager::class.java)!!.notify(ID + 2, n)
    }

    fun cancelSecond(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)!!.cancel(ID + 2)

    /** Пропущений дзвінок: звичайне тихе сповіщення. */
    fun missed(ctx: Context, name: String) {
        channel(ctx)
        val n = Notification.Builder(ctx, CH_CALLS).setSmallIcon(R.drawable.ic_call).setContentTitle(ctx.getString(R.string.call_missed_from, name))
            .setContentIntent(PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java).putExtra("tab", 1), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
        ctx.getSystemService(NotificationManager::class.java)!!.notify(ID + 1, n)
    }
}

class CallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            "reject" -> Calls.reject()
            "end" -> Calls.hangUp()
            "hold_answer" -> Calls.holdAndAnswer(ctx.applicationContext)
            "end_answer" -> Calls.endAndAnswer(ctx.applicationContext)
            "reject_second" -> Calls.rejectSecond()
        }
    }
}

/** Служба на час розмови: щоб дзвінок не обірвався, коли людина вийшла з екрана або вимкнула його. */
class CallService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CallNotifier.channel(this)
        val back = PendingIntent.getActivity(this, 5, Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CallNotifier.CH_ONGOING).setSmallIcon(R.drawable.ic_call)
            .setContentTitle(getString(R.string.call_ongoing, Calls.name()))
            .setCategory(Notification.CATEGORY_CALL).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(back)
            .addAction(Notification.Action.Builder(null, getString(R.string.call_return), back).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.call_end), PendingIntent.getBroadcast(this, 6, Intent(this, CallReceiver::class.java).setAction("end"), PendingIntent.FLAG_IMMUTABLE)).build())
            .setOngoing(true).build()
        // 11.7: розмову завершено, служба лише дає програмі час повернути звук телефона.
        val after = !Calls.active && settling
        val shown = if (after) settleNote(this) else n
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val camera = Calls.video && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                startForeground(8, shown, 0x80 /* microphone */ or (if (camera) 0x40 /* camera */ else 0))
            } else startForeground(8, shown)
        } catch (e: Exception) { /* телефон не дозволив — розмова йде, поки відкритий екран дзвінка */ }
        // Дзвінок завершили ще до запуску служби: тепер, після startForeground(), можна зупинитися (зб. 10, 12А).
        if (Fg.takeStop(CallService::class.java) || (!Calls.active && !settling)) { stopForeground(true); stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        Fg.destroyed(CallService::class.java)
        // Телефон зупинив службу під час дзвінка — завершуємо його чесно і повертаємо звичайний звук.
        if (Calls.active) try { Calls.hangUp() } catch (e: Exception) { }
        super.onDestroy()
    }

    companion object {
        @Volatile private var settling = false
        private val h = Handler(Looper.getMainLooper())
        private val limit = Runnable { if (!Calls.active) stop(LastivkaApp.instance) }
        fun start(ctx: Context) { settling = false; h.removeCallbacks(limit); Fg.start(ctx, CallService::class.java, Intent(ctx, CallService::class.java)) }
        fun stop(ctx: Context) { settling = false; h.removeCallbacks(limit); Fg.stop(ctx, CallService::class.java) }
        /** Після розмови: служба ще трохи живе (не довше хвилини), сповіщення каже, навіщо. Без звуку. */
        fun settle(ctx: Context) {
            if (!Fg.running(CallService::class.java)) return
            settling = true
            h.removeCallbacks(limit); h.postDelayed(limit, 75_000)
            try { ctx.getSystemService(NotificationManager::class.java)?.notify(8, settleNote(ctx)) } catch (e: Exception) { }
        }
        private fun settleNote(ctx: Context): Notification = Notification.Builder(ctx, CallNotifier.CH_ONGOING).setSmallIcon(R.drawable.ic_call)
            .setContentTitle(ctx.getString(R.string.call_sound_back)).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(true).build()
    }
}

/**
 * Екран дзвінка. Кнопки завжди на тих самих місцях (не зсуваються), диктор читає стан кожної.
 * Вхідний: «Прийняти», «Відхилити», «Відповісти повідомленням». Розмова: «Динамік», «Вимкнути мікрофон»,
 * «Звук через…», «Завершити», для відео ще «Камера» і «Повернути камеру».
 */
class CallActivity : BaseActivity() {
    /** Зб. 10: коли Ластівка замкнена, відповісти й завершити можна без пароля; чати звідси не відкриваються. */
    override val lockable = false
    private lateinit var status: TextView
    private lateinit var holdLine: TextView
    private lateinit var nameView: TextView
    private lateinit var grid: GridLayout
    private lateinit var endBox: LinearLayout
    private var remote: SurfaceViewRenderer? = null
    private var local: SurfaceViewRenderer? = null
    private var shownState: Calls.State? = null
    private val tick = object : Runnable { override fun run() { updateStatus(); status.postDelayed(this, 1000) } }
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Зб. 10, 14А: кнопки гучності міняють гучність розмови і гудків.
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        val to = intent.getStringExtra("peer")
        if (to != null && !Calls.active) {
            val v = intent.getBooleanExtra("video", false)
            val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (v) need.add(Manifest.permission.CAMERA)
            val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) { pendingStart = to to v; requestPermissions(missing.toTypedArray(), 5) }
            else Calls.start(this, to, v)
        }
        build()
        if (intent.getBooleanExtra("accept", false)) acceptWithPermission()
    }

    private var pendingStart: Pair<String, Boolean>? = null
    private var pendingAccept = false

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!mic) { info(getString(R.string.call_title), getString(R.string.call_need_mic)); if (pendingAccept) Calls.reject(); pendingStart = null; pendingAccept = false; return }
        pendingStart?.let { Calls.start(this, it.first, it.second) }
        if (pendingAccept) Calls.accept(this)
        pendingStart = null; pendingAccept = false
        build()
    }

    private fun acceptWithPermission() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Calls.video) need.add(Manifest.permission.CAMERA)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) Calls.accept(this) else { pendingAccept = true; requestPermissions(missing.toTypedArray(), 6) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("accept", false)) acceptWithPermission()
    }

    override fun onStart() { super.onStart(); Calls.addListener(listener); render(); status.post(tick); try { getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(devices, null) } catch (e: Exception) { } }
    override fun onStop() { super.onStop(); Calls.removeListener(listener); status.removeCallbacks(tick); try { getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(devices) } catch (e: Exception) { } }

    override fun onDestroy() {
        super.onDestroy()
        remote?.let { Calls.detachRemote(it); it.release() }
        local?.let { Calls.detachLocal(it); it.release() }
    }

    private fun build() {
        val white = 0xFFFFFFFF.toInt()
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0E2A52.toInt()) }
        if (Calls.video) {
            val ctxEgl = Calls.eglContext()
            if (ctxEgl != null) {
                remote = SurfaceViewRenderer(this).apply { init(ctxEgl, null); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                root.addView(remote, FrameLayout.LayoutParams(-1, -1))
                local = SurfaceViewRenderer(this).apply { init(ctxEgl, null); setMirror(true); setZOrderMediaOverlay(true); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                root.addView(local, FrameLayout.LayoutParams(ui.dp(110), ui.dp(160), Gravity.TOP or Gravity.END).apply { setMargins(0, ui.dp(90), ui.dp(12), 0) })
                Calls.attachLocal(local!!)
            }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(32), ui.dp(20), ui.dp(24)) }
        nameView = TextView(this).apply { text = Calls.name(); textSize = 28f; setTextColor(white); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
        // Зб. 11: без live region — інакше диктор щосекунди читає хвилини розмови. Час каже, лише коли наведуть палець.
        status = TextView(this).apply { textSize = 19f; setTextColor(0xFFDDE7F5.toInt()); gravity = Gravity.CENTER; isFocusable = true }
        holdLine = TextView(this).apply { textSize = 17f; setTextColor(0xFFFFE082.toInt()); gravity = Gravity.CENTER; visibility = View.GONE }
        col.addView(nameView); col.addView(status); col.addView(holdLine)
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        grid = GridLayout(this).apply { columnCount = 3 }
        col.addView(grid, LinearLayout.LayoutParams(-1, -2))
        // 11.5 (рішення власника): унизу один ряд. Справа наліво: «Завершити», «Динамік», «Мікрофон», «Утримати» або «Перемкнути».
        endBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(endBox, LinearLayout.LayoutParams(-1, -2))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        shownState = null
        render()
    }

    private class Cell(val box: LinearLayout, val label: TextView)
    private val cells = HashMap<String, Cell>()
    private var layoutKey = ""

    private fun cell(key: String, icon: Int, danger: Boolean = false, action: () -> Unit): View {
        val white = 0xFFFFFFFF.toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumWidth = ui.dp(96); minimumHeight = ui.dp(96)
            isClickable = true; isFocusable = true
            setOnClickListener { action() }
        }
        box.addView(android.widget.ImageView(this).apply { setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(white); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
        val label = TextView(this).apply { setTextColor(white); textSize = 14f; gravity = Gravity.CENTER; maxLines = 2; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        box.addView(label)
        box.layoutParams = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0; setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6)) }
        box.tag = danger
        cells[key] = Cell(box, label)
        return box
    }

    /** Міняє лише напис, опис і колір кнопки — сама кнопка лишається, тож фокус диктора не губиться (зб. 10). */
    private fun setCell(key: String, text: String, on: Boolean? = null, spoken: String? = null) {
        val c = cells[key] ?: return
        val white = 0xFFFFFFFF.toInt()
        val danger = c.box.tag == true
        val desc = (spoken ?: text) + when (on) { true -> ", " + getString(R.string.state_on); false -> ", " + getString(R.string.state_off); null -> "" }
        if (c.label.text.toString() != text) c.label.text = text
        if (c.box.contentDescription?.toString() != desc) c.box.contentDescription = desc
        val color = if (danger) 0xFFC62828.toInt() else if (on == true && key != "mute" || key == "mute" && on == false) 0xFF3D6FB6.toInt() else 0x33FFFFFF
        if (c.box.getTag(R.id.call_cell_color) != color) { c.box.background = ui.ripple(ui.rounded(color, 18), white); c.box.setTag(R.id.call_cell_color, color) }
    }

    private fun render() {
        if (!::grid.isInitialized) return
        val s = Calls.state
        updateStatus()
        if (s == Calls.State.CONNECTED || s == Calls.State.CONNECTING) remote?.let { Calls.attachRemote(it) }
        if (s == Calls.State.ENDED || s == Calls.State.IDLE) {
            if (shownState == s) return
            grid.removeAllViews(); endBox.removeAllViews(); cells.clear(); layoutKey = ""
            val text = Calls.endText.ifEmpty { getString(R.string.call_ended) }
            status.text = text; say(text)
            Calls.clearEnded()
            val peer = Calls.voiceInstead; Calls.voiceInstead = ""
            shownState = s
            if (peer.isNotEmpty()) { offerVoice(peer); return }
            status.postDelayed({ if (!isFinishing) finish() }, if (Calls.endText.isEmpty()) 1200 else 3500)
            shownState = s
            return
        }
        // Склад кнопок будується лише тоді, коли міняється вид: «дзвонить» або «розмова» (з відео чи без).
        // Далі міняється тільки стан кнопок на тих самих місцях.
        val head = Calls.hasHeadset(this)
        val sec = Calls.other
        val secKey = when { sec == null -> ""; sec.state == Calls.State.RINGING_IN -> "-second-in"; else -> "-second-held" }
        val key = if (s == Calls.State.RINGING_IN) "in" else (if (Calls.video) "talk-video" else "talk") + (if (head) "-head" else "") + secKey
        if (nameView.text.toString() != Calls.name()) nameView.text = Calls.name()
        holdLine.text = when {
            sec == null -> ""
            sec.state == Calls.State.RINGING_IN -> getString(R.string.call_second_ringing, Calls.nameOf(sec))
            else -> getString(R.string.call_on_hold_who, Calls.nameOf(sec))
        }
        holdLine.visibility = if (holdLine.text.isEmpty()) View.GONE else View.VISIBLE
        if (key != layoutKey) {
            grid.removeAllViews(); endBox.removeAllViews(); cells.clear(); layoutKey = key
            if (s == Calls.State.RINGING_IN) {
                grid.addView(cell("reject", R.drawable.ic_call_end, danger = true) { Calls.reject() })
                grid.addView(cell("reply", R.drawable.ic_chat) { replyDialog() })
                grid.addView(cell("accept", R.drawable.ic_call) { acceptWithPermission() })
            } else {
                // Над рядом — лише те, що буває зрідка: другий виклик, що дзвонить, і камера у відеодзвінку.
                if (sec != null && sec.state == Calls.State.RINGING_IN) {
                    grid.addView(cell("hold_answer", R.drawable.ic_call) { Calls.holdAndAnswer(this) })
                    grid.addView(cell("end_answer", R.drawable.ic_call) { Calls.endAndAnswer(this) })
                    grid.addView(cell("reject_second", R.drawable.ic_call_end, danger = true) { Calls.rejectSecond() })
                }
                if (Calls.video) {
                    grid.addView(cell("camera", R.drawable.ic_videocam) { Calls.toggleCamera() })
                    grid.addView(cell("flip", R.drawable.ic_flip_camera) { Calls.flipCamera(); say(getString(if (Calls.frontCamera) R.string.call_front else R.string.call_back)) })
                }
                fun inRow(v: View) = endBox.addView(v, LinearLayout.LayoutParams(0, ui.dp(104), 1f).apply { setMargins(ui.dp(4), ui.dp(8), ui.dp(4), 0) })
                if (sec != null && sec.state != Calls.State.RINGING_IN)
                    inRow(cell("switch", R.drawable.ic_swap) { Calls.switchCalls(); say(getString(R.string.call_switched_to, Calls.name())) })
                else inRow(cell("hold", R.drawable.ic_pause) { Calls.toggleHold(); spoken = getString(if (Calls.held) R.string.call_held_status else R.string.call_connected); say(getString(if (Calls.held) R.string.call_held_status else R.string.call_resumed)) })
                inRow(cell("mute", R.drawable.ic_mic_off) { Calls.toggleMute(); say(getString(if (Calls.muted) R.string.call_mic_off else R.string.call_mic_on)) })
                // Без навушників одразу перемикає слухавку й динамік; з навушниками — вибір, куди йде звук.
                inRow(cell("speaker", R.drawable.ic_volume_up) { if (Calls.hasHeadset(this)) chooseRoute() else Calls.toggleSpeaker(this) })
                inRow(cell("end", R.drawable.ic_call_end, danger = true) { Calls.hangUp() })
            }
        }
        if (s == Calls.State.RINGING_IN) {
            setCell("reject", getString(R.string.call_reject)); setCell("reply", getString(R.string.call_reply_message))
            // Зб. 11: фокус на «Прийняти», і в тому самому реченні один раз — хто дзвонить.
            val who = getString(if (Calls.video) R.string.call_incoming_video else R.string.call_incoming_voice, Calls.name())
            if (shownState != s) {
                setCell("accept", getString(R.string.call_accept))
                cells["accept"]?.box?.let { b ->
                    b.contentDescription = who + ". " + getString(R.string.call_accept)
                    b.postDelayed({ b.requestFocus(); b.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 300)
                    b.postDelayed({ if (Calls.state == Calls.State.RINGING_IN) b.contentDescription = getString(R.string.call_accept) }, 6000)
                }
            }
        } else {
            val where = Calls.routeLabel.ifEmpty { getString(if (Calls.speakerOn) R.string.call_route_speaker else R.string.call_route_phone) }
            if (head) setCell("speaker", getString(R.string.call_speaker), spoken = getString(R.string.call_speaker) + ", " + getString(R.string.call_route_now, where))
            else setCell("speaker", getString(R.string.call_speaker), Calls.speakerOn)
            setCell("mute", getString(R.string.call_mic), !Calls.muted)
            setCell("hold", getString(if (Calls.held) R.string.call_unhold else R.string.call_hold))
            if (sec != null) {
                val who = Calls.nameOf(sec)
                // На кнопці — коротко, диктор чує ще й ім'я.
                setCell("hold_answer", getString(R.string.call_hold_answer), spoken = getString(R.string.call_hold_answer) + ": " + who)
                setCell("end_answer", getString(R.string.call_end_answer), spoken = getString(R.string.call_end_answer) + ": " + who)
                setCell("reject_second", getString(R.string.call_reject), spoken = getString(R.string.call_reject) + ": " + who)
                setCell("switch", getString(R.string.call_switch), spoken = getString(R.string.call_switch_to, who))
            }
            if (Calls.video) { setCell("camera", getString(R.string.call_camera), Calls.cameraOn); setCell("flip", getString(R.string.call_flip)) }
            setCell("end", getString(R.string.call_end))
        }
        // Самі оголошуються лише зміни стану: «З'єдную», «Дзвонить», «Телефон співрозмовника поки не відповідає», «З'єднано».
        val stage = when (s) {
            Calls.State.PREPARING, Calls.State.CONNECTING -> getString(R.string.call_connecting)
            Calls.State.RINGING_OUT -> when (Calls.ringStage) { 1 -> getString(R.string.call_ringing); 2 -> getString(R.string.call_no_ring_sign); 3 -> getString(R.string.call_peer_busy_wait, Calls.name()); else -> getString(R.string.call_connecting) }
            Calls.State.CONNECTED -> if (Calls.held) getString(R.string.call_held_status) else getString(R.string.call_connected)
            else -> ""
        }
        if (stage.isNotEmpty() && stage != spoken) { spoken = stage; say(stage) }
        shownState = s
    }
    private var spoken = ""
    private val devices = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(a: Array<out android.media.AudioDeviceInfo>?) { render() }
        override fun onAudioDevicesRemoved(a: Array<out android.media.AudioDeviceInfo>?) { render() }
    }

    private fun updateStatus() {
        if (!::status.isInitialized) return
        status.text = when (Calls.state) {
            Calls.State.PREPARING -> getString(R.string.call_connecting)
            Calls.State.RINGING_OUT -> when (Calls.ringStage) { 1 -> getString(R.string.call_ringing); 2 -> getString(R.string.call_no_ring_sign); 3 -> getString(R.string.call_peer_busy_wait, Calls.name()); else -> getString(R.string.call_connecting) }
            Calls.State.RINGING_IN -> getString(if (Calls.video) R.string.call_incoming_video_short else R.string.call_incoming_voice_short)
            Calls.State.CONNECTING -> getString(R.string.call_connecting)
            Calls.State.CONNECTED -> when {
                Calls.held -> getString(R.string.call_held_status)
                Calls.remoteHeld -> getString(R.string.call_you_held)
                else -> formatDuration(SystemClock.elapsedRealtime() - Calls.connectedAt) + if (Calls.muted) ", " + getString(R.string.call_mic_off) else ""
            }
            else -> status.text
        }
    }

    /** 11.7: відео в цій мережі не з'єднується напряму — продовжити голосом (голос може піти через посередника). */
    private fun offerVoice(peer: String) {
        val d = android.app.AlertDialog.Builder(this).setMessage(R.string.video_voice_q)
            .setPositiveButton(R.string.video_voice) { _, _ ->
                if (Calls.active) return@setPositiveButton
                // Екран будується заново: без камери й відео, з кнопками голосового дзвінка.
                Calls.start(applicationContext, peer, false)
                recreate()
            }
            .setNegativeButton(R.string.call_end) { _, _ -> finish() }.setOnCancelListener { finish() }.create()
        try { d.show() } catch (e: Exception) { finish() }
    }

    private fun chooseRoute() {
        val r = Calls.routes(this)
        choose(getString(R.string.call_route), r.map { it.label + if (it.label == Calls.routeLabel) ", " + getString(R.string.selected) else "" }) { Calls.setRoute(this, r[it]); say(r[it].label) }
    }

    private fun replyDialog() {
        val quick = listOf(getString(R.string.call_reply_1), getString(R.string.call_reply_2), getString(R.string.call_reply_3), getString(R.string.call_reply_own))
        choose(getString(R.string.call_reply_message), quick) { i ->
            if (i < 3) Calls.replyWithMessage(quick[i])
            else askLine(getString(R.string.call_reply_message), getString(R.string.message_field), getString(R.string.send)) { t -> if (t.isNotEmpty()) Calls.replyWithMessage(t) }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() { if (Calls.state == Calls.State.RINGING_IN) moveTaskToBack(true) else super.onBackPressed() }

    companion object {
        fun formatDuration(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
        fun start(a: Activity, peer: String, video: Boolean) {
            if (Calls.active) { a.startActivity(Intent(a, CallActivity::class.java)); return }
            // Зб. 10, пункт 7: один раз перед першим дзвінком — пояснення з кнопкою «Зрозуміло».
            val m = (a.application as LastivkaApp).messenger
            if (!m.settingBool("call_explained", false)) {
                android.app.AlertDialog.Builder(a).setTitle(R.string.call_explain_title).setMessage(R.string.call_explain)
                    .setPositiveButton(R.string.understood) { _, _ -> m.setSetting("call_explained", true); start(a, peer, video) }
                    .setNegativeButton(R.string.cancel, null).show()
                return
            }
            a.startActivity(Intent(a, CallActivity::class.java).putExtra("peer", peer).putExtra("video", video))
        }
    }
}
