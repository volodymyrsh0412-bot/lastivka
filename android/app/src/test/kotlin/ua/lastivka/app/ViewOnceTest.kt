package ua.lastivka.app

import android.content.Intent
import android.view.WindowManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.lastivka.core.model.Media
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import java.io.File

/** 12 (ніч), розділ 22.3: екран «один раз» без знімків екрана, після закриття файлу немає. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewOnceTest {
    @Test fun secureAndGoneAfterClose() {
        val app = RuntimeEnvironment.getApplication() as LastivkaApp
        val m = app.messenger
        m.store.saveContact(ua.lastivka.core.model.Contact("u1", "Оля", "friend")); m.ensureDirectChat("u1")
        val f = File(app.filesDir, "media/x.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(100)) }
        val msg = Message(chatId = "u1", msgId = "o1", sender = "u1", ts = 1, kind = MsgKind.PHOTO, text = "", status = MsgStatus.RECEIVED,
            media = Media(name = "x.jpg", local = f.absolutePath), extra = JSONObject().put("once", true))
        m.store.addMessage(msg)
        val c = Robolectric.buildActivity(ViewOnceActivity::class.java, Intent(app, ViewOnceActivity::class.java).putExtra("chat", "u1").putExtra("msg", "o1").putExtra("file", f.absolutePath)).setup()
        assertTrue(c.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        c.pause().stop().destroy()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        Thread.sleep(300)
        assertFalse(f.exists())
        val after = m.store.message("u1", "o1")!!
        assertTrue(m.onceOpened(after)); assertEquals(null, after.media)
        assertEquals(null, m.forward(after, "u1"))
    }
}
