package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.net.Api
import ua.lastivka.core.net.ApiException
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Вхід на новому телефоні (виправлення 0.2, пункти А1–А4) проти справжнього сервера на цьому комп'ютері.
 * Сервер запущено з TEST_HOOKS=1: можна підмінити адресу (x-test-ip) і зсунути час пристроїв.
 */
class LoginSecurityTest {
    private val server = System.getProperty("lastivka.server").orEmpty()
    private val password = "соняшник-над-ставком-7"
    private val day = 24L * 3600 * 1000

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty(), "сервер не запущено") }

    private fun phone(ip: String, name: String? = null): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        val m = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files"))
        m.api.extraHeaders["x-test-ip"] = ip
        if (name != null) m.register(name)
        return m
    }

    private fun owner(ip: String): Messenger = phone(ip, "Власник").also { it.setMasterPassword(password, "") }

    private fun newPhone(owner: Messenger, ip: String, name: String, pass: String = password): Messenger =
        phone(ip).also { it.login(owner.handle, null, pass, name) }

    private val Messenger.deviceId get() = store.get("device_id")!!
    private fun Messenger.shift(ms: Long) = api.post("/v1/test/shift", JSONObject().put("ms", ms))
    private fun Messenger.pending(): JSONObject? = api.get("/v1/devices/pending").optJSONObject("pending")
    private fun code(block: () -> Unit): String = assertFailsWith<ApiException> { block() }.code

    /** А1: телефон, яким користуються 10 днів, не зникає після входу на новому і може сказати «Ні». */
    @Test fun a1_oldPhoneOlderThanSevenDaysStillGetsTheQuestion() {
        val o = owner("10.1.0.1")
        o.shift(10 * day) // перший вхід 10 днів тому
        val n = newPhone(o, "10.1.0.2", "Чужий телефон")
        val p = assertNotNull(o.pending(), "старий телефон має отримати питання «Це ви?»")
        assertEquals(n.deviceId, p.getString("device_id"))
        val r = o.answerLogin(false, n.deviceId)
        assertEquals(n.deviceId, r.getString("blocked"))
        o.api.get("/v1/me") // старий знову робочий
        assertEquals("unauthorized", code { n.api.get("/v1/me") })
    }

    /** А1: 7 днів рахуються від входу на новому телефоні, а не від першого входу старого. */
    @Test fun a1_sevenDaysCountFromTheLogin() {
        val o = owner("10.1.1.1")
        o.shift(30 * day)
        val n1 = newPhone(o, "10.1.1.2", "Новий 1")
        n1.shift(6 * day) // минуло 6 днів після входу: ще можна відповісти
        newPhone(o, "10.1.1.3", "Новий 2")
        assertNotNull(o.pending())
    }

    /** А2: непідтверджений новий телефон читає й пише, але не змінює акаунт. */
    @Test fun a2_unconfirmedPhoneCannotTakeOverTheAccount() {
        val o = owner("10.2.0.1")
        val t = newPhone(o, "10.2.0.2", "Телефон зловмисника")
        assertTrue(t.loginUnconfirmed)
        t.api.get("/v1/inbox") // читати можна
        t.api.get("/v1/me")
        assertEquals("not_confirmed", code { t.api.post("/v1/devices/remove", JSONObject().put("device_id", o.deviceId)) })
        assertEquals("not_confirmed", code { t.api.post("/v1/password", JSONObject().put("verifier", "x".repeat(64)).put("hint", "")) })
        assertEquals("not_confirmed", code { t.api.put("/v1/me/keys", JSONObject().put("ed25519", "a").put("curve25519", "b")) })
        assertEquals("not_confirmed", code { t.api.put("/v1/me", JSONObject().put("handle", "zlodii12345")) })
        assertEquals("not_confirmed", code { t.api.post("/v1/google/link", JSONObject().put("ticket", "t")) })
        assertEquals("not_confirmed", code { t.api.delete("/v1/me") })
        assertEquals("not_confirmed", code { t.api.post("/v1/login/unlock") })
        // Старий телефон на місці й може відповісти «Ні».
        assertNotNull(o.pending())
        o.answerLogin(false, t.deviceId)
        assertEquals("unauthorized", code { t.api.get("/v1/me") })
    }

    /** А2: після «Так» зі старого телефона обмеження знімається. */
    @Test fun a2_yesFromOldPhoneLiftsTheLimits() {
        val o = owner("10.2.1.1")
        val n = newPhone(o, "10.2.1.2", "Мій новий телефон")
        o.answerLogin(true, n.deviceId)
        n.api.post("/v1/password", JSONObject().put("verifier", Crypto.loginVerifier(n.userId, password)).put("hint", ""))
        assertEquals("unauthorized", code { o.api.get("/v1/me") }) // старий телефон вимкнено: робочий лише один
    }

    /** А2: якщо старий телефон загублено, обмеження знімається через добу. */
    @Test fun a2_limitsLiftAfterADayIfOldPhoneIsLost() {
        val o = owner("10.2.2.1")
        val n = newPhone(o, "10.2.2.2", "Новий, старий загублено")
        assertEquals("not_confirmed", code { n.api.post("/v1/devices/remove", JSONObject().put("device_id", o.deviceId)) })
        n.shift(25L * 3600 * 1000)
        n.api.post("/v1/devices/remove", JSONObject().put("device_id", o.deviceId))
        assertEquals("unauthorized", code { o.api.get("/v1/me") })
    }

    /** А3: відповідати можуть лише пристрої, яким довіряли до входу. Кожен вхід окремо. */
    @Test fun a3_onlyTrustedDevicesCanAnswer() {
        val o = owner("10.3.0.1")
        val t = newPhone(o, "10.3.0.2", "Чужий")
        val n = newPhone(o, "10.3.0.3", "Мій другий вхід") // чужий тепер «старий», але не довірений
        // Чужий не може сам натиснути «Ні» і повернути собі доступ.
        assertEquals("not_trusted", code { t.answerLogin(false, n.deviceId) })
        assertNull(t.pending())
        // Обидва входи збережено окремо.
        val all = o.api.get("/v1/devices/pending")
        assertNotNull(all.optJSONObject("pending"))
        // Власник блокує саме чужого.
        val r = o.answerLogin(false, t.deviceId)
        assertEquals(t.deviceId, r.getString("blocked"))
        assertEquals("unauthorized", code { t.api.get("/v1/me") })
        // Свій новий телефон власник підтверджує окремо.
        o.answerLogin(true, n.deviceId)
        n.api.post("/v1/password", JSONObject().put("verifier", Crypto.loginVerifier(n.userId, password)).put("hint", ""))
    }

    /** А4: чужі помилки з однієї адреси не закривають вхід власнику з іншої. */
    @Test fun a4_wrongPasswordsFromOneAddressDoNotLockTheOwner() {
        val o = owner("10.4.0.1")
        repeat(5) { assertEquals("wrong_password", code { newPhone(o, "10.4.0.66", "Злом", "неправильно-$it") }) }
        assertEquals("locked", code { newPhone(o, "10.4.0.66", "Злом", password) })
        // Власник з іншої адреси входить одразу.
        val n = newPhone(o, "10.4.0.2", "Власник, новий телефон")
        assertNotNull(n.userId)
    }

    /** А4: багато помилок з різних адрес лише сповільнюють вхід, а довірений телефон знімає і блок, і сповільнення. */
    @Test fun a4_manyAddressesSlowDownAndTrustedPhoneUnlocks() {
        val o = owner("10.4.1.1")
        for (i in 0 until 12) assertEquals("wrong_password", code { newPhone(o, "10.4.9.${i / 4}", "Злом", "неправильно-$i") })
        // адреса 10.4.9.0..2 мають по 4 помилки, ще одна — і заблокується
        repeat(1) { assertEquals("wrong_password", code { newPhone(o, "10.4.9.7", "Злом", "ні") }) }
        assertTrue(o.devices().optBoolean("login_locked"), "акаунт має показати, що вхід сповільнено")
        val t0 = System.currentTimeMillis()
        assertEquals("wrong_password", code { newPhone(o, "10.4.9.8", "Злом", "ні") })
        assertTrue(System.currentTimeMillis() - t0 >= 1000, "вхід має бути сповільнений")
        o.unlockLogin()
        val t1 = System.currentTimeMillis()
        val n = newPhone(o, "10.4.1.2", "Власник")
        assertTrue(System.currentTimeMillis() - t1 < 3000, "після дозволу вхід без затримки")
        assertNotNull(n.userId)
    }
}
