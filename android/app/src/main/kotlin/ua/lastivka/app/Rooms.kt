package ua.lastivka.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import ua.lastivka.core.Event
import ua.lastivka.core.Messenger
import ua.lastivka.core.Rooms
import java.nio.ByteBuffer

/**
 * Завдання 12: голос у кімнаті «Вітальні».
 *
 * Кожен телефон з'єднаний з кожним напряму (до чотирьох людей — до трьох з'єднань), без сервера-змішувача.
 * Посередник (TURN) — лише для голосу і лише коли напряму не вийшло, з тими самими лімітами, що й у дзвінках.
 * Сигнали з'єднання йдуть зашифрованими (Olm) через кімнату; сервер перевіряє, що обидва в ній.
 * Пропозицію надсилає той, у кого менший id.
 *
 * Звук (14, розділ 13): своя фабрика WebRTC (RoomAudio), голоси людей — звичайний звук, мікрофон — звичайне джерело.
 * Режим «розмова» (MODE_IN_COMMUNICATION) НЕ вмикається (виняток — мікрофон навушників Bluetooth, поки він працює),
 * тому диктор, радіо й музика звучать як завжди, скільки б людей не зайшло. Відлуння прибирає програмний фільтр WebRTC.
 * Поки мікрофон вимкнено, запис узагалі зупинено (setAudioRecording(false)), тож мікрофон не зайнятий.
 */
object RoomVoice {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: LastivkaApp

    var roomId: String? = null; private set
    var m: Messenger? = null; private set
    val active get() = roomId != null

    /** Мікрофон відкритий (утримують «Говорити» або увімкнено «Трансляцію»). */
    var micOpen = false; private set
    var holding = false; private set
    var broadcast = false; private set
    var away = false; private set
    /** Іде дзвінок Ластівки або звичайний телефонний — кімната приглушена, мікрофон вимкнено. */
    var interrupted = false; private set

    class Peer(val id: String) {
        var pc: PeerConnection? = null
        var state: DataChannel? = null
        var music: DataChannel? = null
        var track: AudioTrack? = null
        var mic = false
        var away = false
        var gain = 100
        var connected = false
        var gen = 0
        var saidLost = false
        var relayBytes = 0L
        var provider = ""
        var gathering: Runnable? = null
        var retry: Runnable? = null
    }
    val peers = LinkedHashMap<String, Peer>()

    private var source: AudioSource? = null
    private var local: AudioTrack? = null
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { for (l in listeners.toList()) try { l() } catch (e: Exception) { } }

    private var evListener: ((Event) -> Unit)? = null
    private val heartbeat = object : Runnable {
        override fun run() { val id = roomId ?: return; ping(id); main.postDelayed(this, 60_000) }
    }
    private val watch = object : Runnable {
        override fun run() { if (!active) return; checkInterrupt(); main.postDelayed(this, 1_000) }
    }

    fun init(a: LastivkaApp) { app = a }

    // ------------------------------------------------------------ вхід і вихід

    /** Увійти: попередня кімната (якщо була) покидається. Мікрофон — як у налаштуванні «Коли заходжу». */
    fun enter(ctx: Context, mm: Messenger, id: String) {
        if (!::app.isInitialized) app = ctx.applicationContext as LastivkaApp
        if (roomId == id && m === mm) { changed(); return }
        // 14: перехід з кімнати в кімнату — сервер уже пересадив людину, тож «вийти в коридор» не надсилаємо.
        if (active) leave(ctx, toCorridor = false)
        roomId = id; m = mm
        micOpen = false; holding = false; broadcast = false; away = false; interrupted = false
        RoomSpeech.begin(mm)
        RoomPrefs.setLastRoom(app, id)
        val l: (Event) -> Unit = { e -> main.post { onEvent(mm, e) } }
        evListener = l; mm.addListener(l)
        RoomService.start(app)
        app.bg {
            try {
                val f = RoomAudio.factory(app)
                synchronized(this) {
                    if (roomId != id) return@synchronized
                    source = f.createAudioSource(MediaConstraints())
                    local = f.createAudioTrack("room-mic", source).also { it.setEnabled(false) }
                }
            } catch (e: Exception) { }
            try { mm.rooms.refresh(id) } catch (e: Exception) { }
            main.post { if (roomId == id) { ping(id, first = true); main.postDelayed(heartbeat, 60_000); main.postDelayed(watch, 1_000) } }
        }
        headphonesHint(ctx)
        deviceWatch(true)
        voiceModeChanged()
        RoomMusic.onEnter(app, mm, id)
        Nika.event(app, "room", true)
        if (RoomPrefs.broadcastOnEnter(mm, id)) main.postDelayed({ if (roomId == id && !broadcast) toggleBroadcast() }, 1500)
        changed()
    }

    /**
     * Вийти в коридор. Звук телефона повертається тим самим кодом, що й після дзвінка.
     * toCorridor = false — людина переходить в іншу кімнату (або сервер уже вивів її сам): серверу нічого не кажемо.
     */
    fun leave(ctx: Context, toCorridor: Boolean = true) {
        val id = roomId ?: return
        val mm = m
        Nika.event(app, "room_talk", false)
        main.removeCallbacks(heartbeat); main.removeCallbacks(watch)
        evListener?.let { mm?.removeListener(it) }; evListener = null
        roomId = null; m = null
        micOpen = false; holding = false; broadcast = false; interrupted = false
        RoomMusic.onLeave(app, mm, id)
        deviceWatch(false)
        Speak.clear(); RoomSpeech.release()
        val list = peers.values.toList(); peers.clear()
        app.bg {
            for (p in list) closePeer(p, report = true)
            synchronized(this) {
                try { local?.dispose() } catch (e: Exception) { }
                try { source?.dispose() } catch (e: Exception) { }
                local = null; source = null
            }
            RoomAudio.release()
            if (toCorridor) try { mm?.rooms?.here(id, false) } catch (e: Exception) { }
        }
        RoomPrefs.setLastRoom(app, "")
        Nika.event(app, "room", false)
        app.getSystemService(AudioManager::class.java)?.let { RoomAudio.backToNormal(it) }
        // 12.6: той самий ланцюжок, що й після дзвінка (звичайний режим → чекаємо → диктору повертаємо звук).
        if (!Calls.active) Calls.restoreAudio(app)
        RoomService.stop(app)
        changed()
    }

