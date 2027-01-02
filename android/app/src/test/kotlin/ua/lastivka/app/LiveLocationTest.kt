package ua.lastivka.app

import android.location.Location
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus

/** 12 (ніч), розділ 22.9: не частіше ніж раз на хвилину і лише коли рухається; що чує отримувач. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveLocationTest {
    private val app get() = RuntimeEnvironment.getApplication() as LastivkaApp
    private fun loc(lat: Double, lon: Double) = Location("gps").apply { latitude = lat; longitude = lon; accuracy = 5f }

    @Test fun sendRule() {
        val now = 10_000_000L
        assertFalse(LiveLocation.shouldSend(now - 30_000, 50.45, 30.52, loc(50.46, 30.52), now))   // менше хвилини
        assertFalse(LiveLocation.shouldSend(now - 120_000, 50.45, 30.52, loc(50.45001, 30.52), now)) // стоїть на місці
        assertTrue(LiveLocation.shouldSend(now - 120_000, 50.45, 30.52, loc(50.451, 30.52), now))   // зрушив на ~110 м
    }

    @Test fun whatRecipientHears() {
        val now = System.currentTimeMillis()
        val msg = Message(chatId = "u1", msgId = "l1", sender = "u1", ts = now - 120_000, kind = MsgKind.LOCATION, text = "", status = MsgStatus.RECEIVED,
            extra = JSONObject().put("lat", 50.45).put("lon", 30.52).put("live", now + 600_000).put("upd", now - 60_000))
        val t = LiveLocation.describe(app, app.messenger, msg, now)!!
        assertTrue(t, t.startsWith("Місце наживо, оновлено"))
        msg.extra.put("live", now - 1000)
        assertTrue(LiveLocation.describe(app, app.messenger, msg, now)!!.startsWith("Місце наживо закінчилося"))
        assertEquals("300 метрів", LiveLocation.distance(app, 297.0))
        assertEquals("1 метр".replace("1", "10").let { "10 метрів" }, LiveLocation.distance(app, 3.0))
    }
}
