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

    // ------------------------------------------------------------ 14: сповіщення «Оновлення не встановилося» і один сеанс

    private val app = RuntimeEnvironment.getApplication()
    private fun nm() = app.getSystemService(android.app.NotificationManager::class.java)!!
    private fun failedNote() = org.robolectric.Shadows.shadowOf(nm()).getNotification(Updates.NOTE_FAILED)
    private fun apk() = File(app.cacheDir, "u.apk").apply { writeBytes(ByteArray(1000)) }
    private fun status(code: Int, msg: String = "") = android.content.Intent(app, UpdateReceiver::class.java).putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, code).putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE, msg)

    @Test fun successRemovesFailedNotification() {
        UpdateReceiver().onReceive(app, status(android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_ABORTED: User rejected permissions"))
        assertNotNull(failedNote())
        UpdateReceiver().onReceive(app, status(android.content.pm.PackageInstaller.STATUS_SUCCESS))
        assertNull(failedNote())
        // І після самого оновлення (програму замінено).
        UpdateReceiver().onReceive(app, status(android.content.pm.PackageInstaller.STATUS_FAILURE))
        Updates.done(app)
        assertNull(failedNote())
    }

    @Test fun twoTapsMakeOneSession() {
        val pi = app.packageManager.packageInstaller
        assertTrue(Updates.install(app, apk(), BuildInfo.BUILD + 1))
        assertFalse(Updates.install(app, apk(), BuildInfo.BUILD + 1))
        assertEquals(1, pi.mySessions.size)
        Updates.sessionFinished(app)
    }

    @Test fun cancelGivesClearTextAndRetry() {
        val pi = app.packageManager.packageInstaller
        assertTrue(Updates.install(app, apk(), BuildInfo.BUILD + 1))
        UpdateReceiver().onReceive(app, status(android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_ABORTED: User rejected permissions"))
        val n = failedNote()!!
        val text = n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        assertEquals("Оновлення не підтверджено. Натисніть, щоб спробувати ще раз", text)
        assertFalse(text.contains("INSTALL_FAILED"))
        // Натискання відкриває вікно оновлення в Ластівці.
        val i = org.robolectric.Shadows.shadowOf(n.contentIntent).savedIntent
        assertEquals(SettingsActivity::class.java.name, i.component?.className); assertTrue(i.getBooleanExtra("check_update", false))
        // Можна спробувати знову: новий сеанс, старий закрито.
        assertTrue(Updates.install(app, apk(), BuildInfo.BUILD + 1))
        assertEquals(1, pi.mySessions.size)
        Updates.sessionFinished(app)
    }

    @Test fun alreadyInstalledShowsNothing() {
        Updates.install(app, apk(), BuildInfo.BUILD)  // «хочемо» ту версію, що вже стоїть
        UpdateReceiver().onReceive(app, status(android.content.pm.PackageInstaller.STATUS_FAILURE, "x"))
        assertNull(failedNote())
    }
}
