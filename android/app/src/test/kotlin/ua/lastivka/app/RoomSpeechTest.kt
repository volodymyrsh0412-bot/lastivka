package ua.lastivka.app

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 12 (ніч), розділ 19: об'єднання подій і вибір, чим говорити. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LastivkaApp::class)
class RoomSpeechTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun threeInBecomeOne() {
        val l = listOf(RoomSay(RoomSay.IN, "Оля", "Оля: вхід"), RoomSay(RoomSay.IN, "Ігор", "Ігор: вхід"), RoomSay(RoomSay.IN, "Петро", "Петро: вхід"))
        assertEquals(listOf("Троє зайшли: Оля, Ігор, Петро"), RoomSpeechMerge.merge(app, l))
    }

    @Test fun orderKeptAndSingleStays() {
        val l = listOf(RoomSay(RoomSay.IN, "Оля", "Оля: вхід"), RoomSay(RoomSay.MSG, "Оля", "Оля: привіт"), RoomSay(RoomSay.OUT, "Ігор", "Ігор: вихід"), RoomSay(RoomSay.OUT, "Петро", "Петро: вихід"))
        assertEquals(listOf("Оля: вхід", "Оля: привіт", "Двоє вийшли: Ігор, Петро"), RoomSpeechMerge.merge(app, l))
    }

    @Test fun manyMessagesCounted() {
        val l = (1..5).map { RoomSay(RoomSay.MSG, "Оля", "Оля: $it") }
        assertEquals(listOf("5 нових повідомлень у кімнаті"), RoomSpeechMerge.merge(app, l))
        val few = (1..3).map { RoomSay(RoomSay.MSG, "Оля", "Оля: $it") }
        assertEquals(3, RoomSpeechMerge.merge(app, few).size)
    }

    @Test fun otherIsNeverJoined() {
        val l = listOf(RoomSay(RoomSay.OTHER, "", "А"), RoomSay(RoomSay.OTHER, "", "Б"))
        assertEquals(listOf("А", "Б"), RoomSpeechMerge.merge(app, l))
    }

    private fun reader(on: Boolean) {
        val am = shadowOf(app.getSystemService(AccessibilityManager::class.java))
        am.setEnabled(on); am.setTouchExplorationEnabled(on)
    }

    private fun addEngine(pkg: String) {
        val pm = shadowOf(app.packageManager)
        val c = ComponentName(pkg, "$pkg.Tts")
        pm.addServiceIfNotPresent(c)
        pm.addIntentFilterForService(c, IntentFilter(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE))
    }

    @Test fun routeFallbacks() {
        val store = (app as LastivkaApp).messenger
        RoomSpeech.begin(store)
        // «Мій диктор»: диктор увімкнено → диктор; ні → звичайний синтезатор телефона.
        reader(true); assertEquals("reader", RoomSpeech.route(app))
        reader(false); assertEquals("", RoomSpeech.route(app))
        // Вибраний синтезатор є → він.
        addEngine("org.example.tts"); store.setSetting("room_tts", "org.example.tts")
        assertEquals("org.example.tts", RoomSpeech.route(app))
        assertTrue(TtsVoices.engines(app).any { it.first == "org.example.tts" })
        // Його видалили → диктор, а без диктора — звичайний синтезатор.
        store.setSetting("room_tts", "org.gone.tts")
        reader(true); assertEquals("reader", RoomSpeech.route(app))
        reader(false); assertEquals("", RoomSpeech.route(app))
        RoomSpeech.release()
    }
}
