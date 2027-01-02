package ua.lastivka.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Завдання 14, розділ 13: звук у кімнаті «Вітальні» не переходить у режим дзвінка.
 *
 * Причина помилки збірки 12: кімната брала спільну з дзвінками фабрику WebRTC, а її модуль звуку від початку грає
 * голоси людей як «розмову» (USAGE_VOICE_COMMUNICATION) і пише мікрофон як «розмову» (VOICE_COMMUNICATION) з апаратним
 * приглушенням відлуння. Поки в кімнаті одна людина, модуль мовчить. Щойно з'являється перше з'єднання, модуль починає
 * грати голос іншої людини, і Samsung перемикає весь звук на шлях телефонної розмови: радіо звучить, як у слухавці.
 *
 * Тепер у кімнати свій модуль звуку: голоси людей грають як звичайний звук (USAGE_MEDIA, гучність музики, гучний динамік),
 * мікрофон пишеться звичайним джерелом (MIC), а відлуння прибирає програмний фільтр WebRTC, якому не потрібен режим розмови.
 * Режим телефона (MODE_NORMAL) кімната не міняє ніколи, крім одного випадку: вибрано «Мікрофон навушників», під'єднані
 * навушники Bluetooth і мікрофон справді працює. Тоді — лише на цей час, одразу після нього назад.
 * Звичайних дзвінків це не стосується: у них своя фабрика в Calls.
 */
object RoomAudio {

    /** «Мікрофон»: телефона (від початку) або навушників. Спільне для всіх кімнат, у «Налаштуваннях», «Вітальня». */
    const val MIC_PHONE = "phone"
    const val MIC_HEADSET = "headset"
    fun micChoice(ctx: Context): String = ctx.getSharedPreferences("rooms", 0).getString("mic_from", MIC_PHONE) ?: MIC_PHONE
    fun setMicChoice(ctx: Context, v: String) { ctx.getSharedPreferences("rooms", 0).edit().putString("mic_from", v).apply(); RoomVoice.micRouteChanged() }

    /** Як грають голоси людей у кімнаті: звичайний звук, як музика. */
    fun playbackAttributes(): AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Джерело запису: звичайний мікрофон, без «розмови». */
    const val RECORD_SOURCE = MediaRecorder.AudioSource.MIC

    enum class Bt { NONE, SCO }

    /**
     * Що зробити зі звуком телефона. Чиста функція: її перевіряють тести.
     * people — скільки людей у кімнаті; від неї нічого не залежить навмисно (вхід і вихід людей звуку не міняють).
     */
    data class Plan(val mode: Int, val input: Int?, val btSco: Boolean)

    fun plan(micOpen: Boolean, choice: String, people: Int, wired: Boolean, btSco: Boolean): Plan {
        @Suppress("UNUSED_VARIABLE") val ignored = people
        if (choice == MIC_HEADSET && wired) return Plan(AudioManager.MODE_NORMAL, AudioDeviceInfo.TYPE_WIRED_HEADSET, false)
        if (choice == MIC_HEADSET && btSco && micOpen) return Plan(AudioManager.MODE_IN_COMMUNICATION, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true)
        return Plan(AudioManager.MODE_NORMAL, AudioDeviceInfo.TYPE_BUILTIN_MIC, false)
    }

    // ------------------------------------------------------------ свій модуль звуку й фабрика

    private val lock = Any()
    private var adm: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null

    fun factory(ctx: Context): PeerConnectionFactory = synchronized(lock) {
        factory?.let { return it }
        Calls.initRtc(ctx)
        val a = JavaAudioDeviceModule.builder(ctx.applicationContext)
            .setAudioAttributes(playbackAttributes())
            .setAudioSource(RECORD_SOURCE)
            // Апаратний фільтр відлуння працює лише з «розмовою»; програмний фільтр WebRTC бачить, що грає, і працює завжди.
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
            .setSamplesReadyCallback { s -> RoomVoice.onSamples(s.data) }
            .createAudioDeviceModule()
        adm = a
        PeerConnectionFactory.builder().setAudioDeviceModule(a).createPeerConnectionFactory().also { factory = it }
    }

    fun release() = synchronized(lock) {
        try { factory?.dispose() } catch (e: Exception) { }
        factory = null
        try { adm?.release() } catch (e: Exception) { }
        adm = null
    }

    // ------------------------------------------------------------ вибір мікрофона

    /** Ми самі ввімкнули режим розмови для навушників Bluetooth — тоді й повертаємо. */
    private var weChangedMode = false

    fun apply(ctx: Context, micOpen: Boolean, people: Int) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val ins = try { am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() } catch (e: Exception) { emptyList() }
        val wired = ins.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        val sco = ins.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
        val p = plan(micOpen, micChoice(ctx), people, wired != null, sco != null)
        val input = when (p.input) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> wired
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> sco
            else -> ins.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }
        try { synchronized(lock) { adm?.setPreferredInputDevice(input) } } catch (e: Exception) { }
        if (p.btSco) {
            try {
                if (am.mode != AudioManager.MODE_IN_COMMUNICATION) { am.mode = AudioManager.MODE_IN_COMMUNICATION; weChangedMode = true }
                if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { am.setCommunicationDevice(it) }
                else @Suppress("DEPRECATION") { am.startBluetoothSco(); am.isBluetoothScoOn = true }
            } catch (e: Exception) { }
        } else backToNormal(am)
    }

    /** Мікрофон вимкнули, вийшли з кімнати, поміняли вибір: якщо режим міняли ми, повертаємо звичайний. */
    fun backToNormal(am: AudioManager) {
        if (!weChangedMode) return
        weChangedMode = false
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else @Suppress("DEPRECATION") { am.stopBluetoothSco(); am.isBluetoothScoOn = false }
            if (am.mode == AudioManager.MODE_IN_COMMUNICATION) am.mode = AudioManager.MODE_NORMAL
        } catch (e: Exception) { }
    }
}