    private fun ping(id: String, first: Boolean = false) {
        val mm = m ?: return
        app.bg {
            val here = try { mm.rooms.here(id, true) } catch (e: Exception) { return@bg }
            main.post { if (roomId == id) syncPeers(here, hello = first) }
        }
    }

    /** Хто в кімнаті за сервером: з'єднатися з новими, закрити зниклих. */
    private fun syncPeers(here: List<String>, hello: Boolean) {
        val mm = m ?: return
        val me = mm.userId
        val others = here.filter { it != me }.toSet()
        for (id in peers.keys.toList()) if (id !in others) peers.remove(id)?.let { p -> app.bg { closePeer(p, report = true) } }
        for (id in others) {
            if (peers.containsKey(id)) continue
            if (me < id) offer(id)
            else if (hello) send(id, JSONObject().put("t", "hello"))
        }
        changed()
    }

    private fun onEvent(mm: Messenger, e: Event) {
        val id = roomId ?: return
        if (mm !== m) return
        when (e) {
            is Event.RoomSignal -> if (e.room == id) onSignal(e.from, e.data)
            is Event.RoomPresence -> if (e.room == id) {
                val me = mm.userId
                if (e.user == me) return
                when (e.event) {
                    "enter" -> {
                        if (!peers.containsKey(e.user) && me < e.user) offer(e.user)
                        announce(RoomPrefs.enterLeave(mm, id), e.nick, app.getString(R.string.room_enter_voice, e.nick), enter = true)
                    }
                    "leave", "gone" -> {
                        peers.remove(e.user)?.let { p -> app.bg { closePeer(p, report = true) } }
                        announce(RoomPrefs.enterLeave(mm, id), e.nick, app.getString(R.string.room_leave_voice, e.nick), enter = false)
                    }
                }
                changed()
            }
            is Event.RoomRemoved -> if (e.room == mm.rooms.hallOf(id)) { leave(app, toCorridor = false); RoomUi.gone(app, R.string.room_you_removed) }
            is Event.RoomDeleted -> if (e.room == mm.rooms.hallOf(id)) { leave(app, toCorridor = false); RoomUi.gone(app, R.string.room_was_deleted) }
            // 14: кімнату видалили або людину вивели — вона в коридорі, і їй про це кажуть.
            is Event.RoomGone -> if (e.sub == id) { leave(app, toCorridor = false); Speak.say(app, app.getString(R.string.room_gone_you, e.name)) }
            is Event.RoomOut -> if (e.sub == id) { leave(app, toCorridor = false); Speak.say(app, app.getString(R.string.room_out_you, e.name)) }
            is Event.RoomChanged -> if (e.room == id) { RoomMusic.onRoomChanged(app, mm, id); changed() }
            is Event.Incoming -> if (e.chat.id == id && !e.message.silent && e.message.sender != mm.userId) {
                when (RoomPrefs.messages(mm, id)) {
                    "voice" -> { val nk = mm.rooms.room(id)?.nickOf(e.message.sender) ?: ""; RoomSpeech.say(app, RoomSay(RoomSay.MSG, nk, app.getString(R.string.room_msg_voice, nk, e.message.text.take(300)))) }
                    "sound" -> RoomTones.message()
                }
            }
            else -> {}
        }
    }

    private fun announce(how: String, nick: String, text: String, enter: Boolean) {
        when (how) {
            "voice" -> RoomSpeech.say(app, RoomSay(if (enter) RoomSay.IN else RoomSay.OUT, nick, text))
            "sound" -> if (enter) RoomTones.enter() else RoomTones.leave()
        }
    }

    // ------------------------------------------------------------ з'єднання

    private fun nick(id: String): String = roomId?.let { m?.rooms?.room(it)?.nickOf(id) }?.takeIf { it.isNotEmpty() } ?: "?"

    private fun send(to: String, data: JSONObject) {
        val id = roomId ?: return; val mm = m ?: return
        app.bg { try { mm.rooms.signal(id, to, data) } catch (e: Exception) { } }
    }

    private fun offer(to: String) {
        val id = roomId ?: return; val mm = m ?: return
        val p = peers.getOrPut(to) { Peer(to) }
        val gen = ++p.gen
        app.bg {
            try {
                makePc(mm, p, gen) ?: return@bg
                val pc = p.pc ?: return@bg
                pc.createOffer(object : Sdp() {
                    override fun onCreateSuccess(d: SessionDescription) {
                        val tuned = SessionDescription(d.type, tuneOpus(d.description))
                        pc.setLocalDescription(object : Sdp() {
                            override fun onSetSuccess() { whenGathered(p, gen) { sdp -> send(to, JSONObject().put("t", "offer").put("sdp", sdp).put("g", gen)) } }
                        }, tuned)
                    }
                }, MediaConstraints())
            } catch (e: Exception) { scheduleRetry(p, id) }
        }
    }

