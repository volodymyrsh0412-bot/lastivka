package ua.lastivka.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Запис голосового: натиснули — говорите — натиснули ще раз. Тримати палець не треба.
 * Звук малий: AAC 32 кбіт/с, приблизно чверть мегабайта за хвилину.
 * Мікрофон для розмов (VOICE_COMMUNICATION) приглушує звук із динаміка, щоб не записався голос Ніки.
 */
class VoiceRecorder(private val ctx: Context) {
    private var rec: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private var focus: AudioFocusRequest? = null
    val recording: Boolean get() = rec != null
    val elapsed: Long get() = if (startedAt == 0L) 0 else System.currentTimeMillis() - startedAt

    fun start(): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java)!!
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()).build()
        am.requestAudioFocus(focus!!)
        val f = File(ctx.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(22050)
            r.setAudioEncodingBitRate(32000)
            r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            rec = r; file = f; startedAt = System.currentTimeMillis()
            Nika.event(ctx, "recording", true)
            true
        } catch (e: Exception) {
            r.release(); release(); false
        }
    }

    /** Зупиняє запис. Повертає файл і тривалість або null, якщо запис закороткий. */
    fun stop(): Pair<File, Long>? {
        val r = rec ?: return null
        val dur = elapsed
        rec = null
        try { r.stop() } catch (e: Exception) { r.release(); release(); file?.delete(); return null }
        r.release(); release()
        return if (dur < 700) { file?.delete(); null } else file!! to dur
    }

    fun cancel() {
        rec?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
        rec = null
        file?.delete()
        release()
    }

    private fun release() {
        startedAt = 0
        focus?.let { ctx.getSystemService(AudioManager::class.java)!!.abandonAudioFocusRequest(it) }
        focus = null
        Nika.event(ctx, "recording", false)
    }

    companion object {
        /** Короткий сигнал перед записом, щоб людина знала, що можна говорити. */
        /** Звук «початок запису» (свій, з перемикачем у «Звуках у чаті»), потім запис. */
        fun beep(ctx: android.content.Context, after: () -> Unit) {
            ChatSounds.play(ctx, "rec_start")
            Handler(Looper.getMainLooper()).postDelayed(after, 350)
        }
    }
}

/** Програвання голосових: швидкість і гучність із налаштувань, підряд одне за одним, біля вуха. */
object VoicePlayer : SensorEventListener {
    private var player: MediaPlayer? = null
    var currentId: String? = null
        private set
    private var onDone: (() -> Unit)? = null
    private var sensorOn = false
    private var near = false
    private var ctxRef: Context? = null
    private var lastFile: File? = null

    val playing: Boolean get() = player?.isPlaying == true

    /** false — файл не відтворюється (пошкоджений або невідомий формат). Програма при цьому не падає. */
    fun play(ctx: Context, id: String, f: File, done: () -> Unit, forceEarpiece: Boolean = false): Boolean {
        stop()
        ctxRef = ctx.applicationContext
        val m = ctx.app.messenger
        val speed = (50 + m.setting("voice_speed", "10").toInt() * 5) / 100f
        val vol = m.setting("voice_volume", "20").toInt() / 20f
        val earpiece = forceEarpiece || (m.settingBool("voice_earpiece", false) && near)
        val mp = MediaPlayer()
        mp.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        try {
            mp.setDataSource(f.absolutePath)
            mp.prepare()
        } catch (e: Exception) {
            mp.release()
            return false
        }
        mp.setVolume(vol, vol)
        try { mp.playbackParams = mp.playbackParams.setSpeed(speed) } catch (e: Exception) { }
        mp.setOnCompletionListener { stop(); done() }
        mp.start()
        player = mp; currentId = id; onDone = done; lastFile = f
        if (m.settingBool("voice_earpiece", false)) startSensor(ctx)
        return true
    }

    fun stop() {
        player?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
        player = null; currentId = null
        stopSensor()
    }

    fun pauseOrResume(): Boolean {
        val p = player ?: return false
        if (p.isPlaying) p.pause() else p.start()
        return p.isPlaying
    }

    private fun startSensor(ctx: Context) {
        if (sensorOn) return
        val sm = ctx.getSystemService(SensorManager::class.java)!!
        val s = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL)
        sensorOn = true
    }

    private fun stopSensor() {
        if (!sensorOn) return
        ctxRef?.getSystemService(SensorManager::class.java)!!?.unregisterListener(this)
        sensorOn = false
    }

    override fun onSensorChanged(e: SensorEvent) {
        val nowNear = e.values[0] < (e.sensor.maximumRange.coerceAtMost(5f))
        if (nowNear != near) {
            near = nowNear
            // Біля вуха: перемкнути звук на розмовний динамік з того ж місця.
            val p = player ?: return
            val pos = p.currentPosition
            val id = currentId ?: return
            val f = lastFile ?: return
            val done = onDone ?: {}
            val ctx = ctxRef ?: return
            if (play(ctx, id, f, done)) player?.seekTo(pos)
        }
    }

    override fun onAccuracyChanged(s: Sensor, a: Int) {}
}


/**
 * Запис біля вуха (Б1). Слухає датчик наближення і положення телефона, лише поки відкритий чат.
 * Щоб запис не почався в кишені: телефон має стояти вертикально, а перед тим бути піднятим рухом руки
 * (зміна прискорення), і датчик мав бути «далеко» щонайменше секунду.
 */
class EarRaise(ctx: Context, private val onRaise: () -> Unit, private val onLower: () -> Unit) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)!!
    private val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var near = false
    private var farSince = System.currentTimeMillis()
    private val g = FloatArray(3)
    private var lastMotion = 0L
    private var raised = false

    val available: Boolean get() = prox != null && acc != null

    fun start() {
        if (!available) return
        sm.registerListener(this, prox, SensorManager.SENSOR_DELAY_NORMAL)
        sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        sm.unregisterListener(this)
        if (raised) { raised = false; onLower() }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val mag = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            if (Math.abs(mag - SensorManager.GRAVITY_EARTH) > 1.5) lastMotion = System.currentTimeMillis()
            for (i in 0..2) g[i] = 0.8f * g[i] + 0.2f * e.values[i]
            return
        }
        val nowNear = e.values[0] < (e.sensor.maximumRange.coerceAtMost(5f))
        if (nowNear == near) return
        near = nowNear
        val now = System.currentTimeMillis()
        if (near) {
            val upright = Math.abs(g[1]) > 5f || Math.abs(g[0]) > 5f
            val lifted = now - lastMotion < 2000
            val wasFar = now - farSince > 1000
            if (upright && lifted && wasFar) { raised = true; onRaise() }
        } else {
            farSince = now
            if (raised) { raised = false; onLower() }
        }
    }

    override fun onAccuracyChanged(s: Sensor, a: Int) {}
}
