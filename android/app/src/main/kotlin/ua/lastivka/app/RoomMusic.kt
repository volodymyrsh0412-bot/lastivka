package ua.lastivka.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import ua.lastivka.core.Messenger
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue

/**
 * Завдання 12: радіо й музика в кімнаті. Вмикає лише адміністратор (це перевіряє і сервер, і кожен телефон).
 *
 * Радіо: кожен телефон сам слухає станцію за адресою — через посередника (TURN) радіо не йде ніколи.
 * MP3, AAC, HLS (.m3u8); списки .m3u і .pls розбираються тут. Станції на http грають через маленький
 * посередник на самому телефоні (127.0.0.1): так незашифрований зв'язок дозволено лише радіо, а для сервера Ластівки
 * заборона лишається. Станція не відповідає — кажемо один раз і пробуємо знову.
 *
 * Музика адміністратора: файли з його телефона. Він чує їх одразу, іншим вони йдуть окремим каналом даних
 * (AAC близько 64 кбіт/с), не змішуючись із голосом. Хто зайшов пізніше — чує з того місця, де грає зараз.
 */
object RoomMusic {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: LastivkaApp
    private var m: Messenger? = null
    private var room: String? = null

    // ---------------------------------------------------------------- спільне: гучність і приглушення

    private var ducked = false
    private var callPause = false
    private fun factor(): Float {
        val mm = m ?: return 0f; val id = room ?: return 0f
        if (callPause) return 0f
        val base = RoomPrefs.musicVolume(mm, id) / 100f
        return if (ducked && RoomPrefs.ducking(mm, id)) base * 0.3f else base
    }
    fun volumeChanged() { applyVolume() }
    private fun applyVolume() {
        val f = factor()
        try { player?.setVolume(f, f) } catch (e: Exception) { }
        try { outTrack?.setVolume(f) } catch (e: Exception) { }
        try { myTrack?.setVolume(f) } catch (e: Exception) { }
    }

    /** Хтось говорить — радіо й музика тихішають (якщо це не вимкнено). */
    fun duck(talking: Boolean) { if (ducked != talking) { ducked = talking; main.post { applyVolume() } } }

    fun pauseForCall(on: Boolean) {
        callPause = on
        main.post {
            applyVolume()
            if (on) { try { player?.pause() } catch (e: Exception) { } } else if (radioUrl != null) try { player?.start() } catch (e: Exception) { }
            if (isAdminPlaying()) adminPause(on, byCall = true)
        }
    }

    fun onEnter(a: LastivkaApp, mm: Messenger, id: String) {
        app = a; m = mm; room = id; ducked = false; callPause = false
        onRoomChanged(a, mm, id)
    }

    fun onLeave(a: LastivkaApp, mm: Messenger?, id: String) {
        stopRadio()
        if (isAdminPlaying()) { adminStop(); if (mm != null) a.bg { try { mm.rooms.setPlaying(id, null) } catch (e: Exception) { } } }
        stopListening()
        room = null; m = null
    }

    /** Що грає, каже сервер (room_changed). Радіо вмикаємо/вимикаємо за ним. */
    fun onRoomChanged(a: LastivkaApp, mm: Messenger, id: String) {
        if (room != id) return
        val r = mm.rooms.room(id) ?: return
        val p = r.playing
        val url = if (p?.optString("type") == "radio") p.optString("url") else null
        if (url != radioUrl) { stopRadio(); if (url != null) startRadio(url) }
        if (p?.optString("type") != "music") stopListening()
    }

    fun title(): String = m?.let { mm -> room?.let { mm.rooms.room(it)?.playing?.optString("title") } } ?: ""

    // ---------------------------------------------------------------- радіо

    private var player: MediaPlayer? = null
    private var radioUrl: String? = null
    private var saidDown = false
    private var radioGen = 0
    val radioState get() = radioUrl != null

    private fun startRadio(url: String) {
        radioUrl = url; saidDown = false
        val gen = ++radioGen
        app.bg {
            val real = try { resolvePlaylist(url) } catch (e: Exception) { null }
            main.post { if (gen == radioGen) play(real ?: url, gen) }
        }
    }