    private fun onSignal(from: String, d: JSONObject) {
        val id = roomId ?: return; val mm = m ?: return
        val room = mm.rooms.room(id)
        // Приймаємо лише від людей цієї кімнати (сервер уже перевірив, тут — ще раз).
        if (room?.member(from) == null) return
        val me = mm.userId
        when (d.optString("t")) {
            "hello" -> if (me < from && peers[from]?.connected != true) offer(from)
            "offer" -> {
                val old = peers.remove(from)
                if (old != null) app.bg { closePeer(old, report = true) }
                val p = Peer(from).also { peers[from] = it }
                val gen = ++p.gen
                app.bg {
                    try {
                        makePc(mm, p, gen) ?: return@bg
                        val pc = p.pc ?: return@bg
                        pc.setRemoteDescription(object : Sdp() {
                            override fun onSetSuccess() {
                                pc.createAnswer(object : Sdp() {
                                    override fun onCreateSuccess(a: SessionDescription) {
                                        val tuned = SessionDescription(a.type, tuneOpus(a.description))
                                        pc.setLocalDescription(object : Sdp() {
                                            override fun onSetSuccess() { whenGathered(p, gen) { sdp -> send(from, JSONObject().put("t", "answer").put("sdp", sdp).put("g", d.optInt("g"))) } }
                                        }, tuned)
                                    }
                                }, MediaConstraints())
                            }
                        }, SessionDescription(SessionDescription.Type.OFFER, d.optString("sdp")))
                    } catch (e: Exception) { }
                }
            }
            "answer" -> {
                val p = peers[from] ?: return
                if (d.optInt("g") != p.gen) return
                p.pc?.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.ANSWER, d.optString("sdp")))
            }
            "mute" -> if (from == room.owner) adminMuted()
        }
    }

    /** Opus 24–32 кбіт/с, DTX (тиша майже нічого не важить), захист від втрат. */
    private fun tuneOpus(sdp: String): String {
        val pt = Regex("a=rtpmap:(\\d+) opus/48000").find(sdp)?.groupValues?.get(1) ?: return sdp
        return sdp.lines().joinToString("\r\n") { l ->
            if (l.startsWith("a=fmtp:$pt ")) {
                val parts = l.substringAfter(' ').split(';').filter { !it.startsWith("maxaveragebitrate") && !it.startsWith("usedtx") && !it.startsWith("useinbandfec") }
                "a=fmtp:$pt " + (parts + listOf("maxaveragebitrate=28000", "usedtx=1", "useinbandfec=1")).filter { it.isNotBlank() }.joinToString(";")
            } else l
        }.trimEnd() + "\r\n"
    }

    private fun makePc(mm: Messenger, p: Peer, gen: Int): PeerConnection? {
        val j = mm.iceServers(voice = true)
        p.provider = j.optString("provider")
        val servers = ArrayList<PeerConnection.IceServer>()
        val arr = j.optJSONArray("ice_servers")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val urls = when (val u = o.opt("urls")) { is org.json.JSONArray -> (0 until u.length()).map { u.getString(it) }; is String -> listOf(u); else -> emptyList() }
            if (urls.isEmpty()) continue
            val b = PeerConnection.IceServer.builder(urls)
            o.optString("username").takeIf { it.isNotEmpty() }?.let { b.setUsername(it) }
            o.optString("credential").takeIf { it.isNotEmpty() }?.let { b.setPassword(it) }
            servers.add(b.createIceServer())
        }
        if (servers.isEmpty()) servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer())
        synchronized(this) {
            if (!active || p.gen != gen) return null
            val f = RoomAudio.factory(app)
            val cfg = PeerConnection.RTCConfiguration(servers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            }
            val pc = f.createPeerConnection(cfg, observer(p, gen)) ?: return null
            p.pc = pc
            local?.let { pc.addTrack(it, listOf("room")) }
            pc.senders.firstOrNull { it.track()?.kind() == "audio" }?.let { s ->
                try { val prm = s.parameters; for (e in prm.encodings) e.maxBitrateBps = 32_000; s.parameters = prm } catch (e: Exception) { }
            }
            p.state = pc.createDataChannel("state", DataChannel.Init().apply { negotiated = true; id = 1; ordered = true }).also { watchChannel(p, it) }
            p.music = pc.createDataChannel("music", DataChannel.Init().apply { negotiated = true; id = 2; ordered = true; maxRetransmitTimeMs = 800 }).also { watchChannel(p, it) }
            applyRecording(pc)
        }
        return p.pc
    }

    private fun whenGathered(p: Peer, gen: Int, done: (String) -> Unit) {
        var sent = false
        val fire = Runnable {
            if (sent || p.gen != gen) return@Runnable
            sent = true
            p.pc?.localDescription?.description?.let(done)
        }
        p.gathering = fire
        main.postDelayed(fire, 6_000)
    }

    private fun observer(p: Peer, gen: Int) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) main.post { p.gathering?.let { main.removeCallbacks(it); it.run() } }
        }
        override fun onIceCandidate(c: IceCandidate?) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(d: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        override fun onTrack(t: RtpTransceiver?) {
            val track = t?.receiver?.track() as? AudioTrack ?: return
            main.post { if (p.gen == gen) { p.track = track; applyVolume(p) } }
        }
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
            main.post {
                if (p.gen != gen || peers[p.id] !== p) return@post
                when (s) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        p.connected = true
                        if (p.saidLost) { p.saidLost = false }
                        p.retry?.let { main.removeCallbacks(it) }
                        sendState(p); RoomMusic.onPeerConnected(p)
                        changed()
                    }
                    PeerConnection.PeerConnectionState.DISCONNECTED -> {
                        p.connected = false; changed()
                        // Wi‑Fi ↔ мобільний: часто саме відновлюється; якщо ні — нове з'єднання.
                        val r = Runnable { if (peers[p.id] === p && !p.connected) lost(p) }
                        p.retry = r; main.postDelayed(r, 8_000)
                    }
                    PeerConnection.PeerConnectionState.FAILED -> { p.connected = false; lost(p) }
                    else -> {}
                }
            }
        }
    }

    /** З однією людиною зв'язок зник: сказати один раз і пробувати ще, не виходячи з кімнати. */
    private fun lost(p: Peer) {
        val id = roomId ?: return
        if (!p.saidLost) { p.saidLost = true; Speak.say(app, app.getString(R.string.room_no_link, nick(p.id))) }
        changed()
        scheduleRetry(p, id)
    }

    private fun scheduleRetry(p: Peer, id: String) {
        val mm = m ?: return
        val r = Runnable {
            if (roomId != id || peers[p.id] !== p) return@Runnable
            if (mm.userId < p.id) { val old = p.pc; p.pc = null; app.bg { try { old?.close(); old?.dispose() } catch (e: Exception) { } }; offer(p.id) }
            else send(p.id, JSONObject().put("t", "hello"))
        }
        p.retry = r; main.postDelayed(r, 4_000)
    }

    private fun closePeer(p: Peer, report: Boolean) {
        p.gen++
        p.gathering?.let { main.removeCallbacks(it) }; p.retry?.let { main.removeCallbacks(it) }
        val pc = p.pc ?: return
        if (report && p.provider.isNotEmpty()) {
            // Скільки пройшло через посередника — серверу (той самий облік, що й для дзвінків).
            val latch = java.util.concurrent.CountDownLatch(1)
            try {
                pc.getStats { r ->
                    try {
                        val map = r.statsMap
                        val pair = map.values.firstOrNull { it.type == "candidate-pair" && it.members["state"] == "succeeded" && it.members["nominated"] == true }
                        if (pair != null) {
                            fun type(id: Any?) = map[id as? String ?: ""]?.members?.get("candidateType") as? String
                            if (type(pair.members["localCandidateId"]) == "relay" || type(pair.members["remoteCandidateId"]) == "relay")
                                p.relayBytes = ((pair.members["bytesSent"] as? Number)?.toLong() ?: 0) + ((pair.members["bytesReceived"] as? Number)?.toLong() ?: 0)
                        }
                    } finally { latch.countDown() }
                }
                latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: Exception) { }
            if (p.relayBytes > 0) try { (m ?: app.messenger).reportTurnUsage(p.provider, p.relayBytes) } catch (e: Exception) { }
        }
        synchronized(this) {
            try { p.state?.unregisterObserver(); p.state?.close(); p.music?.unregisterObserver(); p.music?.close() } catch (e: Exception) { }
            try { pc.close(); pc.dispose() } catch (e: Exception) { }
        }
        p.pc = null; p.state = null; p.music = null; p.track = null
    }

    // ------------------------------------------------------------ канал стану: хто говорить, гучність, адміністратор

    private fun watchChannel(p: Peer, dc: DataChannel) {
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(l: Long) {}
            override fun onStateChange() { if (dc.state() == DataChannel.State.OPEN && dc === p.state) main.post { sendState(p) } }
            override fun onMessage(b: DataChannel.Buffer) {
                val bytes = ByteArray(b.data.remaining()).also { b.data.get(it) }
                if (dc === p.music) { RoomMusic.onFrame(p.id, bytes, b.binary); return }
                val o = try { JSONObject(String(bytes)) } catch (e: Exception) { return }
                main.post { onState(p, o) }
            }
        })
    }

    private fun onState(p: Peer, o: JSONObject) {
        when (o.optString("t")) {
            "st" -> {
                val wasMic = p.mic
                p.mic = o.optBoolean("mic"); p.away = o.optBoolean("away"); p.gain = o.optInt("gain", 100).coerceIn(0, 200)
                applyVolume(p)
                if (wasMic != p.mic) { RoomMusic.duck(anyoneTalking()); changed() } else changed()
            }
            "mute" -> if (roomId?.let { m?.rooms?.room(it)?.owner } == p.id) adminMuted()
            else -> RoomMusic.onControl(p.id, o)
        }
    }

    fun sendJson(p: Peer, o: JSONObject) {
        val dc = p.state ?: return
        if (dc.state() != DataChannel.State.OPEN) return
        try { dc.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray()), false)) } catch (e: Exception) { }
    }

    fun sendAll(o: JSONObject) { for (p in peers.values) sendJson(p, o) }

    private fun sendState(p: Peer) {
        val mm = m ?: return; val id = roomId ?: return
        sendJson(p, JSONObject().put("t", "st").put("mic", micOpen).put("away", away).put("gain", RoomPrefs.micGain(mm, id)))
    }

    private fun broadcastState() { for (p in peers.values) sendState(p) }

    fun anyoneTalking(): Boolean = micOpen || peers.values.any { it.mic && it.connected }

    // ------------------------------------------------------------ гучність

    /** Остаточна гучність людини: її власне «Гучність мікрофона» × моя «Гучність: ім'я» × моя «Гучність звуку». */
    fun applyVolume(p: Peer) {
        val mm = m ?: return; val id = roomId ?: return
        val v = if (interrupted) 0.0 else (p.gain / 100.0) * (RoomPrefs.personVolume(mm, id, p.id) / 100.0) * (RoomPrefs.soundVolume(mm, id) / 100.0)
        try { p.track?.setVolume(v.coerceIn(0.0, 10.0)) } catch (e: Exception) { }
    }

    fun volumesChanged() { for (p in peers.values) applyVolume(p); broadcastState() }

    // ------------------------------------------------------------ мікрофон: «Говорити» і «Трансляція»

    private fun wantRecording() = (micOpen || voiceMode()) && !interrupted

    // ------------------------------------------------------------ «Мікрофон від голосу» (від початку вимкнено)
    // Весь цей шматок можна прибрати разом із налаштуванням «Мікрофон від голосу»: решта кімнати від нього не залежить.

    private fun voiceMode(): Boolean { val mm = m ?: return false; val id = roomId ?: return false; return RoomPrefs.voiceMic(mm, id) && !away }
    @Volatile private var voiceOpen = false
    @Volatile private var lastLoud = 0L
    private var voiceThreshold = 900.0

    fun voiceModeChanged() {
        val mm = m ?: return; val id = roomId ?: return
        voiceThreshold = 150.0 + 2500.0 * (1.0 - RoomPrefs.voiceSens(mm, id) / 100.0)
        if (!voiceMode() && voiceOpen) main.post { voiceClose() }
        applyRecording(); changed()
    }

    /** Звук з мікрофона (кожні 10 мс, потік звуку). Лише рахуємо гучність; голос іде іншим тільки через увімкнену доріжку. */
    fun onSamples(data: ByteArray) {
        if (!active || interrupted || broadcast || holding || !voiceMode()) return
        var sum = 0.0; var n = 0; var i = 0
        while (i + 1 < data.size) { val v = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)).toShort().toDouble(); sum += v * v; n++; i += 2 }
        if (n == 0) return
        val rms = Math.sqrt(sum / n)
        val now = android.os.SystemClock.uptimeMillis()
        if (rms > voiceThreshold && !RoomSpeech.speaking) { lastLoud = now; if (!voiceOpen) { voiceOpen = true; main.post { voiceOpenNow() } } }
        else if (voiceOpen && now - lastLoud > 1200) { voiceOpen = false; main.post { voiceClose() } }
    }

    private fun voiceOpenNow() {
        if (!active || micOpen) return
        micOpen = true
        synchronized(this) { local?.setEnabled(true) }
        broadcastState(); RoomMusic.duck(anyoneTalking()); Nika.event(app, "room_talk", true); changed()
    }

    private fun voiceClose() {
        voiceOpen = false
        if (!micOpen || holding || broadcast) return
        micOpen = false
        synchronized(this) { local?.setEnabled(false) }
        broadcastState(); RoomMusic.duck(anyoneTalking()); Nika.event(app, "room_talk", false); changed()
    }

    private fun applyRecording(pc: PeerConnection? = null) {
        // 14: у кімнати свій модуль звуку, тож під час дзвінка її запис просто вимкнений (дзвінок пише своїм модулем).
        val on = wantRecording()
        try { (pc ?: peers.values.firstNotNullOfOrNull { it.pc })?.setAudioRecording(on) } catch (e: Exception) { }
        RoomAudio.apply(app, micOpen && !interrupted, peers.size + 1)
    }

    /** Поміняли «Мікрофон» (телефона чи навушників) посеред розмови: без виходу з кімнати. */
    fun micRouteChanged() { if (active) main.post { applyRecording() } }

    /** Почали утримувати «Говорити». */
    fun holdStart() {
        if (!active || interrupted || broadcast) return
        holding = true
        openMic()
    }

    /** Відпустили палець, палець зісковзнув або екран згас. */
    fun holdEnd() {
        if (!holding) return
        holding = false
        if (!broadcast) closeMic()
    }

    fun toggleBroadcast() {
        if (!active || interrupted) return
        if (!broadcast) {
            broadcast = true
            // Спершу слова, тоді мікрофон: інакше «Трансляція включена» почують інші.
            Speak.sayNow(app, app.getString(R.string.room_broadcast_on))
            main.postDelayed({ if (broadcast && active) openMic() }, 1300)
        } else {
            broadcast = false
            if (!holding) closeMic()
            main.postDelayed({ Speak.sayNow(app, app.getString(R.string.room_broadcast_off)) }, 150)
        }
        changed()
    }

    private fun openMic() {
        if (micOpen) return
        micOpen = true
        applyRecording()
        // Сигнал «увімкнено» — коли запис уже йде, але ще до того, як голос піде іншим: сам сигнал вони не почують.
        main.postDelayed({
            if (!micOpen) return@postDelayed
            if (RoomPrefs.micSounds(app)) RoomTones.micOn()
            main.postDelayed({ if (micOpen) { synchronized(this) { local?.setEnabled(true) }; broadcastState(); RoomMusic.duck(anyoneTalking()); Nika.event(app, "room_talk", true); changed() } }, 170)
        }, 250)
        changed()
    }

    private fun closeMic() {
        if (!micOpen) return
        micOpen = false
        synchronized(this) { local?.setEnabled(false) }
        applyRecording()
        broadcastState()
        RoomMusic.duck(anyoneTalking())
        Nika.event(app, "room_talk", false)
        if (RoomPrefs.micSounds(app)) main.postDelayed({ RoomTones.micOff() }, 60)
        changed()
    }

    /** Вимкнути мікрофон (сповіщення, Ніка, адміністратор). */
    fun micOff() { broadcast = false; holding = false; closeMic(); changed() }

    private fun adminMuted() {
        micOff()
        Speak.say(app, app.getString(R.string.room_admin_muted))
    }

    fun setAway(v: Boolean) { away = v; if (v) micOff(); broadcastState(); changed() }

    /** Адміністратор вимикає мікрофон іншій людині: її телефон справді перестає надсилати голос. */
    fun muteOther(user: String) {
        peers[user]?.let { sendJson(it, JSONObject().put("t", "mute")) }
        send(user, JSONObject().put("t", "mute"))
    }

    // ------------------------------------------------------------ дзвінки: кімната замовкає, потім повертається з вимкненим мікрофоном

    private fun checkInterrupt() {
        val am = app.getSystemService(AudioManager::class.java)
        val phone = am != null && (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE)
        val now = Calls.active || phone
        if (now == interrupted) return
        interrupted = now
        if (now) { broadcast = false; holding = false; if (micOpen) closeMic() }
        applyRecording()
        for (p in peers.values) applyVolume(p)
        RoomMusic.pauseForCall(now)
        changed()
    }

    /** Викликає Calls, коли починається дзвінок: не чекати секунди перевірки. */
    fun onCallStarting() { if (active) main.post { checkInterrupt() } }

    // ------------------------------------------------------------ навушники

    private var devCb: AudioDeviceCallback? = null
    private fun deviceWatch(on: Boolean) {
        val am = app.getSystemService(AudioManager::class.java) ?: return
        if (!on) { devCb?.let { am.unregisterAudioDeviceCallback(it) }; devCb = null; return }
        // Під'єднали чи від'єднали навушники: звук не обривається і мікрофон сам не вмикається — лише перевіряємо стан.
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) { applyRecording(); changed() }
            override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) { applyRecording(); if (broadcast || micOpen) changed() }
        }
        devCb = cb; am.registerAudioDeviceCallback(cb, main)
    }

    fun headphonesOn(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    /** Показується як текст на екрані кімнати (без вікна), раз за вхід. */
    var hint = ""; private set
    private fun headphonesHint(ctx: Context) {
        val mm = m ?: return; val id = roomId ?: return
        hint = if (RoomPrefs.headphonesHint(mm, id) && !headphonesOn(ctx)) ctx.getString(R.string.room_headphones_hint) else ""
    }
    fun hideHint() { hint = ""; changed() }
}

