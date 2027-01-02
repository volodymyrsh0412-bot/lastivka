package ua.lastivka.app

import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import ua.lastivka.core.NikaHelper
import java.util.concurrent.TimeUnit

/** 12 (ніч), розділ 24.6: помічник Ніка з несправжньою Нікою: відповіді, усі помилки, Ніка зникла посеред роботи. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LastivkaApp::class)
class NikaHelpTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val comp = ComponentName("ua.nika.app", "com.google.android.accessibility.talkback.lastivka.NikaHelperService")
    private val got = ArrayList<Bundle>()
    /** Що відповідає несправжня Ніка: null — мовчить. */
    private var answer: ((Bundle) -> Bundle?) = { d -> Bundle().apply { putString("id", d.getString("id")); putBoolean("ok", true); putString("text", "на фото кіт"); putString("error", "") } }

    private val fake = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val d = Bundle(msg.data); got.add(d)
            val reply = answer(d) ?: return
            msg.replyTo.send(Message.obtain().apply { what = 2; data = reply })
        }
    })

    private fun install(sig: String) {
        val pm = shadowOf(ctx.packageManager)
        @Suppress("DEPRECATION")
        val si = android.content.pm.SigningInfo()
        shadowOf(si).setSignatures(arrayOf(Signature(sig)))
        pm.installPackage(PackageInfo().apply { packageName = "ua.nika.app"; signatures = arrayOf(Signature(sig)); signingInfo = si })
        pm.addOrUpdateService(ServiceInfo().apply { packageName = comp.packageName; name = comp.className })
        pm.addIntentFilterForService(comp, IntentFilter(NikaHelper.ACTION))
        shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(comp, fake.binder)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun run(command: String = "describe_image", extras: Bundle = Bundle()): NikaHelp.Result? {
        var r: NikaHelp.Result? = null
        NikaHelp.request(ctx, command, NikaHelper.LOCAL, extras) { r = it }
        idle(); idle()
        return r
    }

    @Before fun setUp() { NikaHelp.resetForTest(); ctx.getSharedPreferences("nika", 0).edit().clear().commit() }
    @After fun tearDown() = NikaHelp.resetForTest()

    @Test fun answerComesBack() {
        install("3082010a")
        val r = run("describe_image", Bundle().apply { putString("to", "uk") })
        assertTrue(r!!.ok); assertEquals("на фото кіт", r.text)
        val sent = got.single()
        assertEquals(1, sent.getInt("version")); assertEquals("describe_image", sent.getString("command")); assertEquals("local", sent.getString("mode"))
        assertEquals("uk", sent.getString("to"))
    }

    @Test fun everyErrorOfNikaIsPassedOn() {
        install("3082010a")
        for (e in listOf("not_allowed", "no_model", "no_key", "no_memory", "busy", "offline", "limit", "too_long", "failed")) {
            answer = { d -> Bundle().apply { putString("id", d.getString("id")); putBoolean("ok", false); putString("text", ""); putString("error", e) } }
            val r = run("translate", Bundle().apply { putString("text", "hello") })
            assertFalse(e, r!!.ok); assertEquals(e, r.error)
            assertTrue(NikaHelp.errorText(ctx, e).isNotBlank())
        }
    }

    @Test fun nikaDisappearsInTheMiddle() {
        install("3082010a")
        answer = { null } // Ніка отримала і мовчить
        var r: NikaHelp.Result? = null
        NikaHelp.request(ctx, "voice_to_text", NikaHelper.LOCAL) { r = it }
        idle()
        assertEquals(null, r)
        for (c in shadowOf(RuntimeEnvironment.getApplication()).boundServiceConnections) c.onServiceDisconnected(comp)
        idle()
        assertEquals("gone", r!!.error)
    }

    @Test fun silentNikaTimesOut() {
        install("3082010a")
        answer = { null }
        NikaHelp.timeoutMs = 1000
        var r: NikaHelp.Result? = null
        NikaHelp.request(ctx, "ask", NikaHelper.LOCAL, Bundle().apply { putString("text", "q") }) { r = it }
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals("timeout", r!!.error)
    }

    @Test fun anotherSignatureGetsNothing() {
        install("3082010a")
        assertTrue(run()!!.ok) // перший раз підпис запам'ятовується, як у NikaService
        got.clear(); NikaHelp.resetForTest()
        install("3082010b") // інша програма під тією самою назвою
        val r = run()
        assertEquals("not_allowed", r!!.error)
        assertTrue(got.isEmpty())
    }

    @Test fun cancelAnswersAtOnce() {
        install("3082010a")
        answer = { null }
        var r: NikaHelp.Result? = null
        val id = NikaHelp.request(ctx, "describe_image", NikaHelper.LOCAL) { r = it }
        idle()
        NikaHelp.cancel(ctx, id); idle()
        assertEquals("cancelled", r!!.error)
        assertEquals("cancel", got.last().getString("command"))
    }

    @Test fun noNikaNoSection() {
        assertFalse(NikaHelp.installed(ctx))
        assertEquals(NikaHelper.OFF, NikaHelp.mode(ctx))
    }
}
