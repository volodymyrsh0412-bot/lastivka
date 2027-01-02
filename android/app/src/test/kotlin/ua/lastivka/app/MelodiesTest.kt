package ua.lastivka.app

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** 12 (ніч), розділ 23: кожна мелодія має назву кожною з п'яти мов, файлів стільки ж, скільки назв; старі номери на місці. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LastivkaApp::class)
class MelodiesTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun namesMatchFilesInEveryLanguage() {
        val raw = File("src/main/res/raw").takeIf { it.isDirectory } ?: File("app/src/main/res/raw")
        val files = raw.listFiles()!!.map { it.nameWithoutExtension }.filter { it.startsWith("mel_") }.toSet()
        val lists = mapOf(R.string.mel_names_call to Melodies.CALL, R.string.mel_names_msg to Melodies.MSG, R.string.mel_names_grp to Melodies.GROUP, R.string.mel_names_chn to Melodies.CHANNEL)
        assertEquals(files, lists.values.flatten().toSet())
        for (lang in listOf("uk", "ru", "en", "pl", "de")) {
            val c = Configuration(app.resources.configuration).apply { setLocale(Locale(lang)) }
            val res = app.createConfigurationContext(c).resources
            for ((names, ids) in lists) {
                val n = res.getString(names).split("|")
                assertEquals("$lang ${res.getResourceEntryName(names)}", ids.size, n.size)
                assertTrue(n.all { it.isNotBlank() })
                assertEquals("$lang: назви не повторюються", n.size, n.toSet().size)
            }
        }
        for (id in lists.values.flatten()) assertNotEquals(id, 0, Melodies.raw(app, id))
    }

    @Test fun oldNumbersStay() {
        assertEquals("mel_call_1", Melodies.CALL[0]); assertEquals("mel_call_10", Melodies.CALL[9]); assertEquals("mel_call_11", Melodies.CALL[10])
        assertEquals("mel_grp_5", Melodies.GROUP[4]); assertEquals("mel_chn_6", Melodies.CHANNEL[5])
        assertEquals(60, (Melodies.CALL + Melodies.MSG + Melodies.GROUP + Melodies.CHANNEL).size)
        assertEquals("Світанок", Melodies.name(app, "mel_call_1"))
        assertEquals("Ранкова кава", Melodies.name(app, "mel_call_11"))
    }
}