private open class Sdp : SdpObserver {
    override fun onCreateSuccess(d: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(e: String?) {}
    override fun onSetFailure(e: String?) {}
}

/** Налаштування людини для кожної кімнати окремо (зберігаються в налаштуваннях акаунта). */
object RoomPrefs {
    private fun k(id: String, key: String) = "room.$id.$key"
    fun get(m: Messenger, id: String, key: String, def: String) = m.setting(k(id, key), def)
    fun int(m: Messenger, id: String, key: String, def: Int) = m.settings().optInt(k(id, key), def)
    fun bool(m: Messenger, id: String, key: String, def: Boolean) = m.settingBool(k(id, key), def)
    fun set(m: Messenger, id: String, key: String, v: Any) = m.setSetting(k(id, key), v)

    fun soundVolume(m: Messenger, id: String) = int(m, id, "sound", 100)
    fun micGain(m: Messenger, id: String) = int(m, id, "mic", 100)
    fun personVolume(m: Messenger, id: String, user: String) = int(m, id, "vol.$user", 100)
    fun musicVolume(m: Messenger, id: String) = int(m, id, "music", 60)
    /** «Сонечко: вхід» — голосом (voice), лише звук (sound) або нічого (none). */
    fun enterLeave(m: Messenger, id: String) = get(m, id, "enter", "voice")
    /** Повідомлення в кімнаті, поки я в ній: прочитати (voice), звук (sound), нічого (none). */
    fun messages(m: Messenger, id: String) = get(m, id, "msgs", "voice")
    fun notifyCall(m: Messenger, id: String) = bool(m, id, "n_call", true)
    fun notifyEnter(m: Messenger, id: String) = bool(m, id, "n_enter", false)
    fun notifyMessage(m: Messenger, id: String) = bool(m, id, "n_msg", false)
    fun notifyBoard(m: Messenger, id: String) = bool(m, id, "n_board", true)
    fun broadcastOnEnter(m: Messenger, id: String) = get(m, id, "on_enter", "mic_off") == "broadcast"
    fun ducking(m: Messenger, id: String) = bool(m, id, "duck", true)
    fun headphonesHint(m: Messenger, id: String) = bool(m, id, "hp_hint", true)
    fun micSounds(ctx: Context) = true
    /** «Мікрофон від голосу»: від початку вимкнено. Чутливість 0–100. */
    fun voiceMic(m: Messenger, id: String) = bool(m, id, "voice_mic", false)
    fun voiceSens(m: Messenger, id: String) = int(m, id, "voice_sens", 50)