    private fun play(url: String, gen: Int) {
        try { player?.release() } catch (e: Exception) { }
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setDataSource(if (url.startsWith("http://")) Proxy.url(url) else url)
            mp.setOnPreparedListener { if (gen == radioGen) { saidDown = false; applyVolume(); if (!callPause) it.start() } }
            mp.setOnErrorListener { _, _, _ -> down(gen); true }
            mp.setOnCompletionListener { down(gen) }
            mp.prepareAsync()
        } catch (e: Exception) { down(gen) }
    }

    private fun down(gen: Int) {
        if (gen != radioGen || radioUrl == null) return
        if (!saidDown) { saidDown = true; Speak.say(app, app.getString(R.string.room_station_down)) }
        val url = radioUrl ?: return
        main.postDelayed({ if (gen == radioGen && radioUrl == url) startRadio(url) }, 10_000)
    }

    private fun stopRadio() {
        radioGen++; radioUrl = null
        try { player?.release() } catch (e: Exception) { }
        player = null
    }

    /** .m3u і .pls — це списки: беремо першу адресу. HLS (.m3u8) MediaPlayer грає сам. */
    private fun resolvePlaylist(url: String): String {
        val path = url.substringBefore('?').lowercase()
        if (!(path.endsWith(".m3u") || path.endsWith(".pls"))) return url
        val text = fetchText(url).take(64_000)
        val found = text.lines().map { it.trim() }.mapNotNull { l ->
            when {
                l.startsWith("File", true) && l.contains('=') -> l.substringAfter('=').trim()
                l.startsWith("http://") || l.startsWith("https://") -> l
                else -> null
            }
        }.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
        return found ?: url
    }

    private fun fetchText(url: String): String {
        if (url.startsWith("https://")) {
            val c = java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            return c.inputStream.use { String(it.readBytes().take(64_000).toByteArray()) }
        }
        val (status, input) = Proxy.open(url, null) ?: throw java.io.IOException("no")
        input.use { s ->
            if (!status.contains(" 200")) throw java.io.IOException(status)
            skipHeaders(s)
            val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
            while (buf.size() < 64_000) { val n = s.read(b); if (n < 0) break; buf.write(b, 0, n) }
            return String(buf.toByteArray())
        }
    }

    private fun skipHeaders(s: InputStream) { var last = 0; var cur = 0; while (true) { val c = s.read(); if (c < 0) return; if (c == '\n'.code) { if (cur == 0) return; cur = 0 } else if (c != '\r'.code) cur++; last = c } }

    /**
     * Посередник на самому телефоні: MediaPlayer ходить на 127.0.0.1, а звідти звичайне з'єднання до станції.
     * Адреса містить випадковий ключ, тож інші програми телефона ним не скористаються. До адрес домашньої мережі не ходить.
     */
    private object Proxy {
        private var server: ServerSocket? = null
        private val token = java.util.UUID.randomUUID().toString().replace("-", "")

        @Synchronized fun url(target: String): String {
            val s = server ?: ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).also { server = it; Thread({ loop(it) }, "radio-proxy").apply { isDaemon = true }.start() }
            return "http://127.0.0.1:${s.localPort}/$token/" + target.removePrefix("http://")
        }

        private fun loop(ss: ServerSocket) {
            while (true) {
                val c = try { ss.accept() } catch (e: Exception) { return }
                Thread({ handle(c) }, "radio-proxy-c").apply { isDaemon = true }.start()
            }
        }

        private fun readLine(s: InputStream): String? {
            val b = StringBuilder()
            while (true) { val c = s.read(); if (c < 0) return if (b.isEmpty()) null else b.toString(); if (c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()); if (b.length > 8192) return null }
        }

        private fun handle(c: Socket) {
            c.use { cl ->
                cl.soTimeout = 20_000
                val inp = cl.getInputStream(); val out = cl.getOutputStream()
                val req = readLine(inp) ?: return
                var range: String? = null
                while (true) { val h = readLine(inp) ?: break; if (h.isEmpty()) break; if (h.startsWith("Range:", true)) range = h.substringAfter(':').trim() }
                val path = req.split(' ').getOrNull(1) ?: return
                if (!path.startsWith("/$token/")) { out.write("HTTP/1.0 403 Forbidden\r\n\r\n".toByteArray()); return }
                val target = "http://" + path.removePrefix("/$token/")
                follow(target, range, out, 0)
            }
        }

        private fun follow(target: String, range: String?, out: OutputStream, hops: Int) {
            val (status, s) = open(target, range) ?: run { out.write("HTTP/1.0 502 Bad Gateway\r\n\r\n".toByteArray()); return }
            s.use { input ->
                val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                val headers = ArrayList<String>()
                while (true) { val h = readLine(input) ?: break; if (h.isEmpty()) break; headers.add(h) }
                if (code in 301..308 && hops < 5) {
                    val loc = headers.firstOrNull { it.startsWith("Location:", true) }?.substringAfter(':')?.trim()
                    if (loc != null && loc.startsWith("http://")) { follow(loc, range, out, hops + 1); return }
                    if (loc != null) { out.write("HTTP/1.0 302 Found\r\nLocation: $loc\r\n\r\n".toByteArray()); return }
                }
                // Станції Shoutcast відповідають «ICY 200 OK» — для програвача це звичайне «HTTP/1.0 200 OK».
                val first = if (status.startsWith("ICY")) "HTTP/1.0 200 OK" else status.replaceFirst(Regex("^HTTP/1\\.[01]"), "HTTP/1.0")
                val sb = StringBuilder(first).append("\r\n")
                for (h in headers) if (!h.startsWith("Connection:", true) && !h.startsWith("Transfer-Encoding:", true)) sb.append(h).append("\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray())
                val buf = ByteArray(16 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            }
        }

        fun open(target: String, range: String?): Pair<String, InputStream>? {
            val u = try { java.net.URI(target) } catch (e: Exception) { return null }
            val host = u.host ?: return null
            val port = if (u.port > 0) u.port else 80
            val addr = try { InetAddress.getByName(host) } catch (e: Exception) { return null }
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) return null
            val s = Socket()
            s.connect(InetSocketAddress(addr, port), 8000); s.soTimeout = 20_000
            val p = (u.rawPath ?: "/").ifEmpty { "/" } + (u.rawQuery?.let { "?$it" } ?: "")
            val req = StringBuilder("GET $p HTTP/1.0\r\nHost: $host${if (port != 80) ":$port" else ""}\r\nUser-Agent: Lastivka\r\nAccept: */*\r\nIcy-MetaData: 0\r\n")
            if (range != null) req.append("Range: ").append(range).append("\r\n")
            req.append("\r\n")
            s.getOutputStream().write(req.toString().toByteArray())
            val input = s.getInputStream()
            val status = readLine(input) ?: run { s.close(); return null }
            return status to object : InputStream() {
                override fun read(): Int = input.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)
                override fun close() { try { s.close() } catch (e: Exception) { } }
            }
        }
    }

    // ---------------------------------------------------------------- музика адміністратора: передача

    class Track(val uri: Uri, val title: String)
    var queue: List<Track> = emptyList(); private set
    var index = 0; private set
    var repeat = false
    var shuffle = false
    var paused = false; private set
    private var adminThread: Thread? = null
    @Volatile private var adminGen = 0
    private var myTrack: AudioTrack? = null
    private var csd: ByteArray? = null
    private var fmt: JSONObject? = null
    private var pausedByCall = false

    fun isAdminPlaying() = adminThread != null

    /** Увімкнути файли. Попередження про інтернет — один раз. */
    fun adminPlay(ctx: Context, mm: Messenger, id: String, tracks: List<Track>, start: Int = 0) {
        if (tracks.isEmpty()) return
        app = ctx.applicationContext as LastivkaApp
        stopRadio()
        queue = tracks; index = start.coerceIn(0, tracks.size - 1); paused = false
        startTrack(mm, id)
    }

    private fun startTrack(mm: Messenger, id: String) {
        val gen = ++adminGen
        adminThread?.interrupt()
        val t = queue.getOrNull(index) ?: return
        app.bg { try { mm.rooms.setPlaying(id, "music", t.title) } catch (e: Exception) { } }
        adminThread = Thread({ encodeLoop(mm, id, t, gen) }, "room-music").also { it.start() }
        RoomVoice.sendAll(JSONObject().put("t", "mtitle").put("title", t.title))
    }

    fun adminPause(on: Boolean, byCall: Boolean = false) {
        if (byCall) { if (on && !paused) { pausedByCall = true; paused = true } else if (!on && pausedByCall) { pausedByCall = false; paused = false } else return }
        else { paused = on; pausedByCall = false }
        RoomVoice.sendAll(JSONObject().put("t", "mpause").put("on", paused))
    }

    fun adminNext(mm: Messenger, id: String) {
        if (queue.isEmpty()) return
        index = if (shuffle) (queue.indices).random() else (index + 1) % queue.size
        paused = false; startTrack(mm, id)
    }

    fun adminPrev(mm: Messenger, id: String) {
        if (queue.isEmpty()) return
        index = if (index - 1 < 0) queue.size - 1 else index - 1
        paused = false; startTrack(mm, id)
    }

    fun adminStop() {
        adminGen++
        adminThread?.interrupt(); adminThread = null
        queue = emptyList(); paused = false
        RoomVoice.sendAll(JSONObject().put("t", "mstop"))
        try { myTrack?.release() } catch (e: Exception) { }
        myTrack = null; csd = null; fmt = null
    }

    fun currentTitle() = queue.getOrNull(index)?.title ?: ""

    /** Розкодувати файл → грати тут → закодувати AAC 64 кбіт/с → розіслати. Темп задає запис у звукову доріжку. */
    private fun encodeLoop(mm: Messenger, id: String, t: Track, gen: Int) {
        var ex: MediaExtractor? = null; var dec: MediaCodec? = null; var enc: MediaCodec? = null
        var ended = false
        try {
            ex = MediaExtractor().apply { setDataSource(app, t.uri, null) }
            val ti = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: throw IllegalStateException("no audio")
            ex.selectTrack(ti)
            val inFmt = ex.getTrackFormat(ti)
            val sr = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val ch = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME)!!).apply { configure(inFmt, null, null, 0); start() }
            val ef = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000); setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
            val chMask = if (ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val min = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT)
            val at = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setChannelMask(chMask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(min * 4).setTransferMode(AudioTrack.MODE_STREAM).build()
            main.post { try { myTrack?.release() } catch (e: Exception) { }; myTrack = at; applyVolume() }
            at.setVolume(factor()); at.play()
            fmt = JSONObject().put("t", "mcfg").put("sr", sr).put("ch", ch).put("title", t.title)
            val info = MediaCodec.BufferInfo()
            var inDone = false; var decDone = false
            val pcmQueue = ArrayDeque<ByteArray>()
            while (gen == adminGen && !Thread.currentThread().isInterrupted) {
                if (paused) { if (at.playState == AudioTrack.PLAYSTATE_PLAYING) at.pause(); Thread.sleep(100); continue } else if (at.playState != AudioTrack.PLAYSTATE_PLAYING) at.play()
                if (!inDone) {
                    val ii = dec.dequeueInputBuffer(5_000)
                    if (ii >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(ii)!!, 0)
                        if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                if (!decDone) {
                    val oi = dec.dequeueOutputBuffer(info, 5_000)
                    if (oi >= 0) {
                        val bb = dec.getOutputBuffer(oi)!!
                        val pcm = ByteArray(info.size); bb.position(info.offset); bb.get(pcm)
                        dec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decDone = true
                        if (pcm.isNotEmpty()) { pcmQueue.addLast(pcm) }
                    }
                }
                // Спершу в кодер (для інших), тоді у звукову доріжку (тут) — запис блокує і так тримає темп.
                val pcm = pcmQueue.removeFirstOrNull()
                if (pcm != null) {
                    var off = 0
                    while (off < pcm.size) {
                        val ei = enc.dequeueInputBuffer(10_000)
                        if (ei < 0) break
                        val ib = enc.getInputBuffer(ei)!!
                        val n = minOf(ib.remaining(), pcm.size - off)
                        ib.put(pcm, off, n); enc.queueInputBuffer(ei, 0, n, 0, 0); off += n
                    }
                    drainEncoder(enc, info)
                    at.write(pcm, 0, pcm.size)
                } else if (decDone) { ended = true; break }
                drainEncoder(enc, info)
            }
            if (ended) { at.stop() }
            at.release()
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            if (gen == adminGen) main.post { Speak.say(app, app.getString(R.string.room_music_cant, t.title)) }
            ended = true
        } finally {
            try { dec?.stop(); dec?.release() } catch (e: Exception) { }
            try { enc?.stop(); enc?.release() } catch (e: Exception) { }
            try { ex?.release() } catch (e: Exception) { }
        }
        if (ended && gen == adminGen) main.post {
            if (gen != adminGen) return@post
            val last = index >= queue.size - 1
            when {
                repeat && queue.size == 1 -> startTrack(mm, id)
                shuffle -> adminNext(mm, id)
                !last -> adminNext(mm, id)
                repeat -> { index = 0; startTrack(mm, id) }
                else -> { adminStop(); app.bg { try { mm.rooms.setPlaying(id, null) } catch (e: Exception) { } } }
            }
        }
    }

    private fun drainEncoder(enc: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val oi = enc.dequeueOutputBuffer(info, 0)
            if (oi < 0) return
            val bb = enc.getOutputBuffer(oi)!!
            val data = ByteArray(info.size); bb.position(info.offset); bb.get(data)
            enc.releaseOutputBuffer(oi, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                csd = data
                fmt?.put("csd", Base64.encodeToString(data, Base64.NO_WRAP))
                fmt?.let { f -> main.post { RoomVoice.sendAll(f) } }
                continue
            }
            if (data.isEmpty()) continue
            val frame = data
            main.post {
                for (p in RoomVoice.peers.values) {
                    val dc = p.music ?: continue
                    if (dc.state() != org.webrtc.DataChannel.State.OPEN || dc.bufferedAmount() > 64_000) continue
                    try { dc.send(org.webrtc.DataChannel.Buffer(ByteBuffer.wrap(frame), true)) } catch (e: Exception) { }
                }
            }
        }
    }

    /** Нова людина під'єдналася — їй опис звуку, щоб чула з поточного місця. */
    fun onPeerConnected(p: RoomVoice.Peer) {
        val f = fmt ?: return
        if (isAdminPlaying() && f.has("csd")) { RoomVoice.sendJson(p, f); if (paused) RoomVoice.sendJson(p, JSONObject().put("t", "mpause").put("on", true)) }
    }

    // ---------------------------------------------------------------- музика адміністратора: прийом

    private var rx: HandlerThread? = null
    private var rxHandler: Handler? = null
    private var outDec: MediaCodec? = null
    private var outTrack: AudioTrack? = null
    private val frames = LinkedBlockingQueue<ByteArray>(200)
    private var rxPaused = false

    private fun fromAdmin(peer: String): Boolean = m?.let { mm -> room?.let { mm.rooms.room(it)?.owner == peer } } == true

    fun onControl(peer: String, o: JSONObject) {
        if (!fromAdmin(peer)) return
        when (o.optString("t")) {
            "mcfg" -> main.post { startListening(o) }
            "mpause" -> { rxPaused = o.optBoolean("on"); main.post { try { if (rxPaused) outTrack?.pause() else outTrack?.play() } catch (e: Exception) { } } }
            "mstop" -> main.post { stopListening() }
        }
    }

    fun onFrame(peer: String, data: ByteArray, binary: Boolean) {
        if (!binary || !fromAdmin(peer) || outDec == null) return
        frames.offer(data)
        rxHandler?.post(pumpRx)
    }

    private fun startListening(o: JSONObject) {
        stopListening()
        val csdB = try { Base64.decode(o.optString("csd"), Base64.DEFAULT) } catch (e: Exception) { return }
        val sr = o.optInt("sr", 44100); val ch = o.optInt("ch", 2).coerceIn(1, 2)
        try {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply { setByteBuffer("csd-0", ByteBuffer.wrap(csdB)) }
            val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, 0); start() }
            val chMask = if (ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val min = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT)
            val at = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setChannelMask(chMask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(min * 8).setTransferMode(AudioTrack.MODE_STREAM).build()
            outDec = d; outTrack = at; rxPaused = false
            applyVolume(); at.play()
            rx = HandlerThread("room-music-rx").also { it.start(); rxHandler = Handler(it.looper) }
        } catch (e: Exception) { stopListening() }
    }

    private val pumpRx = Runnable {
        val d = outDec ?: return@Runnable; val at = outTrack ?: return@Runnable
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val fr = frames.poll() ?: break
                val ii = d.dequeueInputBuffer(20_000)
                if (ii >= 0) { d.getInputBuffer(ii)!!.put(fr); d.queueInputBuffer(ii, 0, fr.size, 0, 0) }
                while (true) {
                    val oi = d.dequeueOutputBuffer(info, 0)
                    if (oi < 0) break
                    val bb = d.getOutputBuffer(oi)!!
                    val pcm = ByteArray(info.size); bb.position(info.offset); bb.get(pcm)
                    d.releaseOutputBuffer(oi, false)
                    if (!rxPaused) at.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
                }
            }
        } catch (e: Exception) { }
    }

    private fun stopListening() {
        frames.clear()
        val h = rx; rx = null; rxHandler = null
        val d = outDec; val at = outTrack; outDec = null; outTrack = null
        if (h != null) { h.quitSafely() }
        try { d?.stop(); d?.release() } catch (e: Exception) { }
        try { at?.stop(); at?.release() } catch (e: Exception) { }
    }

    val listening get() = outTrack != null
}
