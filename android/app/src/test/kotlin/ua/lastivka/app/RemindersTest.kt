package ua.lastivka.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Calendar

/** 12 (ніч), розділ 22.1: нагадування — будильник, приблизний без дозволу, сповіщення, після перезавантаження. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindersTest {
    private val app get() = RuntimeEnvironment.getApplication() as LastivkaApp
    private val am get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Test fun exactWhenAllowedRoughOtherwise() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val at = System.currentTimeMillis() + 3_600_000
        assertTrue(Reminders.set(app, app.current, "chat1", "m1", at))
        assertEquals(at, am.peekNextScheduledAlarm()!!.triggerAtTime)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(Reminders.set(app, app.current, "chat1", "m2", at + 1000))
        assertNotNull(am.peekNextScheduledAlarm())
        assertEquals(2, Reminders.all(app).size)
        // Той самий лист — переноситься, а не дублюється.
        Reminders.set(app, app.current, "chat1", "m1", at + 5000)
        assertEquals(2, Reminders.all(app).size)
    }

    @Test fun firesNotificationAndForgets() {
        val r0 = System.currentTimeMillis() - 1000
        Reminders.set(app, app.current, "chat1", "m1", r0)
        Reminders.set(app, app.current, "chat1", "m2", System.currentTimeMillis() + 86_400_000)
        val fired = Reminders.fire(app)
        assertEquals(listOf("m1"), fired.map { it.msg })
        assertEquals(listOf("m2"), Reminders.all(app).map { it.msg })
        val n = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(1, n.size)
        val open = shadowOf(n[0].contentIntent).savedIntent
        assertEquals("m1", open.getStringExtra("focus")); assertEquals("chat1", open.getStringExtra("chat"))
        assertNotNull(am.peekNextScheduledAlarm())
    }

    @Test fun afterRestart() {
        Reminders.set(app, app.current, "chat1", "m1", System.currentTimeMillis() + 60_000)
        am.scheduledAlarms.clear()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(am.scheduledAlarms.isNotEmpty())
    }

    @Test fun timeChoices() {
        val c = Calendar.getInstance().apply { set(2027, 0, 2, 20, 30, 0) }
        val ev = Calendar.getInstance().apply { timeInMillis = Reminders.evening(c) }
        assertEquals(3, ev.get(Calendar.DAY_OF_MONTH)); assertEquals(19, ev.get(Calendar.HOUR_OF_DAY))
        val c2 = Calendar.getInstance().apply { set(2027, 0, 2, 10, 0, 0) }
        assertEquals(2, Calendar.getInstance().apply { timeInMillis = Reminders.evening(c2) }.get(Calendar.DAY_OF_MONTH))
        val mo = Calendar.getInstance().apply { timeInMillis = Reminders.tomorrowMorning(c2) }
        assertEquals(3, mo.get(Calendar.DAY_OF_MONTH)); assertEquals(9, mo.get(Calendar.HOUR_OF_DAY))
    }
}