    fun setLastRoom(ctx: Context, id: String) { ctx.getSharedPreferences("rooms", 0).edit().putString("inside", id).apply() }
}

/** Короткі сигнали кімнати. Грають лише на цьому телефоні (у мікрофон вони не йдуть: той іще або вже вимкнений). */
object RoomTones {
    private var gen: android.media.ToneGenerator? = null
    private fun g(): android.media.ToneGenerator? = gen ?: try { android.media.ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { gen = it } } catch (e: Exception) { null }
    private fun play(t: Int, ms: Int) { try { g()?.startTone(t, ms) } catch (e: Exception) { } }
    fun micOn() = play(android.media.ToneGenerator.TONE_PROP_BEEP, 90)
    fun micOff() = play(android.media.ToneGenerator.TONE_PROP_BEEP2, 120)
    fun enter() = play(android.media.ToneGenerator.TONE_PROP_ACK, 160)
    fun leave() = play(android.media.ToneGenerator.TONE_PROP_NACK, 160)
    fun message() = play(android.media.ToneGenerator.TONE_PROP_PROMPT, 120)
}

/**
 * Слова кімнати — голосом диктора людини (Ніка, TalkBack). Події не перебивають одна одну: черга,
 * наступна фраза — коли попередня приблизно дочиталася.
 */
object Speak {
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<String>()
    private var busyUntil = 0L
    private val next = Runnable { pump() }

