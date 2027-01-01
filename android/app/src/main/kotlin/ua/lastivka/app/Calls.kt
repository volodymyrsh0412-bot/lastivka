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

    @Volatile var state = State.IDLE; private set
    var peer = ""; private set
    var callId = ""; private set
    var video = false; private set
    var outgoing = false; private set
    var muted = false; private set
    var cameraOn = true; private set
    var frontCamera = true; private set
    var connectedAt = 0L; private set
    /** Чому дзвінок закінчився (текст для людини), порожньо — звичайне завершення. */
    var endText = ""; private set
    var turn = false; private set
    /** Зб. 10, 14А: 0 — з'єдную, 1 — у співрозмовника справді дзвонить, 2 — знака «дзвоню» немає. */
    var ringStage = 0; private set
    /** Людина сама вибрала, куди йде звук: тоді програма більше нічого не перемикає. */
    var manualRoute = false; private set

    val active get() = state != State.IDLE && state != State.ENDED

    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { for (l in listeners.toList()) l() }

    private lateinit var app: LastivkaApp
    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var capturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var textureHelper: SurfaceTextureHelper? = null
    var remoteVideo: VideoTrack? = null; private set
    private var remoteSdp = ""
    private var ring: android.media.Ringtone? = null
    private var proximityLock: PowerManager.WakeLock? = null

    fun eglContext(): EglBase.Context? = egl?.eglBaseContext

    /** Зб. 10: акаунт, з якого йде або на який прийшов дзвінок. */
    @Volatile private var cm: ua.lastivka.core.Messenger? = null
    private val msgr: ua.lastivka.core.Messenger get() = cm ?: app.messenger

    fun init(a: LastivkaApp, m: ua.lastivka.core.Messenger) {
        app = a
        m.addListener { e ->
            when (e) {
                is Event.CallOffer -> main.post { onOffer(e, m) }
                is Event.CallAnswer -> main.post { if (cm === m) onAnswer(e) }
                is Event.CallEnded -> main.post { if (cm === m) onRemoteEnd(e) }
                is Event.CallRinging -> main.post { if (cm === m) onPeerRinging(e) }
                else -> {}
            }
        }
    }

    /** Зб. 10, 14Б: модуль звуку WebRTC (AudioTrack і AudioRecord усередині). Після кожного дзвінка звільняється, на новий — новий. */
    private var adm: JavaAudioDeviceModule? = null
    /** Створення і звільнення WebRTC не йдуть одночасно (скасований дзвінок ще готується у фоні). */
    private val rtcLock = Any()
    private var rtcInit = false

    private fun ensureFactory(ctx: Context): PeerConnectionFactory {
        factory?.let { return it }
        if (!rtcInit) { PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions()); rtcInit = true }
        // Старий EglBase звільняємо лише тут, перед новим дзвінком: екран минулого дзвінка вже закрито.
        try { egl?.release() } catch (ex: Exception) { }
        val e = EglBase.create()
        egl = e
        val a = JavaAudioDeviceModule.builder(ctx.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true).createAudioDeviceModule()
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

    /** Номер спроби: якщо людина завершила дзвінок, поки він готувався, стара спроба далі не йде (зб. 10). */
    @Volatile private var attempt = 0

    fun start(ctx: Context, to: String, withVideo: Boolean) {
        if (active) return
        reset(); peer = to; video = withVideo; outgoing = true; state = State.PREPARING; cameraOn = withVideo; cm = app.messenger
        val my = ++attempt
        fun still() = attempt == my && state == State.PREPARING
        changed(); started(ctx)
        app.bg {
            try {
                if (!still()) return@bg
                createPc(ctx, my)
                if (!still()) return@bg
                pc!!.createOffer(sdpCreate { offer ->
                    if (!still()) return@sdpCreate
                    pc?.setLocalDescription(sdpSet { gatherThen { local ->
                        app.bg {
                            try {
                                // Перевірка перед startCall: завершили під час підготовки — нікому не дзвонимо.
                                if (!still()) return@bg
                                val id = msgr.startCall(peer, local, video)
                                // І після: якщо завершили, поки запит ішов, — одразу кладемо слухавку в того, кому дзвонили.
                                if (!still()) { msgr.endCall(to, id, "cancelled"); return@bg }
                                callId = id
                                state = State.RINGING_OUT; changed()
                                // Ніхто не відповів за 45 секунд — кладемо слухавку.
                                main.postDelayed(timeoutOut, 45_000)
                                // Знака «дзвоню» немає 8 секунд — кажемо чесно, що телефон співрозмовника поки не відповідає.
                                main.postDelayed(noRingSign, 8_000)
                            } catch (ex: Exception) { fail(app.getString(R.string.call_failed_send)) }
                        }
                    } }, offer)
                }, MediaConstraints())
            } catch (ex: Throwable) { fail(app.getString(R.string.call_failed_start)) }
        }
    }

    private val noRingSign = Runnable { if (state == State.RINGING_OUT && ringStage == 0) { ringStage = 2; changed() } }

    private fun onPeerRinging(e: Event.CallRinging) {
        if (e.callId != callId || state != State.RINGING_OUT || ringStage == 1) return
        main.removeCallbacks(noRingSign)
        ringStage = 1; changed()
        Tones.ringback()
    }

    private val timeoutOut = Runnable { if (state == State.RINGING_OUT) finish("timeout", app.getString(R.string.call_no_answer)) }
    private val timeoutIn = Runnable { if (state == State.RINGING_IN) { CallNotifier.missed(app, name()); finish("timeout", "") } }

    private fun onAnswer(e: Event.CallAnswer) {
        if (e.callId != callId || state != State.RINGING_OUT) return
        main.removeCallbacks(timeoutOut); main.removeCallbacks(noRingSign)
        Tones.stop()
        state = State.CONNECTING; changed()
        pc?.setRemoteDescription(sdpSet {}, SessionDescription(SessionDescription.Type.ANSWER, e.sdp))
        main.postDelayed(connectTimeout, 25_000)
    }

    // ------------------------------------------------------------ вхідний

    private fun onOffer(e: Event.CallOffer, m: ua.lastivka.core.Messenger) {
        if (active || phoneBusy(app)) { app.bg { m.endCall(e.peer, e.callId, "busy") }; return }
        cm = m
        attempt++
        reset(); peer = e.peer; callId = e.callId; video = e.video; outgoing = false; remoteSdp = e.sdp; cameraOn = e.video
        state = State.RINGING_IN; changed()
        // Зб. 10: телефон спить з вимкненим екраном — тримаємо процесор, поки дзвонить, щоб мелодія і таймер спрацювали.
        try { app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lastivka:ring")?.acquire(55_000) } catch (e: Exception) { }
        main.postDelayed(timeoutIn, 50_000)
        val quiet = Notifier(app).quietNow(m)
        CallNotifier.incoming(app, quiet)
        // Програма відкрита — одразу екран дзвінка (сповіщення на весь екран Android показує лише при вимкненому екрані).
        if (app.inForeground) try { app.startActivity(Intent(app, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
        startSession()
        if (!quiet) startRinging()
        // Зб. 10, 14А: знак «дзвоню» тому, хто дзвонить (навіть у «Не турбувати»: дзвінок показано, хоч і без звуку).
        app.bg { try { m.callRinging(e.peer, e.callId) } catch (ex: Exception) { } }
    }

    fun accept(ctx: Context) {
        if (state != State.RINGING_IN) return
        stopRinging(); main.removeCallbacks(timeoutIn); CallNotifier.cancel(app)
        state = State.CONNECTING; changed(); started(ctx)
        val my = attempt
        app.bg {
            try {
                if (attempt != my) return@bg
                createPc(ctx, my)
                pc!!.setRemoteDescription(sdpSet {
                    pc?.createAnswer(sdpCreate { answer ->
                        pc?.setLocalDescription(sdpSet { gatherThen { local ->
                            app.bg { try { msgr.answerCall(peer, callId, local) } catch (ex: Exception) { fail(app.getString(R.string.call_failed_send)) } }
                        } }, answer)
                    }, MediaConstraints())
                }, SessionDescription(SessionDescription.Type.OFFER, remoteSdp))
                main.postDelayed(connectTimeout, 25_000)
            } catch (ex: Throwable) { fail(app.getString(R.string.call_failed_start)) }
        }
    }

    fun reject() { if (state == State.RINGING_IN) finish("rejected", "") }

    /** «Відповісти повідомленням»: коротка відповідь і відхилити дзвінок. */
    fun replyWithMessage(text: String) {
        val to = peer
        reject()
        app.bg { msgr.sendText(to, text) }
    }

    private fun onRemoteEnd(e: Event.CallEnded) {
        if (e.callId != callId || !active) return
        if (outgoing && state == State.RINGING_OUT && (e.reason == "busy" || e.reason == "rejected")) endTone = "busy"
        val text = when (e.reason) {
            "rejected" -> app.getString(R.string.call_rejected_by, name())
            "busy" -> app.getString(R.string.call_busy, name())
            "not_allowed" -> app.getString(R.string.call_not_allowed, name())
            "failed" -> app.getString(R.string.call_failed_connect)
            else -> if (state == State.RINGING_IN) app.getString(R.string.call_missed_from, name()) else ""
        }
        if (state == State.RINGING_IN) CallNotifier.missed(app, name())
        cleanup(text)
    }

    // ------------------------------------------------------------ під час дзвінка

    fun hangUp() { if (active) finish(if (state == State.CONNECTED || state == State.CONNECTING) "ended" else "cancelled", "") }

    fun toggleMute() { muted = !muted; audioTrack?.setEnabled(!muted); changed() }

    fun toggleCamera() {
        if (!video) return
        cameraOn = !cameraOn; videoTrack?.setEnabled(cameraOn)
        try { if (cameraOn) capturer?.startCapture(640, 480, 24) else capturer?.stopCapture() } catch (e: Exception) { }
        changed()
    }

    fun flipCamera() { capturer?.switchCamera(null); frontCamera = !frontCamera; changed() }

    fun name(): String = try { msgr.chatTitle(peer) } catch (e: Exception) { "" }
    /** Зб. 10: на який акаунт дзвінок (порожньо, якщо акаунт один). */
    fun accountName(): String = try { if (!app.multi) "" else app.slots.firstOrNull { app.slotReady(it) && app.messengerFor(it) === msgr }?.let { app.accountName(it) } ?: "" } catch (e: Exception) { "" }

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
            if (target != null) am.setCommunicationDevice(target) else am.clearCommunicationDevice()
        } else {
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

    /** Вибір людини (кнопки «Динамік», «Звук через…», Ніка): після нього програма сама не перемикає. */
    fun setRoute(ctx: Context, r: Route) { manualRoute = true; applyRoute(ctx, r) }

    /** Біля вуха екран гасне (лише коли звук іде в слухавку телефона, без відео). */
    private fun updateProximity(ctx: Context) {
        val want = active && !video && !speakerOn && routeLabel.let { it.isEmpty() || it == ctx.getString(R.string.call_route_phone) }
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        if (want && proximityLock == null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "lastivka:call").also { it.acquire(4 * 60 * 60 * 1000L) }
        } else if (!want) { proximityLock?.let { if (it.isHeld) it.release() }; proximityLock = null }
    }

    // ------------------------------------------------------------ WebRTC

    /** Зб. 11: яка служба посередника видана (cloudflare, metered) і чому немає жодної (limit, error, none). */
    var turnProvider = ""; private set
    var turnReason = ""; private set
    @Volatile private var relayBytes = 0L
    private var lowered = false

    private fun iceServers(): List<PeerConnection.IceServer> {
        val j = msgr.iceServers()
        turn = j.optBoolean("turn")
        turnProvider = j.optString("provider"); turnReason = j.optString("turn_reason")
        try { msgr.setSetting("turn_ok", turn) } catch (e: Exception) { }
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

    private fun createPc(ctx: Context, my: Int) {
        val servers = iceServers()   // мережа — поза замком, щоб завершення дзвінка не чекало на неї
        synchronized(rtcLock) {
            if (attempt != my || !active) throw IllegalStateException("cancelled")
            createPcLocked(ctx, my, servers)
        }
    }

    private fun createPcLocked(ctx: Context, my: Int, servers: List<PeerConnection.IceServer>) {
        val f = ensureFactory(ctx)
        val cfg = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            // Зб. 10, пункт 7: «Приховувати мою інтернет-адресу» — лише через посередника, прямого з'єднання немає.
            if (turn && msgr.settingBool("call_hide_ip", false)) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        pc = f.createPeerConnection(cfg, observer) ?: throw IllegalStateException("peer connection")
        audioSource = f.createAudioSource(MediaConstraints())
        audioTrack = f.createAudioTrack("a0", audioSource).also { pc!!.addTrack(it, listOf("s0")) }
        if (video) startCamera(ctx, f)
        // Зб. 10, 14Б: режим звуку і вихід — лише в головному потоці і лише якщо це той самий дзвінок і він ще триває.
        // Інакше (дзвінок уже завершили) режим застрягав би в «розмові» і звук лишався тихим.
        main.post { if (attempt == my && active) setupAudio(ctx) }
    }

    // ------------------------------------------------------------ звук дзвінка: режим, фокус, динамік для диктора

    private var focus: android.media.AudioFocusRequest? = null
    private var prox: android.hardware.SensorEventListener? = null
    private var near = false

    private fun headsetRoute(ctx: Context): Route? = routes(ctx).firstOrNull { it.id >= 0 }
    /** Зб. 11: «Звук через…» потрібен лише з навушниками чи Bluetooth. */
    fun hasHeadset(ctx: Context) = headsetRoute(ctx) != null

    private fun setupAudio(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        app.getSharedPreferences("calls", Context.MODE_PRIVATE).edit().putBoolean("audio_busy", true).apply()
        try {
            focus = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { }.build().also { am.requestAudioFocus(it) }
        } catch (e: Exception) { }
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        manualRoute = false
        val r = routes(ctx)
        val head = headsetRoute(ctx)
        // Зб. 10, 14В: навушники — туди; відео, «Починати дзвінок через динамік» або працює диктор — динамік; інакше слухавка.
        val toSpeaker = head == null && (video || msgr.settingBool("call_start_speaker", false) || readerOn(ctx))
        applyRoute(ctx, head ?: r.first { it.id == if (toSpeaker) -2 else -1 })
        if (head == null && !video && toSpeaker) watchEar(ctx)
    }

    private fun readerOn(ctx: Context) = ctx.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    /** Піднесли до вуха — слухавка, забрали від вуха — динамік. Лише поки людина сама нічого не вибирала. */
    private fun watchEar(ctx: Context) {
        val sm = ctx.getSystemService(android.hardware.SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY) ?: return
        val far = Runnable { if (active && !manualRoute && !near && headsetRoute(ctx) == null) applyRoute(ctx, routes(ctx).first { it.id == -2 }) }
        prox = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                val n = e.values[0] < minOf(5f, sensor.maximumRange)
                if (n == near) return
                near = n
                if (!active || manualRoute || headsetRoute(ctx) != null) return
                main.removeCallbacks(far)
                if (n) applyRoute(ctx, routes(ctx).first { it.id == -1 }) else main.postDelayed(far, 700)
            }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        }.also { sm.registerListener(it, sensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL, main) }
    }

    /** Закрити з'єднання, модуль звуку WebRTC (його AudioTrack і AudioRecord) і фабрику. Наступний дзвінок створить нові. */
    fun releaseRtc() = synchronized(rtcLock) {
        try { pc?.close(); pc?.dispose() } catch (e: Exception) { }
        try { audioSource?.dispose() } catch (e: Exception) { }
        capturer = null; videoSource = null; textureHelper = null; pc = null; audioSource = null; audioTrack = null; videoTrack = null; remoteVideo = null
        try { factory?.dispose() } catch (e: Exception) { }
        factory = null
        try { adm?.release() } catch (e: Exception) { }
        adm = null
    }

    /** Звичайний режим і звичайний вихід звуку. Кличеться після кожного кінця дзвінка і після запуску, якщо програма впала під час дзвінка. */
    fun restoreAudio(ctx: Context) {
        prox?.let { ctx.getSystemService(android.hardware.SensorManager::class.java)?.unregisterListener(it) }; prox = null; near = false
        val am = ctx.getSystemService(AudioManager::class.java)
        Tones.release()
        resetAudio(am)
        try { focus?.let { am?.abandonAudioFocusRequest(it) } } catch (e: Exception) { }
        focus = null
        // Деякі телефони (за словами власника — Samsung A25) лишають режим «розмова». Через секунду перевіряємо ще раз.
        main.postDelayed({
            if (!active && am != null && am.mode != AudioManager.MODE_NORMAL && am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_RINGTONE) {
                android.util.Log.i("LastivkaAudio", "again mode=${am.mode}")
                resetAudio(am)
                val pr = ctx.getSharedPreferences("calls", Context.MODE_PRIVATE)
                pr.edit().putInt("audio_again", pr.getInt("audio_again", 0) + 1).apply()
                android.util.Log.i("LastivkaAudio", "after-again ${audioState(am)}")
            }
        }, 1000)
        ctx.getSharedPreferences("calls", Context.MODE_PRIVATE).edit().putBoolean("audio_busy", false).apply()
        // Для перевірок на віртуальному телефоні: який режим звуку насправді після дзвінка (0 — звичайний).
        try { android.util.Log.i("LastivkaAudio", audioState(am)) } catch (e: Exception) { }
    }

    /** Усе, що дзвінок міг змінити в звуці телефона: вихід, динамік, Bluetooth, режим. Не чіпає справжню телефонну розмову. */
    private fun resetAudio(am: AudioManager?) {
        am ?: return
        try { if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() } catch (e: Exception) { }
        @Suppress("DEPRECATION") try { am.stopBluetoothSco(); am.isBluetoothScoOn = false } catch (e: Exception) { }
        @Suppress("DEPRECATION") try { am.isSpeakerphoneOn = false } catch (e: Exception) { }
        try { if (am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_RINGTONE) am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
    }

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
        restoreAudio(ctx)
        return audioState(ctx.getSystemService(AudioManager::class.java))
    }

    /** Програма впала під час дзвінка: після запуску повертаємо звичайний звук. */
    fun recoverAfterCrash(ctx: Context) {
        if (active) return
        if (ctx.getSharedPreferences("calls", Context.MODE_PRIVATE).getBoolean("audio_busy", false)) restoreAudio(ctx)
    }

    private fun startCamera(ctx: Context, f: PeerConnectionFactory) {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { cameraOn = false; return }
        val en = if (Camera2Enumerator.isSupported(ctx)) Camera2Enumerator(ctx) else Camera1Enumerator(true)
        val name = en.deviceNames.firstOrNull { en.isFrontFacing(it) } ?: en.deviceNames.firstOrNull() ?: run { cameraOn = false; return }
        frontCamera = en.isFrontFacing(name)
        val cap = en.createCapturer(name, null) ?: run { cameraOn = false; return }
        val helper = SurfaceTextureHelper.create("lastivka-camera", egl!!.eglBaseContext)
        val src = f.createVideoSource(false)
        cap.initialize(helper, ctx.applicationContext, src.capturerObserver)
        cap.startCapture(640, 480, 24)
        capturer = cap; textureHelper = helper; videoSource = src
        videoTrack = f.createVideoTrack("v0", src).also { pc!!.addTrack(it, listOf("s0")) }
    }

    fun attachLocal(r: SurfaceViewRenderer) { videoTrack?.addSink(r) }
    fun detachLocal(r: SurfaceViewRenderer) { videoTrack?.removeSink(r) }
    fun attachRemote(r: SurfaceViewRenderer) { remoteVideo?.addSink(r) }
    fun detachRemote(r: SurfaceViewRenderer) { remoteVideo?.removeSink(r) }

    /** Чекає, поки зберуться всі кандидати (до 6 секунд), і віддає повний опис: так вистачає одного повідомлення. */
    private var gatherDone: ((String) -> Unit)? = null
    private fun gatherThen(done: (String) -> Unit) {
        val p = pc ?: return
        if (p.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) { done(p.localDescription.description); return }
        gatherDone = done
        main.postDelayed({ flushGather() }, 6_000)
    }
    private fun flushGather() {
        val d = gatherDone ?: return
        gatherDone = null
        pc?.localDescription?.description?.let { d(it) }
    }

    private val connectTimeout = Runnable { if (state == State.CONNECTING) finish("failed", failText()) }
    private val disconnectTimeout = Runnable { if (state == State.CONNECTED && pc?.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) finish("failed", failText()) }

    private fun failText() = app.getString(when {
        turn -> R.string.call_failed_connect
        turnReason == "limit" -> R.string.call_failed_turn_limit
        else -> R.string.call_failed_no_turn
    })

    /**
     * Зб. 11, пункт 3: раз на 10 секунд дивимося, чи йде розмова через посередника. Якщо так — рахуємо байти
     * (для ліміту гігабайтів) і для відео зменшуємо якість.
     */
    private val statsTick = object : Runnable {
        override fun run() {
            val p = pc ?: return
            if (state != State.CONNECTED) return
            try {
                p.getStats { report ->
                    val map = report.statsMap
                    val pair = map.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId")?.let { map[it as String] }
                        ?: map.values.firstOrNull { it.type == "candidate-pair" && it.members["state"] == "succeeded" && it.members["nominated"] == true }
                    if (pair != null) {
                        fun type(id: Any?) = map[id as? String ?: ""]?.members?.get("candidateType") as? String
                        val relay = type(pair.members["localCandidateId"]) == "relay" || type(pair.members["remoteCandidateId"]) == "relay"
                        if (relay) {
                            relayBytes = ((pair.members["bytesSent"] as? Number)?.toLong() ?: 0) + ((pair.members["bytesReceived"] as? Number)?.toLong() ?: 0)
                            if (video && !lowered) main.post { lowerVideo() }
                        }
                    }
                }
            } catch (e: Exception) { }
            main.postDelayed(this, 10_000)
        }
    }

    /** Відео через посередника: 320×240, 15 кадрів, до 300 кбіт/с — менше гігабайтів і стійкіше. */
    private fun lowerVideo() {
        if (lowered || !active) return
        lowered = true
        try { capturer?.changeCaptureFormat(320, 240, 15) } catch (e: Exception) { }
        try {
            pc?.senders?.firstOrNull { it.track()?.kind() == "video" }?.let { snd ->
                val prm = snd.parameters
                for (enc in prm.encodings) enc.maxBitrateBps = 300_000
                snd.parameters = prm
            }
        } catch (e: Exception) { }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) main.post { flushGather() }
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
            if (track is VideoTrack) { remoteVideo = track; changed() }
        }
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
            main.post {
                when (s) {
                    PeerConnection.PeerConnectionState.CONNECTED -> if (state == State.CONNECTING || state == State.CONNECTED) {
                        main.removeCallbacks(connectTimeout); main.removeCallbacks(disconnectTimeout)
                        if (state != State.CONNECTED) {
                            state = State.CONNECTED; connectedAt = SystemClock.elapsedRealtime(); app.bg { msgr.callConnected(callId) }
                            main.postDelayed(statsTick, 3_000)
                            // Зб. 10, 14А: відповіли — короткий сигнал і вібрація.
                            if (outgoing) { Tones.answered(); try { app.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(70, 120)) } catch (e: Exception) { } }
                        }
                        changed()
                    }
                    PeerConnection.PeerConnectionState.DISCONNECTED -> main.postDelayed(disconnectTimeout, 10_000)
                    PeerConnection.PeerConnectionState.FAILED -> if (active) finish("failed", failText())
                    else -> {}
                }
            }
        }
    }

    private fun sdpCreate(onCreate: (SessionDescription) -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = onCreate(d)
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) { fail(app.getString(R.string.call_failed_start)) }
        override fun onSetFailure(e: String?) {}
    }

    private fun sdpSet(onSet: () -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) {}
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) { fail(app.getString(R.string.call_failed_start)) }
    }

    private fun fail(text: String) = main.post { if (active) finish("failed", text) }

    // ------------------------------------------------------------ MediaSession: подвійний дотик двома пальцями, кнопка навушників

    private var session: android.media.session.MediaSession? = null

    /**
     * Зб. 11: поки дзвонить або триває розмова, активна сесія «грає». Диктор (подвійний дотик двома пальцями — «Грати/Пауза»)
     * і кнопка навушників приходять сюди: дзвонить — прийняти, розмова — завершити.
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

    /** Те, що робить «Грати/Пауза» під час дзвінка. Для перевірок теж кличеться напряму. */
    fun mediaKey() {
        main.post {
            when {
                state == State.RINGING_IN -> {
                    if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && (!video || app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)) accept(app)
                    else try { app.startActivity(Intent(app, CallActivity::class.java).putExtra("accept", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
                }
                active -> hangUp()
            }
        }
    }

    private fun stopSession() { try { session?.isActive = false; session?.release() } catch (e: Exception) { }; session = null }

    // ------------------------------------------------------------ початок і кінець

    private fun started(ctx: Context) {
        VoicePlayer.pause()
        startSession()
        try { Nika.event(ctx, "call", true) } catch (e: Exception) { }
        CallService.start(ctx)
    }

    private fun finish(reason: String, text: String) {
        attempt++
        val p = peer; val id = callId
        if (id.isNotEmpty()) app.bg { msgr.endCall(p, id, reason) }
        cleanup(text)
    }

    /** Який сигнал грати при кінці: busy — короткі гудки; end — окремий сигнал завершення. */
    private var endTone = ""

    private fun cleanup(text: String) {
        val wasActive = active
        attempt++
        // Сигнал у той самий вихід, куди йшла розмова: режим повертаємо після сигналу.
        val hadAudio = state != State.RINGING_IN && state != State.IDLE && state != State.ENDED
        val tone = if (!hadAudio) "" else endTone.ifEmpty { "end" }
        endTone = ""
        Tones.stop()
        main.removeCallbacks(noRingSign)
        endText = text
        state = State.ENDED
        main.removeCallbacks(timeoutOut); main.removeCallbacks(timeoutIn); main.removeCallbacks(connectTimeout); main.removeCallbacks(disconnectTimeout)
        stopRinging(); CallNotifier.cancel(app); stopSession()
        main.removeCallbacks(statsTick)
        // Скільки пройшло через посередника — серверу, щоб не перевищити безкоштовний ліміт.
        val used = relayBytes; val prov = turnProvider; val reporter = msgr
        if (used > 0 && prov.isNotEmpty()) app.bg { reporter.reportTurnUsage(prov, used) }
        relayBytes = 0; lowered = false
        gatherDone = null
        try { capturer?.stopCapture() } catch (e: Exception) { }
        try { capturer?.dispose() } catch (e: Exception) { }
        try { videoSource?.dispose() } catch (e: Exception) { }
        try { textureHelper?.dispose() } catch (e: Exception) { }
        releaseRtc()
        val wait = when (tone) { "busy" -> Tones.busy(); "end" -> Tones.ended(); else -> 0 }
        if (wait == 0) restoreAudio(app)
        else {
            val my = attempt
            // Після сигналу — звичайний режим, якщо за цей час не почався новий дзвінок (тоді режимом керує він).
            main.postDelayed({ if (attempt == my || !active) restoreAudio(app) }, wait + 150L)
        }
        updateProximity(app)
        CallService.stop(app)
        if (wasActive) try { Nika.event(app, "call", false) } catch (e: Exception) { }
        changed()
    }

    private fun reset() {
        muted = false; cameraOn = true; frontCamera = true; connectedAt = 0; endText = ""; routeLabel = ""; callId = ""; remoteSdp = ""
        ringStage = 0; manualRoute = false; endTone = ""
    }

    /** Лише для знімків екрана в тестах: стан без справжнього з'єднання. */
    internal fun preview(s: State, who: String, withVideo: Boolean, a: LastivkaApp) {
        app = a; peer = who; video = withVideo; state = s; outgoing = s == State.RINGING_OUT
        if (s == State.CONNECTED) connectedAt = SystemClock.elapsedRealtime() - 83_000
    }

    /** Після показу кінця екран дзвінка кличе це, щоб наступний дзвінок почався з чистого стану. */
    fun clearEnded() { if (state == State.ENDED) { state = State.IDLE; changed() } }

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
            // Зб. 10: мелодія з «Мелодії» → «Дзвінки»; «Без звуку» — лише вібрація.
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

    /** Пропущений дзвінок: звичайне тихе сповіщення. */
    fun missed(ctx: Context, name: String) {
        channel(ctx)
        val n = Notification.Builder(ctx, CH_CALLS).setSmallIcon(R.drawable.ic_call).setContentTitle(ctx.getString(R.string.call_missed_from, name))
            .setContentIntent(PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java).putExtra("tab", 1), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
        ctx.getSystemService(NotificationManager::class.java)!!.notify(ID + 1, n)
    }
}

class CallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) { if (intent.action == "reject") Calls.reject() else if (intent.action == "end") Calls.hangUp() }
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
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val camera = Calls.video && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                startForeground(8, n, 0x80 /* microphone */ or (if (camera) 0x40 /* camera */ else 0))
            } else startForeground(8, n)
        } catch (e: Exception) { /* телефон не дозволив — розмова йде, поки відкритий екран дзвінка */ }
        // Дзвінок завершили ще до запуску служби: тепер, після startForeground(), можна зупинитися (зб. 10, 12А).
        if (Fg.takeStop(CallService::class.java) || !Calls.active) { stopForeground(true); stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        Fg.destroyed(CallService::class.java)
        // Телефон зупинив службу під час дзвінка — завершуємо його чесно і повертаємо звичайний звук.
        if (Calls.active) try { Calls.hangUp() } catch (e: Exception) { }
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context) { Fg.start(ctx, CallService::class.java, Intent(ctx, CallService::class.java)) }
        fun stop(ctx: Context) { Fg.stop(ctx, CallService::class.java) }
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
        col.addView(nameView); col.addView(status)
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        grid = GridLayout(this).apply { columnCount = 3 }
        col.addView(grid, LinearLayout.LayoutParams(-1, -2))
        // «Завершити» — окремо внизу на всю ширину, завжди на тому самому місці.
        endBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
    private fun setCell(key: String, text: String, on: Boolean? = null) {
        val c = cells[key] ?: return
        val white = 0xFFFFFFFF.toInt()
        val danger = c.box.tag == true
        val desc = text + when (on) { true -> ", " + getString(R.string.state_on); false -> ", " + getString(R.string.state_off); null -> "" }
        if (c.label.text.toString() != text) c.label.text = text
        if (c.box.contentDescription?.toString() != desc) c.box.contentDescription = desc
        val color = if (danger) 0xFFC62828.toInt() else if (on == true) 0xFF3D6FB6.toInt() else 0x33FFFFFF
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
            status.postDelayed({ if (!isFinishing) finish() }, if (Calls.endText.isEmpty()) 1200 else 3500)
            shownState = s
            return
        }
        // Склад кнопок будується лише тоді, коли міняється вид: «дзвонить» або «розмова» (з відео чи без).
        // Далі міняється тільки стан кнопок на тих самих місцях.
        val head = Calls.hasHeadset(this)
        val key = if (s == Calls.State.RINGING_IN) "in" else (if (Calls.video) "talk-video" else "talk") + if (head) "-head" else ""
        if (key != layoutKey) {
            grid.removeAllViews(); endBox.removeAllViews(); cells.clear(); layoutKey = key
            if (s == Calls.State.RINGING_IN) {
                grid.addView(cell("reject", R.drawable.ic_call_end, danger = true) { Calls.reject() })
                grid.addView(cell("reply", R.drawable.ic_chat) { replyDialog() })
                grid.addView(cell("accept", R.drawable.ic_call) { acceptWithPermission() })
            } else {
                // «Динамік, увімкнено/вимкнено»: подвійний дотик одразу перемикає, без списку.
                grid.addView(cell("speaker", R.drawable.ic_volume_up) { Calls.toggleSpeaker(this) })
                grid.addView(cell("mute", R.drawable.ic_mic_off) { Calls.toggleMute(); say(getString(if (Calls.muted) R.string.call_mic_off else R.string.call_mic_on)) })
                if (head) grid.addView(cell("route", R.drawable.ic_headset) { chooseRoute() })
                if (Calls.video) {
                    grid.addView(cell("camera", R.drawable.ic_videocam) { Calls.toggleCamera() })
                    grid.addView(cell("flip", R.drawable.ic_flip_camera) { Calls.flipCamera(); say(getString(if (Calls.frontCamera) R.string.call_front else R.string.call_back)) })
                }
                endBox.addView(cell("end", R.drawable.ic_call_end, danger = true) { Calls.hangUp() }.apply { layoutParams = LinearLayout.LayoutParams(-1, ui.dp(96)).apply { setMargins(ui.dp(6), ui.dp(12), ui.dp(6), 0) } })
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
            setCell("speaker", getString(R.string.call_speaker), Calls.speakerOn)
            setCell("mute", getString(R.string.call_mute), Calls.muted)
            if (head) setCell("route", if (Calls.routeLabel.isEmpty()) getString(R.string.call_route) else getString(R.string.call_route_now, Calls.routeLabel))
            if (Calls.video) { setCell("camera", getString(R.string.call_camera), Calls.cameraOn); setCell("flip", getString(R.string.call_flip)) }
            setCell("end", getString(R.string.call_end))
        }
        // Самі оголошуються лише зміни стану: «З'єдную», «Дзвонить», «Телефон співрозмовника поки не відповідає», «З'єднано».
        val stage = when (s) {
            Calls.State.PREPARING, Calls.State.CONNECTING -> getString(R.string.call_connecting)
            Calls.State.RINGING_OUT -> getString(when (Calls.ringStage) { 1 -> R.string.call_ringing; 2 -> R.string.call_no_ring_sign; else -> R.string.call_connecting })
            Calls.State.CONNECTED -> getString(R.string.call_connected)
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
            Calls.State.RINGING_OUT -> getString(when (Calls.ringStage) { 1 -> R.string.call_ringing; 2 -> R.string.call_no_ring_sign; else -> R.string.call_connecting })
            Calls.State.RINGING_IN -> getString(if (Calls.video) R.string.call_incoming_video_short else R.string.call_incoming_voice_short)
            Calls.State.CONNECTING -> getString(R.string.call_connecting)
            Calls.State.CONNECTED -> formatDuration(SystemClock.elapsedRealtime() - Calls.connectedAt) + if (Calls.muted) ", " + getString(R.string.call_mic_off) else ""
            else -> status.text
        }
    }

    private fun chooseRoute() {
        val r = Calls.routes(this)
        choose(getString(R.string.call_route), r.map { it.label }) { Calls.setRoute(this, r[it]); say(r[it].label) }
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
