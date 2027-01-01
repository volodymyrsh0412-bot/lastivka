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
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
        am.requestAudioFocus(focus!!)
        val f = File(ctx.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            // Не VOICE_COMMUNICATION: OnePlus вважав запис дзвінком ще 6 секунд після кінця, і звук «надіслано» йшов тихо в режимі розмови.
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(22050)
            r.setAudioEncodingBitRate(32000)
            r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            rec = r; file = f; startedAt = System.currentTimeMillis(); active = true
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
        rec = null; active = false
        try { r.stop() } catch (e: Exception) { r.release(); release(); file?.delete(); return null }
        r.release(); release()
        return if (dur < 700) { file?.delete(); null } else file!! to dur
    }

    fun cancel() {
        rec?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
        rec = null; active = false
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
        /** Чи йде запис зараз (для оновлення і Ніки). */
        @Volatile var active = false
        /** Короткий сигнал перед записом, щоб людина знала, що можна говорити. */
        /** Звук «початок запису» (свій, з перемикачем у «Звуках у чаті»), потім запис. */
        /** Зб. 10, 13А: короткий щиглик і легка вібрація; запис — одразу після щиглика, щоб його самого не було чути. */
        fun beep(ctx: android.content.Context, after: () -> Unit) {
            ChatSounds.play(ctx, "rec_start")
            try {
                val v = ctx.getSystemService(android.os.Vibrator::class.java)
                v?.vibrate(android.os.VibrationEffect.createOneShot(25, 90))
            } catch (e: Exception) { }
            Handler(Looper.getMainLooper()).postDelayed(after, 260)
        }
    }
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