    // 12 (ніч), розділ 19: слова кімнати говорить той голос, що вибрано в «Голос у кімнатах» (RoomSpeech.kt).
    fun say(ctx: Context, text: String) { if (text.isBlank()) return; RoomSpeech.say(ctx, RoomSay(RoomSay.OTHER, "", text)) }
    /** Негайно, поза чергою (стан «Трансляції»). */
    fun sayNow(ctx: Context, text: String) { send(ctx, text); busyUntil = android.os.SystemClock.uptimeMillis() + length(text) }
    fun clear() { queue.clear(); main.removeCallbacks(next); RoomSpeech.clear() }

    private fun length(t: String) = (700 + t.length * 65).toLong().coerceAtMost(8_000)

    private fun pump() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now < busyUntil) { main.postDelayed(next, busyUntil - now); return }
        val t = queue.removeFirstOrNull() ?: return
        send(LastivkaApp.instance, t)
        busyUntil = now + length(t)
        if (queue.isNotEmpty()) main.postDelayed(next, length(t))
    }

    private fun send(ctx: Context, text: String) {
        try {
            val am = ctx.getSystemService(AccessibilityManager::class.java)
            if (am?.isEnabled != true) return
            val ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            ev.text.add(text); ev.packageName = ctx.packageName; ev.className = javaClass.name
            am.sendAccessibilityEvent(ev)
        } catch (e: Exception) { }
    }
}

