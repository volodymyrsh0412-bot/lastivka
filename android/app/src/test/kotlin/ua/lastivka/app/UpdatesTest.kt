package ua.lastivka.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Розділ 11: опис випуску, контрольна сума, захист від чужої адреси у version.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LastivkaApp::class)
class UpdatesTest {
    private val sha = "a".repeat(64)

    @Test fun parsesGoodRelease() {
        val i = Updates.parse("""{"version":200,"name":"200","size":1234,"sha256":"${sha.uppercase()}","apk":"lastivka.apk","notes":"Що нового"}""")
        assertNotNull(i)
        assertEquals(200, i!!.version); assertEquals(sha, i.sha256); assertEquals("lastivka.apk", i.apk)
        assertTrue(Updates.isNewer(i.copy(version = BuildInfo.BUILD + 1)))
        assertFalse(Updates.isNewer(i.copy(version = BuildInfo.BUILD)))
    }

    @Test fun rejectsBadRelease() {
        // Шлях або адреса замість імені файлу — відкидаємо.
        assertNull(Updates.parse("""{"version":2,"size":1,"sha256":"$sha","apk":"https://evil.example/x.apk"}"""))
        assertNull(Updates.parse("""{"version":2,"size":1,"sha256":"$sha","apk":"../x.apk"}"""))
        assertNull(Updates.parse("""{"version":2,"size":1,"sha256":"1234","apk":"lastivka.apk"}"""))
        assertNull(Updates.parse("не json"))
    }

    @Test fun sha256OfFile() {
        val f = File(RuntimeEnvironment.getApplication().cacheDir, "t.bin").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Updates.sha256(f))
    }

    @Test fun hiddenWithoutReleaseAddress() {
        // У збірці без адреси випусків оновлень не видно (недороблене сховане).
        assertEquals(BuildInfo.UPDATES.isNotEmpty(), Updates.available)
    }
}
