package ua.lastivka.app

import android.app.NotificationManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import ua.lastivka.core.model.Contact
import java.util.Calendar

/** 12 (ніч), розділ 22.5: одне сповіщення зранку, лише раз за день, вимикається; 29 лютого; назви місяців. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BirthdaysTest {
    private val app get() = RuntimeEnvironment.getApplication() as LastivkaApp

    @Test fun oneNotificationOncePerDay() {
        val m = app.messenger
        m.store.saveContact(Contact("u1", "Олена", "friend"))
        m.store.put("bday_u1", JSONObject().put("d", 5).put("m", 3).put("y", 0).toString())
        val day = Calendar.getInstance().apply { set(2027, 2, 5, 9, 0) }
        assertEquals(listOf("Олена"), Birthdays.check(app, day))
        assertEquals(emptyList<String>(), Birthdays.check(app, day))
        val n = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(1, n.size)
        assertEquals("Сьогодні день народження: Олена", n[0].extras.getString(android.app.Notification.EXTRA_TITLE))
        m.setSetting("bday_notify", false)
        assertEquals(emptyList<String>(), Birthdays.check(app, Calendar.getInstance().apply { set(2028, 2, 5, 9, 0) }))
    }

    @Test fun leapDayAndText() {
        val m = app.messenger
        m.store.saveContact(Contact("u2", "Ігор", "friend"))
        m.store.put("bday_u2", JSONObject().put("d", 29).put("m", 2).toString())
        assertEquals(listOf("Ігор"), m.birthdaysOn(28, 2, false).map { it.name })
        assertTrue(m.birthdaysOn(28, 2, true).isEmpty())
        assertTrue(Birthdays.valid(29, 2, 0)); assertFalse(Birthdays.valid(29, 2, 2027)); assertFalse(Birthdays.valid(31, 4, 0))
        assertEquals(12, Birthdays.monthNames(app).size)
        assertTrue(Birthdays.text(app, 5, 3, 0).contains("5"))
    }
}