/** Служба, поки людина в кімнаті: голос не обривається, коли екран згас або відкрито іншу програму. */
class RoomService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel(this)
        val n = note(this)
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTE_ID, n, 0x80 /* microphone */ or 0x02 /* mediaPlayback */)
            else startForeground(NOTE_ID, n)
        } catch (e: Exception) { }
        if (Fg.takeStop(RoomService::class.java) || !RoomVoice.active) { stopForeground(true); stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { Fg.destroyed(RoomService::class.java); super.onDestroy() }

    companion object {
        const val CH = "room"
        const val NOTE_ID = 12
        fun channel(ctx: Context) {
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CH, ctx.getString(R.string.ch_room), NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null); enableVibration(false); setShowBadge(false) })
        }
        fun start(ctx: Context) = Fg.start(ctx, RoomService::class.java, Intent(ctx, RoomService::class.java))
        fun stop(ctx: Context) { Fg.stop(ctx, RoomService::class.java); ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) }
        fun refresh(ctx: Context) { if (RoomVoice.active) try { ctx.getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, note(ctx)) } catch (e: Exception) { } }

        private fun note(ctx: Context): Notification {
            val id = RoomVoice.roomId ?: ""
            val name = RoomVoice.m?.rooms?.room(id)?.name ?: ""
            val open = PendingIntent.getActivity(ctx, 30, Intent(ctx, RoomActivity::class.java).putExtra("room", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val b = Notification.Builder(ctx, CH).setSmallIcon(R.drawable.ic_lounge)
                .setContentTitle(ctx.getString(R.string.room_note_title, name)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(Notification.Action.Builder(null, ctx.getString(R.string.room_leave), PendingIntent.getBroadcast(ctx, 31, Intent(ctx, RoomReceiver::class.java).setAction("leave"), PendingIntent.FLAG_IMMUTABLE)).build())
            if (RoomVoice.micOpen) b.addAction(Notification.Action.Builder(null, ctx.getString(R.string.room_mic_off), PendingIntent.getBroadcast(ctx, 32, Intent(ctx, RoomReceiver::class.java).setAction("mic_off"), PendingIntent.FLAG_IMMUTABLE)).build())
            return b.build()
        }
    }
}

/** Кнопки сповіщення кімнати («Вийти з кімнати», «Вимкнути мікрофон») і відповіді на запит («Дозволити», «Відхилити»). */
class RoomReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val app = ctx.applicationContext as LastivkaApp
        when (i.action) {
            "leave" -> RoomVoice.leave(app)
            "mic_off" -> RoomVoice.micOff()
            "allow", "decline" -> {
                val slot = i.getIntExtra("slot", app.current)
                val room = i.getStringExtra("room") ?: return; val user = i.getStringExtra("user") ?: return
                ctx.getSystemService(NotificationManager::class.java)?.cancel(RoomNotify.requestId(room, user))
                val pr = goAsync()
                app.bg {
                    try {
                        val r = app.messengerFor(slot).rooms.answer(room, user, i.action == "allow")
                        if (i.action == "allow" && r.members.none { it.id == user }) app.main.post { android.widget.Toast.makeText(app, R.string.hall_full_join, android.widget.Toast.LENGTH_LONG).show() }
                    } catch (e: Exception) { }
                    pr.finish()
                }
            }
        }
    }
}

/** Сповіщення «Вітальні», коли людини немає в кімнаті. */
object RoomNotify {
    fun requestId(room: String, user: String) = ("rq$room$user").hashCode()

