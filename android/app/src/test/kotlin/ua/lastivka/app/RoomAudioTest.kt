package ua.lastivka.app

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 14, розділ 14: звук у кімнаті не переходить у режим дзвінка.
 * Справжнього WebRTC тут немає, тому перевіряємо рішення (RoomAudio.plan) і те, як кімната грає й пише звук.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LastivkaApp::class)
class RoomAudioTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun secondPersonWithMicOffChangesNothing() {
        // Від 1 до 6 людей, мікрофон вимкнений, будь-які навушники й будь-який вибір: завжди звичайний режим, без Bluetooth-гарнітури.
        for (choice in listOf(RoomAudio.MIC_PHONE, RoomAudio.MIC_HEADSET)) for (wired in listOf(false, true)) for (bt in listOf(false, true)) {
            val plans = (1..6).map { RoomAudio.plan(micOpen = false, choice = choice, people = it, wired = wired, btSco = bt) }
            assertTrue(plans.all { it.mode == AudioManager.MODE_NORMAL && !it.btSco })
            assertEquals(1, plans.distinct().size)
        }
    }

    @Test fun phoneMicNeverChangesMode() {
        for (wired in listOf(false, true)) for (bt in listOf(false, true)) for (mic in listOf(false, true)) {
            val p = RoomAudio.plan(mic, RoomAudio.MIC_PHONE, 3, wired, bt)
            assertEquals(AudioManager.MODE_NORMAL, p.mode)
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, p.input)
            assertFalse(p.btSco)
        }
    }

    @Test fun wiredHeadsetMicStaysNormal() {
        val p = RoomAudio.plan(true, RoomAudio.MIC_HEADSET, 2, wired = true, btSco = false)
        assertEquals(AudioManager.MODE_NORMAL, p.mode)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, p.input)
    }

    @Test fun bluetoothHeadsetOnlyWhileMicWorks() {
        val on = RoomAudio.plan(true, RoomAudio.MIC_HEADSET, 2, wired = false, btSco = true)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, on.mode); assertTrue(on.btSco)
        val off = RoomAudio.plan(false, RoomAudio.MIC_HEADSET, 2, wired = false, btSco = true)
        assertEquals(AudioManager.MODE_NORMAL, off.mode); assertFalse(off.btSco)
        // Навушників немає — мікрофон телефона.
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, RoomAudio.plan(true, RoomAudio.MIC_HEADSET, 2, false, false).input)
    }

    @Test fun voicesPlayAsOrdinarySound() {
        val a = RoomAudio.playbackAttributes()
        assertEquals(AudioAttributes.USAGE_MEDIA, a.usage)
        assertEquals(MediaRecorder.AudioSource.MIC, RoomAudio.RECORD_SOURCE)
    }

    @Test fun micOffLeavesPhoneModeAlone() {
        val am = app.getSystemService(AudioManager::class.java)!!
        am.mode = AudioManager.MODE_NORMAL
        RoomAudio.apply(app, micOpen = false, people = 2)
        assertEquals(AudioManager.MODE_NORMAL, am.mode)
        RoomAudio.apply(app, micOpen = false, people = 5)
        assertEquals(AudioManager.MODE_NORMAL, am.mode)
    }

    @Test fun micChoiceKept() {
        assertEquals(RoomAudio.MIC_PHONE, RoomAudio.micChoice(app))
        RoomAudio.setMicChoice(app, RoomAudio.MIC_HEADSET)
        assertEquals(RoomAudio.MIC_HEADSET, RoomAudio.micChoice(app))
    }
}
