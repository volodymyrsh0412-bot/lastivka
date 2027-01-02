package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.net.Api
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Оновлення поставленого сервера не стирає акаунти й повідомлення.
 * Запускає tools/test-migration.sh: крок 1 — старий сервер (lastivka-server-1) створює дані,
 * крок 2 — новий сервер на тій самій базі перевіряє, що все на місці і нові правила працюють.
 */
class MigrationTest {
    private val server = System.getProperty("lastivka.server").orEmpty()
    private val phase = System.getProperty("lastivka.migration.phase").orEmpty()
    private val stateFile = File(System.getProperty("lastivka.migration.state") ?: "/tmp/lastivka-migration.json")
    private val password = "стара-база-перевірка-1"

    @BeforeTest fun needServer() { org.junit.jupiter.api.Assumptions.assumeTrue(server.isNotEmpty() && phase.isNotEmpty(), "лише з tools/test-migration.sh") }

    private fun phone(name: String? = null): Messenger {
        val dir = Files.createTempDirectory("lastivka").toFile()
        return Messenger(MemoryStore(), Api(server), Crypto.random(32), File(dir, "files")).also { if (name != null) it.register(name) }
    }

    private fun api(token: String) = Api(server).also { it.token = token }

    @Test fun oldDataSurvivesServerUpdate() {
        if (phase == "1") {
            val a = phone("Анна"); val b = phone("Борис")
            val inv = a.createInvite(); b.acceptInvite(inv.code); a.sync(); b.sync()
            a.sendText(b.userId, "перше до оновлення"); a.sendText(b.userId, "друге до оновлення")
            a.setMasterPassword(password, "квітка")
            val g = a.createGroup("Стара група", listOf(b.userId))
            val inbox = api(b.store.get("token")!!).get("/v1/inbox").getJSONArray("messages")
            // 14: кімната «Вітальні» старого сервера (є з 12) з оголошенням — має стати першою кімнатою коридору.
            val oldRoom = runCatching {
                val ra = api(a.store.get("token")!!)
                val rid = ra.post("/v1/rooms", JSONObject().put("name", "Стара кімната").put("nick", "Аня")).getString("room")
                ra.post("/v1/rooms/$rid/board", JSONObject().put("op", "add").put("text", "оголошення до оновлення"))
                rid
            }.onFailure { File("/tmp/lastivka-mig-oldroom.txt").writeText(it.toString()) }.getOrDefault("")
            // Вхід на новому телефоні на старому сервері: питання «Це ви?» ще не відповіли.
            val n = phone(); n.login(a.handle, null, password, "Новий до оновлення")
            stateFile.writeText(JSONObject().put("old_room", oldRoom)
                .put("a", a.userId).put("a_token", a.store.get("token")).put("a_handle", a.handle)
                .put("b", b.userId).put("b_token", b.store.get("token"))
                .put("n_token", n.store.get("token")).put("n_device", n.store.get("device_id")).put("group", g.id)
                .put("bodies", (0 until inbox.length()).map { inbox.getJSONObject(it).optString("body") }.sorted().joinToString("|"))
                .toString())
            return
        }
        val s = JSONObject(stateFile.readText())
        // Повідомлення, які Борис ще не забрав, лишилися ті самі.
        val inbox = api(s.getString("b_token")).get("/v1/inbox").getJSONArray("messages")
        assertEquals(s.getString("bodies"), (0 until inbox.length()).map { inbox.getJSONObject(it).optString("body") }.sorted().joinToString("|"))
        // Акаунти й дружба на місці.
        val friends = api(s.getString("b_token")).get("/v1/friends").getJSONArray("contacts")
        assertTrue((0 until friends.length()).any { friends.getJSONObject(it).getString("user") == s.getString("a") && friends.getJSONObject(it).getString("state") == "friend" })
        assertEquals("Борис", api(s.getString("b_token")).get("/v1/me").getJSONObject("profile").getString("name"))
        assertEquals("квітка", Api(server).post("/v1/login/info", JSONObject().put("handle", s.getString("a_handle"))).getString("hint"))
        // Старий незавершений вхід став окремим непідтвердженим пристроєм, і старий телефон досі може сказати «Ні».
        val oldPhone = api(s.getString("a_token"))
        val pending = assertNotNull(oldPhone.get("/v1/devices/pending").optJSONObject("pending"))
        assertEquals(s.getString("n_device"), pending.getString("device_id"))
        val newPhone = api(s.getString("n_token"))
        newPhone.get("/v1/me") // писати й читати може
        val err = runCatching { newPhone.post("/v1/devices/remove", JSONObject().put("device_id", "x")) }.exceptionOrNull() as? ua.lastivka.core.net.ApiException
        assertEquals("not_confirmed", err?.code)
        oldPhone.post("/v1/devices/answer", JSONObject().put("allow", false).put("device_id", s.getString("n_device")))
        assertEquals(401, (runCatching { newPhone.get("/v1/me") }.exceptionOrNull() as ua.lastivka.core.net.ApiException).status)
        oldPhone.get("/v1/me")
        // 0.3: стара група на місці, нові налаштування мають безпечні значення, а зміни працюють.
        val gid = s.getString("group")
        val info = api(s.getString("b_token")).get("/v1/groups/$gid").getJSONObject("info")
        assertEquals(2, info.getJSONArray("members").length())
        assertEquals(0, info.optInt("slow")); assertEquals(false, info.optBoolean("approve"))
        api(s.getString("b_token")).post("/v1/groups/$gid/send", JSONObject().put("id", "mig-1").put("body", "x"))
        val bSettings = api(s.getString("b_token")).get("/v1/me").optJSONObject("settings")
        if (bSettings != null) assertEquals("friends", bSettings.optString("who_can_add_group", "friends"))
        // 12: стара група після нового сервера лишається групою (не кімнатою), а кімнату «Вітальні» створити можна.
        val b = api(s.getString("b_token"))
        assertEquals(0, b.get("/v1/rooms").getJSONArray("rooms").length())
        val room = b.post("/v1/rooms", JSONObject().put("name", "Після оновлення").put("nick", "Борис")).getJSONObject("info")
        assertEquals("Після оновлення", room.getString("name"))
        assertEquals(2, b.get("/v1/groups/$gid").getJSONObject("info").getJSONArray("members").length())
        // 14: стара кімната стала коридором з першою кімнатою під тим самим номером; оголошення на місці;
        // старі програми (шлях /v1/rooms) бачать її як раніше.
        val oldRoom = s.optString("old_room")
        if (oldRoom.isNotEmpty()) {
            val a = api(s.getString("a_token"))
            val halls = a.get("/v1/halls").getJSONArray("halls")
            val h = (0 until halls.length()).map { halls.getJSONObject(it) }.single { it.getString("id") == oldRoom }
            assertEquals("Стара кімната", h.getString("name"))
            val rooms = h.getJSONArray("rooms")
            assertEquals(1, rooms.length())
            assertEquals(oldRoom, rooms.getJSONObject(0).getString("id"))
            assertEquals("Стара кімната", rooms.getJSONObject(0).getString("name"))
            assertEquals("оголошення до оновлення", h.getJSONArray("board").getJSONObject(0).getString("text"))
            assertEquals("Аня", h.getString("nick"))
            val legacy = a.get("/v1/rooms").getJSONArray("rooms")
            assertTrue((0 until legacy.length()).any { legacy.getJSONObject(it).getString("id") == oldRoom && legacy.getJSONObject(it).getString("name") == "Стара кімната" })
            // Друга кімната в старому коридорі створюється.
            val r2 = a.post("/v1/halls/$oldRoom/addroom", JSONObject().put("name", "Друга").put("cap", 6))
            assertEquals(2, r2.getJSONObject("info").getJSONArray("rooms").length())
        }
    }
}