    fun onEvent(app: LastivkaApp, slot: Int, m: Messenger, e: Event) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        RoomService.channel(app)
        when (e) {
            is Event.RoomRequest -> {
                // 14: адміністратор у кімнаті цього коридору чи у «Вітальні» — запит уже видно там, сповіщення не потрібне.
                if (app.inForeground && slot == app.current && ((RoomVoice.roomId?.let { m.rooms.hallOf(it) } == e.room) || LoungeView.showing)) return
                // «Олена хоче зайти у „…“» — обидва імені: псевдонім і ім'я в Ластівці. Натиснути — «Вітальня», свій коридор, фокус на запиті.
                val who = if (e.name.isNotEmpty() && e.name != e.nick) app.getString(R.string.room_request_who, e.nick, e.name) else e.nick
                val open = PendingIntent.getActivity(app, requestId(e.room, e.user), Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", e.room).putExtra("slot", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
                fun act(a: String, label: Int, code: Int) = Notification.Action.Builder(null, app.getString(label),
                    PendingIntent.getBroadcast(app, requestId(e.room, e.user) + code, Intent(app, RoomReceiver::class.java).setAction(a).putExtra("room", e.room).putExtra("user", e.user).putExtra("slot", slot), PendingIntent.FLAG_IMMUTABLE)).build()
                nm.notify(requestId(e.room, e.user), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(app.getString(R.string.room_request_note, who, e.roomName)).setContentIntent(open).setAutoCancel(true)
                    .addAction(act("allow", R.string.room_allow, 1)).addAction(act("decline", R.string.room_decline, 2)).build())
            }
            is Event.RoomCall -> {
                if (RoomVoice.roomId == e.room) return
                if (!RoomPrefs.notifyCall(m, m.rooms.hallOf(e.room))) return
                val open = PendingIntent.getActivity(app, ("call" + e.room).hashCode(), Intent(app, RoomActivity::class.java).putExtra("room", e.room).putExtra("slot", slot).putExtra("enter", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
                nm.notify(("call" + e.room).hashCode(), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(app.getString(R.string.room_call_note, e.nick.ifEmpty { e.name }, m.rooms.room(e.room)?.name ?: ""))
                    .setContentIntent(open).setAutoCancel(true).addAction(Notification.Action.Builder(null, app.getString(R.string.room_enter), open).build()).build())
            }
            is Event.RoomBoard -> if (RoomPrefs.notifyBoard(m, e.room)) {
                // 14: оголошення одне на коридор; сповіщення веде у «Вітальню», до цього коридору.
                val open = PendingIntent.getActivity(app, ("board" + e.room).hashCode(), Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", e.room).putExtra("slot", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
                nm.notify(("board" + e.room).hashCode(), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(app.getString(R.string.room_board_note, m.rooms.hall(e.room)?.name ?: "")).setContentText(e.text).setContentIntent(open).setAutoCancel(true).build())
            }
            is Event.RoomPresence -> if (e.event == "enter" && e.user != m.userId && RoomVoice.roomId != e.room && RoomPrefs.notifyEnter(m, m.rooms.hallOf(e.room)))
                simple(app, nm, slot, e.room, app.getString(R.string.room_someone_entered, e.nick, m.rooms.room(e.room)?.name ?: ""), "")
            is Event.RoomAdded -> {
                val open = PendingIntent.getActivity(app, ("acc" + e.room).hashCode(), Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", e.room).putExtra("slot", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
                nm.notify(("acc" + e.room).hashCode(), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(app.getString(R.string.hall_accepted_note, e.name)).setContentIntent(open).setAutoCancel(true).build())
            }
            is Event.RoomDeleted -> if (RoomVoice.roomId != e.room) simple(app, nm, slot, "", app.getString(R.string.room_deleted_note, e.name), "")
            is Event.Incoming -> if (RoomVoice.roomId != e.chat.id && RoomPrefs.notifyMessage(m, e.chat.id) && e.message.sender != m.userId)
                simple(app, nm, slot, e.chat.id, app.getString(R.string.room_message_note, e.chat.title), m.rooms.room(e.chat.id)?.nickOf(e.message.sender) ?: "")
            else -> {}
        }
    }

    private fun simple(app: LastivkaApp, nm: NotificationManager, slot: Int, room: String, title: String, text: String) {
        val intent = if (room.isEmpty()) Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true)
        else Intent(app, RoomActivity::class.java).putExtra("room", room).putExtra("slot", slot)
        val open = PendingIntent.getActivity(app, (title + room).hashCode(), intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        nm.notify((title + room).hashCode(), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build())
    }
}

/** Маленькі спільні речі для екранів. */
object RoomUi {
    fun gone(ctx: Context, text: Int) {
        android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_LONG).show()
        Speak.say(ctx, ctx.getString(text))
    }
}

/** 14: переведення адміністратором і відкриття коридору, куди щойно прийняли. */
object RoomMoves {
    fun openHall(app: LastivkaApp, slot: Int, hall: String) {
        app.startActivity(Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", hall).putExtra("slot", slot)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** «Адміністратор перевів вас у „Музика“». Мікрофон вимикається; пароль на цей раз не потрібен. */
    fun onMove(app: LastivkaApp, slot: Int, e: Event.RoomMove) {
        val m = try { app.messengerFor(slot) } catch (x: Exception) { return }
        val text = app.getString(R.string.room_moved_you, e.name)
        val inHall = RoomVoice.roomId?.let { m.rooms.hallOf(it) } == e.room
        if (!inHall && !app.inForeground) {
            // Людини немає в кімнатах коридору: лише сповіщення, яке веде в ту кімнату.
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            val open = PendingIntent.getActivity(app, ("mv" + e.sub).hashCode(), Intent(app, MainActivity::class.java).putExtra("tab", 1).putExtra("lounge", true).putExtra("hall", e.room).putExtra("slot", slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(("mv" + e.sub).hashCode(), Notification.Builder(app, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify).setContentTitle(text).setContentIntent(open).setAutoCancel(true).build())
            return
        }
        RoomVoice.micOff()
        app.bg {
            val r = try { m.rooms.enter(e.sub, null) } catch (x: Exception) { null }
            app.main.post {
                if (r?.result != "ok") return@post
                Speak.say(app, text)
                if (app.inForeground) app.startActivity(Intent(app, RoomActivity::class.java).putExtra("room", e.sub).putExtra("enter", true).putExtra("slot", slot)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                else RoomVoice.enter(app, m, e.sub)
            }
        }
    }
}
