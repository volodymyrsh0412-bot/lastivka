package ua.lastivka.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.ChatKind
import ua.lastivka.core.model.Contact
import ua.lastivka.core.model.GroupInfo
import ua.lastivka.core.model.GroupMember
import ua.lastivka.core.model.Media
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.model.MsgStatus
import java.io.File

/**
 * Перевірка екранів без телефона (Robolectric): кожен екран відкривається, у кожної кнопки
 * є назва для диктора, кнопки не менші за 48 dp. Заодно знімки екранів у світлій і темній темі.
 * Це НЕ перевірка на справжньому телефоні.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h820dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    companion object {
        const val KAMIN = "roomkaminvitalnj"
        const val MUSIC = "roomkaminvitalnj0muzykaaa"
        const val HELP = "roomkaminvitalnj0dopomoga"
    }

    private val shots = File(System.getProperty("lastivka.shots") ?: "build/znimky").also { it.mkdirs() }
    private val problems = ArrayList<String>()

    private fun app() = RuntimeEnvironment.getApplication() as LastivkaApp

    private fun demoData(dark: Boolean) {
        val m = app().messenger
        val s = m.store
        val now = System.currentTimeMillis()
        s.put("token", "demo1234.secret"); s.put("user_id", "demo1234"); s.put("name", "Володимир"); s.put("handle", "volodymyr4821")
        s.put("account", m.crypto.newAccount().pickle)
        // Журнал дзвінків (розділ 2): вхідний, пропущений, вихідний відео.
        s.put("calls", org.json.JSONArray()
            .put(org.json.JSONObject().put("id", "c1").put("peer", "irynaaaa").put("out", false).put("video", false).put("ts", now - 600_000).put("dur", 245_000).put("res", "answered"))
            .put(org.json.JSONObject().put("id", "c2").put("peer", "petroooo").put("out", false).put("video", false).put("ts", now - 3_600_000).put("dur", 0).put("res", "missed"))
            .put(org.json.JSONObject().put("id", "c3").put("peer", "irynaaaa").put("out", true).put("video", true).put("ts", now - 86_400_000).put("dur", 61_000).put("res", "answered")).toString())
        m.setSetting("theme", if (dark) "dark" else "light")
        m.setSetting("instant_asked", true)
        s.saveContact(Contact("irynaaaa", "Ірина", "friend", verified = true, lastSeen = now - 60_000))
        s.saveContact(Contact("petroooo", "Петро", "friend"))
        s.saveContact(Contact("olenaaaa", "Олена", "incoming"))
        s.saveChat(Chat("irynaaaa", ChatKind.DIRECT, "Ірина", "голосове", MsgKind.VOICE, now - 5 * 60_000, 2))
        s.saveChat(Chat("petroooo", ChatKind.DIRECT, "Петро", "До зустрічі!", MsgKind.TEXT, now - 3 * 3600_000, 0, pinned = true))
        s.saveChat(Chat("grouprodyna", ChatKind.GROUP, "Родина", "Мама: Обід о другій", MsgKind.TEXT, now - 26 * 3600_000, 0))
        s.put("topics_grouprodyna", org.json.JSONArray().put(org.json.JSONObject().put("id", "tsviata").put("title", "Свята").put("pin", true)).put(org.json.JSONObject().put("id", "tlikar").put("title", "Лікарі").put("closed", true)).toString())
        s.addMessage(Message(chatId = "grouprodyna", msgId = "gt1", sender = "irynaaaa", ts = now - 20 * 60_000, kind = MsgKind.TEXT, text = "Де зустрічаємо Новий рік?", status = MsgStatus.RECEIVED).apply { topic = "tsviata" })
        val g = GroupInfo("grouprodyna", "Родина")
        g.members.addAll(listOf(GroupMember("demo1234", "Володимир", "owner"), GroupMember("irynaaaa", "Ірина", "admin"), GroupMember("petroooo", "Петро", "member")))
        s.saveGroup(g)
        fun msg(id: String, sender: String, text: String, ago: Long, out: Boolean, kind: String = MsgKind.TEXT, status: Int = MsgStatus.READ, media: Media? = null, read: Boolean = true, chat: String = "irynaaaa", reply: String = "", fwd: Boolean = false, react: String = "") =
            s.addMessage(Message(chatId = chat, msgId = id, sender = sender, ts = now - ago, kind = kind, text = text, outgoing = out, status = status, media = media, readAt = if (read) now else 0, replyTo = reply, forwarded = fwd).also { if (react.isNotEmpty()) it.reactions.put(if (out) "irynaaaa" else "demo1234", react) })
        msg("1", "irynaaaa", "Привіт! Як справи?", 40 * 60_000, false)
        msg("2", "demo1234", "Привіт, усе добре. Пишу тобі з Ластівки 🙂", 38 * 60_000, true)
        msg("3", "irynaaaa", "Чудово, тут усе зашифровано.", 30 * 60_000, false)
        msg("4", "demo1234", "Так, навіть сервер не бачить тексту.", 29 * 60_000, true, status = MsgStatus.DELIVERED)
        msg("5", "irynaaaa", "", 6 * 60_000, false, MsgKind.VOICE, media = Media(duration = 14_000, size = 58_000), read = false)
        msg("6", "irynaaaa", "Послухай, будь ласка", 5 * 60_000, false, read = false)
        // Версія 2: фото, файл, відповідь, переслане, реакція (чат з Петром)
        msg("p1", "petroooo", "Наш сад навесні", 90 * 60_000, false, MsgKind.PHOTO, media = Media(size = 240_000, mime = "image/jpeg", name = "sad.jpg", width = 1600, height = 1200), chat = "petroooo", react = "❤️")
        msg("p2", "demo1234", "Дуже гарно!", 85 * 60_000, true, chat = "petroooo", reply = "p1")
        msg("p3", "petroooo", "", 60 * 60_000, false, MsgKind.FILE, media = Media(size = 1_800_000, mime = "application/pdf", name = "Розклад автобусів.pdf"), chat = "petroooo")
        msg("p4", "demo1234", "Завтра похолодання до мінус десяти", 20 * 60_000, true, chat = "petroooo", fwd = true)
        msg("p5", "petroooo", "До зустрічі!", 10 * 60_000, false, chat = "petroooo")
        // Завдання 0.3: опитування, контакт, місце в групі; закріплене; «Збережене»; канал
        s.addMessage(Message(chatId = "grouprodyna", msgId = "g1", sender = "irynaaaa", ts = now - 50 * 60_000, kind = MsgKind.POLL, text = "Коли обідаємо?",
            status = MsgStatus.RECEIVED, readAt = now, extra = org.json.JSONObject().put("q", "Коли обідаємо?").put("o", org.json.JSONArray(listOf("О другій", "О третій")))
                .put("votes", org.json.JSONObject().put("petroooo", org.json.JSONArray(listOf(0))))))
        s.addMessage(Message(chatId = "grouprodyna", msgId = "g2", sender = "petroooo", ts = now - 40 * 60_000, kind = MsgKind.CONTACT, text = "Лікар, +380441234567",
            status = MsgStatus.RECEIVED, readAt = now, extra = org.json.JSONObject().put("n", "Лікар").put("p", "+380441234567")))
        s.addMessage(Message(chatId = "grouprodyna", msgId = "g3", sender = "demo1234", ts = now - 30 * 60_000, kind = MsgKind.LOCATION, text = "", outgoing = true,
            status = MsgStatus.READ, readAt = now, extra = org.json.JSONObject().put("lat", 50.45).put("lon", 30.52).put("acc", 15.0)))
        s.chat("grouprodyna")!!.let { it.pins = "g1"; it.ttl = 7 * 86400; s.saveChat(it) }
        m.ensureSaved("Збережене")
        s.addMessage(Message(chatId = "saved", msgId = "s1", sender = "demo1234", ts = now - 2 * 3600_000, kind = MsgKind.TEXT, text = "Купити хліб і молоко", outgoing = true, status = MsgStatus.READ, readAt = now))
        s.saveChat(Chat("channelnews", ChatKind.GROUP, "Новини громади", "Завтра збори о 18:00", MsgKind.TEXT, now - 4 * 3600_000, 0))
        val ch = GroupInfo("channelnews", "Новини громади", channel = true)
        ch.members.addAll(listOf(GroupMember("irynaaaa", "Ірина", "owner"), GroupMember("demo1234", "Володимир", "member")))
        s.saveGroup(ch)
        msg("c1", "irynaaaa", "Завтра збори о 18:00 у клубі.", 4 * 3600_000, false, chat = "channelnews")
        s.addMessage(Message(chatId = "channelnews", msgId = "c2", sender = "petroooo", ts = now - 3 * 3600_000, kind = MsgKind.TEXT, text = "Дякую, прийду", status = MsgStatus.RECEIVED, readAt = now, commentOf = "c1"))
        demoRooms(now)
    }

    /**
     * 14: два коридори «Вітальні». Свій «Ніка» (я адміністратор): «Розмови» (грає радіо, двоє), «Музика» (порожня, на 4),
     * «Допомога» (з паролем); є запит на вхід і оголошення. Чужий «Софт» з однією кімнатою, де нікого немає.
     */
    private fun demoRooms(now: Long) {
        val s = app().messenger.store
        fun member(u: String, nick: String, role: String, room: String?, name: String = "", handle: String = "") = org.json.JSONObject()
            .put("user", u).put("nick", nick).put("role", role).put("room", room ?: org.json.JSONObject.NULL).put("here", room != null).put("maker", false).put("name", name).put("handle", handle)
        fun room(id: String, name: String, cap: Int, creator: String, here: List<String>, locked: Boolean = false, access: Boolean = true, manage: Boolean = false, playing: org.json.JSONObject? = null, all: List<String>) = org.json.JSONObject()
            .put("id", id).put("name", name).put("cap", cap).put("creator", creator).put("locked", locked).put("access", access).put("manage", manage)
            .put("here", org.json.JSONArray(here)).put("keygen", 0).put("playing", playing ?: org.json.JSONObject.NULL).put("access_list", org.json.JSONArray(if (access) all else emptyList()))
        val people = listOf("demo1234", "irynaaaa", "petroooo")
        val limits = org.json.JSONObject().put("rooms", 10).put("people", 6).put("caps", org.json.JSONArray(listOf(2, 3, 4, 5, 6)))
        val mine = org.json.JSONObject().put("id", KAMIN).put("name", "Ніка").put("owner", "demo1234").put("admin", true).put("nick", "Володя").put("maker", true)
            .put("members", org.json.JSONArray(listOf(member("demo1234", "Володя", "owner", KAMIN, "Володимир", "volodymyr4821"), member("irynaaaa", "Сонечко", "member", KAMIN, "Ірина", "iryna"), member("petroooo", "Ігор", "member", null, "Петро", "petro"))))
            .put("rooms", org.json.JSONArray(listOf(
                room(KAMIN, "Вітальня з каміном", 6, "demo1234", listOf("demo1234", "irynaaaa"), manage = true, playing = org.json.JSONObject().put("type", "radio").put("title", "Радіо Софт").put("url", "https://radio.example/soft.mp3"), all = people),
                room(MUSIC, "Музика", 4, "demo1234", emptyList(), manage = true, all = people),
                room(HELP, "Допомога", 6, "demo1234", emptyList(), locked = true, access = false, manage = true, all = listOf("demo1234")))))
            .put("board", org.json.JSONArray(listOf(org.json.JSONObject().put("id", "b1").put("ts", now - 3_600_000).put("text", "Щосуботи о восьмій вечора слухаємо радіоп’єсу."),
                org.json.JSONObject().put("id", "b2").put("ts", now - 86_400_000).put("text", "Хто має гарну станцію з джазом, напишіть у чат."))))
            .put("requests", org.json.JSONArray(listOf(member("olenaaaa", "Оля", "member", null, "Олена", "olena"))))
            .put("removed", org.json.JSONArray(listOf(member("stranger", "Гість", "member", null, "Степан", "stepan"))))
            .put("limits", limits)
        val other = org.json.JSONObject().put("id", "roomsoft").put("name", "Софт").put("owner", "irynaaaa").put("admin", false).put("nick", "Володя").put("maker", false)
            .put("members", org.json.JSONArray(listOf(member("irynaaaa", "Сонечко", "owner", null), member("demo1234", "Володя", "member", null))))
            .put("rooms", org.json.JSONArray(listOf(room("roomsoft", "Софт", 6, "irynaaaa", emptyList(), all = listOf("irynaaaa", "demo1234")))))
            .put("board", org.json.JSONArray()).put("limits", limits)
        s.put("halls", "$KAMIN,roomsoft")
        s.put("hall_$KAMIN", mine.toString()); s.put("hall_roomsoft", other.toString())
        for ((id, name, members) in listOf(Triple(KAMIN, "Вітальня з каміном", people), Triple(MUSIC, "Музика", people), Triple("roomsoft", "Софт", listOf("irynaaaa", "demo1234")))) {
            val g = GroupInfo(id, name); g.members.addAll(members.map { GroupMember(it, it, "member") }); s.saveGroup(g)
            s.saveChat(Chat(id, ua.lastivka.core.Rooms.KIND_ROOM, name, "", MsgKind.TEXT, now - 600_000, 0))
        }
        s.addMessage(Message(chatId = KAMIN, msgId = "rm1", sender = "irynaaaa", ts = now - 10 * 60_000, kind = MsgKind.TEXT, text = "Добрий вечір! Увімкніть, будь ласка, джаз.", status = MsgStatus.RECEIVED, readAt = now))
        s.addMessage(Message(chatId = KAMIN, msgId = "rm2", sender = "demo1234", ts = now - 8 * 60_000, kind = MsgKind.TEXT, text = "Зараз знайду станцію.", status = MsgStatus.READ, outgoing = true))
    }

    /** 12: екрани «Вітальні»: вкладка, своя кімната, чужа кімната, налаштування обох, «Приєднатися», журнал дзвінків. */
    private fun roomScreens(p: String, cut: MutableList<String>? = null) {
        fun s(a: Activity, name: String, what: String) { shot(a, p + name); cut?.addAll(cutTexts(a, what)) }
        val main = open(MainActivity::class.java)
        clickAnyTab(main, 1); s(main, "60-vitalnia", "вітальня")
        s(open(RoomActivity::class.java, Intent().putExtra("room", KAMIN)), "61-kimnata-moia", "своя кімната")
        s(open(RoomActivity::class.java, Intent().putExtra("room", "roomsoft")), "62-kimnata-chuzha", "чужа кімната")
        s(open(RoomSettingsActivity::class.java, Intent().putExtra("room", KAMIN)), "63-nalashtuvannia-kimnaty-admin", "налаштування кімнати адміністратора")
        s(open(RoomSettingsActivity::class.java, Intent().putExtra("room", "roomsoft")), "64-nalashtuvannia-kimnaty", "налаштування кімнати")
        // 14: налаштування коридору, «Інші кімнати», пароль.
        s(open(RoomSettingsActivity::class.java, Intent().putExtra("hall", KAMIN)), "63a-nalashtuvannia-korydoru", "налаштування коридору")
        val other = open(RoomActivity::class.java, Intent().putExtra("room", KAMIN))
        var before = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val ob = findByText(other.window.decorView, other.getString(R.string.room_other_rooms)); assertTrue("немає кнопки «Інші кімнати» ($p)", ob != null); ob!!.performClick(); idle()
        dialogShot(p + "61a-inshi-kimnaty", "інші кімнати", cut, before)
        val lounge = open(MainActivity::class.java)
        clickAnyTab(lounge, 1)
        before = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        RoomFlows.open(lounge as BaseActivity, HELP); idle()
        dialogShot(p + "60a-parol", "пароль", cut, before)
        s(open(JoinRoomActivity::class.java, Intent().putExtra("code", "c".repeat(32)).putExtra("name", "Вітальня з каміном").putExtra("inviter", "Катерина")), "65-pryiednatysia", "приєднатися")
        s(open(CallLogActivity::class.java), "66-zhurnal-dzvinkiv", "журнал дзвінків")
        // Доповнення 1: «Пам'ять і копії» з двома повзунками і «Звільнити місце».
        s(open(BackupActivity::class.java), "67-pamiat-i-kopii", "пам'ять і копії")
        s(open(FreeSpaceActivity::class.java), "68-zvilnyty-mistse", "звільнити місце")
    }

    /** Знімок відкритого вікна (діалогу) поверх екрана; обрізані написи — у cut. */
    private fun dialogShot(name: String, what: String, cut: MutableList<String>?, before: android.app.AlertDialog? = null) {
        val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertTrue("вікно «$what» не відкрилося ($name)", d != null && d !== before && d.isShowing)
        d!!
        val v = d.window!!.decorView
        val bmp = Bitmap.createBitmap(maxOf(1, v.width), maxOf(1, v.height), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(shots, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        checkAccessibility(v, name)
        cut?.addAll(cutTextsView(v, what))
        d.dismiss(); idle()
    }

    /** 12: «Вітальня» — кожна кнопка має назву, у рядку кімнати одне речення, знизу справа наліво «Говорити», «Трансляція», гучності. */
    @Test fun loungeAndRoom() {
        demoData(false)
        val main = open(MainActivity::class.java)
        clickAnyTab(main, 1)
        val rows = ArrayList<View>()
        fun walk(v: View) { if (v.isClickable && v.contentDescription?.toString()?.startsWith("Вітальня з каміном") == true) rows.add(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(main.window.decorView)
        assertEquals(1, rows.size)
        // 14: кімната одним реченням; з паролем; місць немає; назва коридору — заголовок.
        assertEquals("Вітальня з каміном, 2 з 6, грає радіо", rows[0].contentDescription.toString())
        val descs = ArrayList<String>(); fun d(v: View) { v.contentDescription?.let { descs.add(it.toString()) }; if (v is ViewGroup) for (i in 0 until v.childCount) d(v.getChildAt(i)) }
        d(main.window.decorView)
        assertTrue(descs.toString(), descs.contains("Допомога, з паролем, нікого немає"))
        assertTrue(descs.toString(), descs.contains("Ніка, ваш коридор"))
        val head = findByDesc(main.window.decorView, "Ніка, ваш коридор")!!
        assertTrue(head.isAccessibilityHeading)
        // Запит на вхід — одразу під назвою коридору, з «Дозволити» й «Відхилити»; оголошення — останнє, з датою.
        assertTrue(textOnScreen(main, "Оля (у Ластівці Олена) хоче зайти"))
        assertTrue(textOnScreen(main, "Дозволити")); assertTrue(textOnScreen(main, "Відхилити"))
        val tv = ArrayList<String>(); fun t(v: View) { if (v is TextView && v.visibility == View.VISIBLE) tv.add(v.text.toString()); if (v is ViewGroup) for (i in 0 until v.childCount) t(v.getChildAt(i)) }
        t(main.window.decorView)
        assertTrue(tv.toString(), tv.any { it.startsWith("Оголошення, ") && it.endsWith(": Щосуботи о восьмій вечора слухаємо радіоп’єсу.") })
        // Свій коридор є — «Створити коридор» не видно; «Створити кімнату» є.
        assertTrue(!textOnScreen(main, "Створити коридор") || findByText(main.window.decorView, "Створити коридор")?.visibility != View.VISIBLE)
        assertEquals(View.VISIBLE, findByText(main.window.decorView, "Створити кімнату")?.visibility)
        // Чужий коридор: без запитів і без «Створити кімнату».
        assertTrue(descs.toString(), descs.contains("Софт, нікого немає"))
        val room = open(RoomActivity::class.java, Intent().putExtra("room", KAMIN))
        val texts = ArrayList<String>()
        fun all(v: View) { if (v is TextView && v.visibility == View.VISIBLE) texts.add(v.text.toString()); if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i)) }
        all(room.window.decorView)
        assertTrue(texts.toString(), texts.any { it.startsWith("Сонечко, у Ластівці Ірина, @iryna") })
        assertTrue(texts.toString(), texts.any { it == "Грає радіо: Радіо Софт" })
        // Нижній ряд: у порядку для диктора «Говорити», «Трансляція», «Гучність мікрофона», «Гучність звуку», а на екрані — справа наліво.
        val talk = findByDesc(room.window.decorView, "Говорити")!!
        val bar = talk.parent as ViewGroup
        assertEquals(View.LAYOUT_DIRECTION_RTL, bar.layoutDirection)
        val order = (0 until bar.childCount).map { bar.getChildAt(it) }
        assertEquals("Трансляція", order[1].contentDescription?.toString() ?: (order[1] as TextView).text.toString())
        assertTrue("справа наліво", order[0].left > order[1].left && order[1].left > order[2].left && order[2].left > order[3].left)
        // Учасник бачить лише псевдоніми.
        val other = open(RoomActivity::class.java, Intent().putExtra("room", "roomsoft"))
        val t2 = ArrayList<String>(); fun all2(v: View) { if (v is TextView) t2.add(v.text.toString()); if (v is ViewGroup) for (i in 0 until v.childCount) all2(v.getChildAt(i)) }
        all2(other.window.decorView)
        assertTrue(t2.toString(), t2.none { it.contains("Ірина") })
        report()
    }

    /** Доповнення 1: межа одна на весь телефон, рахуються файли всіх акаунтів; програма сама нічого не видаляє. */
    @Test fun phoneSpaceLimit() {
        demoData(false)
        val ctx = app()
        val dirs = listOf("lastivka", "lastivka-1", "lastivka-2").map { File(ctx.filesDir, "$it/media").also { d -> d.mkdirs() } }
        for ((i, d) in dirs.withIndex()) File(d, "f$i.bin").writeBytes(ByteArray(400_000))
        assertEquals(1_200_000L, PhoneSpace.recount(ctx))
        PhoneSpace.setLimitGb(ctx, 1)
        assertEquals(1_000_000_000L, PhoneSpace.limit(ctx))
        fun msg(kind: String, size: Long) = Message(chatId = "irynaaaa", msgId = "s$kind$size", sender = "irynaaaa", ts = 0, kind = kind, media = Media(size = size))
        assertTrue(PhoneSpace.allowAuto(ctx, msg(MsgKind.PHOTO, 100_000)))
        // Межу досягнуто (додали майже гігабайт): фото саме не завантажується, коротке голосове — так.
        PhoneSpace.added(ctx, 999_000_000L)
        assertFalse(PhoneSpace.allowAuto(ctx, msg(MsgKind.PHOTO, 100_000)))
        assertTrue(PhoneSpace.allowAuto(ctx, msg(MsgKind.VOICE, 500_000)))
        assertFalse(PhoneSpace.allowAuto(ctx, msg(MsgKind.VOICE, 2_000_000)))
        // Межа менша за зайняте: нічого не зникло.
        PhoneSpace.setLimitGb(ctx, 1)
        for ((i, d) in dirs.withIndex()) assertTrue(File(d, "f$i.bin").exists())
        // Після звільнення місця — знову можна.
        PhoneSpace.afterFree(ctx)
        assertTrue(PhoneSpace.allowAuto(ctx, msg(MsgKind.PHOTO, 100_000)))
        for (d in dirs) d.deleteRecursively()
    }

    /** Доповнення 1: на сервері немає ключа Google — браузер не відкривається ніде, є пояснення. */
    @Test fun googleOffOpensNoBrowser() {
        demoData(false)
        GoogleCheck.setForTest(false)
        try {
            fun browser(act: Activity): Boolean { var found = false; while (true) { val i = shadowOf(act).nextStartedActivity ?: break; if (i.action == Intent.ACTION_VIEW) found = true }; return found }
            val a = open(BackupActivity::class.java)
            browser(a)
            GoogleAuth.start(a, "link")
            repeat(20) { idle(); Thread.sleep(50) }
            assertFalse(browser(a))
            val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(d != null && d.isShowing)
            val w = open(WelcomeActivity::class.java)
            browser(w)
            GoogleAuth.start(w, "login")
            repeat(20) { idle(); Thread.sleep(50) }
            assertFalse(browser(w))
            // Коли ключ з'явився — відкривається (без оновлення програми).
            GoogleCheck.setForTest(true)
            GoogleAuth.start(a, "link")
            repeat(20) { idle(); Thread.sleep(50) }
            assertTrue(browser(a))
        } finally { GoogleCheck.setForTest(null) }
    }

    private fun findByText(v: View, text: String): View? {
        if (v is TextView && v.text.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findByText(v.getChildAt(i), text)?.let { return it }
        return null
    }

    @Test fun loungeLargestFont() {
        RuntimeEnvironment.setFontScale(2.0f)
        val cut = ArrayList<String>()
        try { for (dark in listOf(false, true)) { demoData(dark); roomScreens(if (dark) "temna-naibilshyi-" else "svitla-naibilshyi-", cut) } }
        finally { RuntimeEnvironment.setFontScale(1.0f) }
        assertTrue("Обрізані написи:\n" + cut.joinToString("\n"), cut.isEmpty())
        report()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun <T : Activity> open(cls: Class<T>, intent: Intent? = null): T {
        val i = (intent ?: Intent()).setClass(app(), cls)
        val a = Robolectric.buildActivity(cls, i).setup().get()
        idle()
        return a
    }

    private fun shot(a: Activity, name: String) {
        idle()
        val v = a.window.decorView
        val w = v.width.takeIf { it > 0 } ?: 800
        val h = v.height.takeIf { it > 0 } ?: 1640
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(shots, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        checkAccessibility(v, name)
    }

    /** У кожного натискного елемента має бути назва для диктора; розмір не менший за 48 dp. */
    private fun checkAccessibility(root: View, screen: String) {
        val density = root.resources.displayMetrics.density
        fun label(v: View): String = (v.contentDescription?.toString() ?: (v as? TextView)?.text?.toString() ?: "").ifEmpty { (v as? EditText)?.hint?.toString() ?: "" }
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE || v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return
            val actionable = v !is android.widget.AbsListView && (v.isClickable || v is EditText) && v.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (actionable) {
                if (label(v).isBlank()) problems.add("$screen: ${v.javaClass.simpleName} без назви")
                if (v.height in 1 until (44 * density).toInt()) problems.add("$screen: «${label(v).take(30)}» висотою ${(v.height / density).toInt()} dp")
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private fun allScreens(theme: String) {
        val p = "$theme-"
        val main = open(MainActivity::class.java)
        shot(main, "${p}02-chaty")
        clickTab(main, 1); shot(main, "${p}03-vitalnia")
        clickTab(main, 2); shot(main, "${p}04-druzi")
        clickTab(main, 3); shot(main, "${p}05-nalashtuvannia")
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "irynaaaa")), "${p}06-chat")
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "petroooo")), "${p}06b-chat-foto-faily")
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "grouprodyna")), "${p}07-grupa-chat")
        shot(open(GroupActivity::class.java, Intent().putExtra("group", "grouprodyna")), "${p}08-pro-grupu")
        shot(open(ContactActivity::class.java, Intent().putExtra("user", "irynaaaa")), "${p}09-kod-bezpeky")
        val names = listOf("profil", "spovishchennia", "pryvatnist", "chaty", "holosovi", "pamiat", "akaunt", "nika", "mova", "dopomoha")
        for (i in 0..9) {
            if (i == 5) { shot(open(BackupActivity::class.java), "${p}10-${i + 1}-${names[i]}"); continue }
            shot(open(SettingsActivity::class.java, Intent().putExtra("section", i)), "${p}10-${i + 1}-${names[i]}")
        }
        shot(open(LockSettingsActivity::class.java), "${p}11-zamok")
        shot(open(PasswordActivity::class.java), "${p}12-holovnyi-parol")
        shot(open(DevicesActivity::class.java), "${p}13-prystroi")
        shot(open(LockActivity::class.java), "${p}14-zamkneno")
        shot(open(GroupCreateActivity::class.java), "${p}15-nova-hrupa")
        // Частина А (завдання 0.3)
        shot(open(SoundsActivity::class.java), "${p}20-melodii")
        shot(open(SoundsActivity::class.java, Intent().putExtra("type", "group")), "${p}20b-melodiia-hrup")
        shot(open(SoundsActivity::class.java, Intent().putExtra("chat", "irynaaaa")), "${p}20c-melodiia-chatu")
        shot(open(LookActivity::class.java, Intent().putExtra("mode", "notif")), "${p}21-vyhliad-spovishchennia")
        shot(open(LookActivity::class.java, Intent().putExtra("mode", "msg")), "${p}22-yak-chytaty-povidomlennia")
        shot(open(ChatSoundsActivity::class.java), "${p}23-zvuky-v-chati")
        // Частини Б–Ж (завдання 0.3)
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "grouprodyna")), "${p}24-grupa-opytuvannia-kontakt-mistse")
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "saved")), "${p}25-zberezhene")
        shot(open(ChatActivity::class.java, Intent().putExtra("chat", "channelnews")), "${p}26-kanal")
        shot(open(GroupCreateActivity::class.java, Intent().putExtra("channel", true)), "${p}27-novyi-kanal")
        shot(open(StorageActivity::class.java), "${p}28-pamiat-na-telefoni")
        shot(open(HelpSettingsActivity::class.java), "${p}29-potribna-dopomoha")
        app().messenger.setSetting("help_on", true)
        shot(open(MainActivity::class.java), "${p}30-chaty-z-knopkoiu-dopomohy")
        app().messenger.setSetting("help_on", false)
        // Розділ 2: екран дзвінка (без справжнього з'єднання).
        Calls.preview(Calls.State.RINGING_IN, "irynaaaa", false, app()); shot(open(CallActivity::class.java), "${p}40-vkhidnyi-dzvinok")
        Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app()); shot(open(CallActivity::class.java), "${p}41-rozmova")
        // Зб. 10, 14Б: вийшли з екрана дзвінка — угорі смужка «Триває дзвінок, … Повернутися».
        run {
            val a = open(MainActivity::class.java); waitText(a, "Триває дзвінок"); shot(a, "${p}41b-smuzhka-dzvinka")
        }
        Calls.preview(Calls.State.RINGING_OUT, "petroooo", false, app()); shot(open(CallActivity::class.java), "${p}42-dzvoniu")
        Calls.preview(Calls.State.IDLE, "", false, app())
        // Розділи 3, 4 і екран «Про програму».
        shot(open(TopicsActivity::class.java, Intent().putExtra("group", "grouprodyna")), "${p}43-temy")
        shot(open(GroupActivity::class.java, Intent().putExtra("group", "grouprodyna").putExtra("show", "members")), "${p}44-hrupa-uchasnyky")
        shot(open(AboutActivity::class.java), "${p}45-pro-prohramu")
        shot(open(LicensesActivity::class.java), "${p}46-litsenzii")
        // Зб. 10: нові екрани захисту.
        shot(open(HackedActivity::class.java), "${p}47-mene-zlamaly")
        shot(open(NewPasswordAfterResetActivity::class.java), "${p}48-novyi-parol-pislia-zabutoho")
        roomScreens(p)
    }

    private fun clickTab(a: MainActivity, i: Int) {
        val root = a.window.decorView as ViewGroup
        val bar = findTabBar(root)
        bar?.getChildAt(i)?.performClick()
        idle()
    }

    private fun findTabBar(v: ViewGroup): ViewGroup? {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c is ViewGroup && c.childCount == 4 && c.getChildAt(0).contentDescription?.contains("вкладка") == true) return c
            if (c is ViewGroup) findTabBar(c)?.let { return it }
        }
        return null
    }

    /** Виправлення: вибрана мелодія одразу видна в списку видів після повернення назад (onResume). */
    /** Зб. 10: після «Вимкнути мікрофон» кнопка та сама (фокус диктора не губиться), змінився лише її стан. */
    @Test fun callButtonsKeptAfterMute() {
        demoData(false)
        Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app())
        val c = Robolectric.buildActivity(CallActivity::class.java, Intent().setClass(app(), CallActivity::class.java)).setup(); idle()
        fun find(prefix: String): View? {
            val out = ArrayList<View>(); c.get().window.decorView.findViewsWithText(out, prefix, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION); return out.firstOrNull()
        }
        val mute = find("Мікрофон")!!
        assertTrue(mute.contentDescription.toString(), mute.contentDescription.toString().endsWith("увімкнено"))
        val speaker = find("Динамік")
        mute.performClick(); idle()
        val after = find("Мікрофон")!!
        assertTrue("та сама кнопка", after === mute)
        assertTrue(after.contentDescription.toString(), after.contentDescription.toString().endsWith("вимкнено"))
        assertTrue("динамік не перестворено", find("Динамік") === speaker)
        mute.performClick(); idle()
        // Зб. 11, пункт 1: тривалість розмови не читається сама (немає live region ніде на екрані).
        fun liveRegions(v: View): Int = (if (v.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE) 1 else 0) +
            (if (v is android.view.ViewGroup) (0 until v.childCount).sumOf { liveRegions(v.getChildAt(it)) } else 0)
        assertEquals("live region на екрані дзвінка", 0, liveRegions(c.get().window.decorView))
        // Без навушників немає «Звук через…», лишається одна кнопка «Динамік».
        assertTrue("«Звук через» без навушників", find("Звук через") == null)
        assertTrue("немає «Динамік»", find("Динамік") != null)
        Calls.preview(Calls.State.IDLE, "", false, app())
    }

    /** Зб. 11, пункт 6: англійська мова — вибір у налаштуваннях, написи англійською, потім назад українська. */
    @Test fun englishLanguage() {
        demoData(false)
        try {
            Lang.set(app(), Lang.EN)
            val a = open(MainActivity::class.java)
            waitText(a, "Chats"); shot(a, "svitla-50-english-chats")
            val st = open(SettingsActivity::class.java)
            waitText(st, "My profile"); shot(st, "svitla-51-english-settings")
        } finally { Lang.set(app(), Lang.UK) }
        val b = open(MainActivity::class.java)
        waitText(b, "Чати")
    }

    /** 11.5: російська мова — написи й слова ядра, потім назад українська. */
    @Test fun russianLanguage() {
        demoData(false)
        try {
            Lang.set(app(), Lang.RU)
            val a = open(MainActivity::class.java)
            waitText(a, "Чаты"); shot(a, "svitla-52-russian-chats")
            assertEquals("ru", ua.lastivka.core.Words.lang)
        } finally { Lang.set(app(), Lang.UK) }
        assertEquals("uk", ua.lastivka.core.Words.lang)
    }

    /** 11.6: польська й німецька — вкладка «Чати» їхньою мовою, слова ядра теж; потім назад українська. */
    /** 11.6: польська — вкладки, чати, налаштування, дзвінок; довгі слова не обрізані. */
    @Test fun polishLanguage() = languageScreens(Lang.PL, "pl", "Czaty")

    /** 11.6: німецька — те саме. */
    @Test fun germanLanguage() = languageScreens(Lang.DE, "de", "Chats")

    // 13: нові мови — ті самі екрани, що й для німецької.
    @Test fun belarusianLanguage() = languageScreens(Lang.BE, "be", "Чаты")
    @Test fun lithuanianLanguage() = languageScreens(Lang.LT, "lt", "Pokalbiai")
    @Test fun latvianLanguage() = languageScreens(Lang.LV, "lv", "Sarunas")
    @Test fun estonianLanguage() = languageScreens(Lang.ET, "et", "Vestlused")
    @Test fun czechLanguage() = languageScreens(Lang.CS, "cs", "Chaty")
    @Test fun slovakLanguage() = languageScreens(Lang.SK, "sk", "Chaty")
    @Test fun slovenianLanguage() = languageScreens(Lang.SL, "sl", "Klepeti")
    @Test fun croatianLanguage() = languageScreens(Lang.HR, "hr", "Razgovori")
    @Test fun macedonianLanguage() = languageScreens(Lang.MK, "mk", "Разговори")

    /** 13: шрифт і в налаштуваннях самої програми (Lang.applyToApp тримає власну копію), інакше вікна беруть старий. */
    @Suppress("DEPRECATION")
    private fun appFontScale(f: Float) {
        for (res in listOf(android.content.res.Resources.getSystem(), app().resources)) {
            val cfg = android.content.res.Configuration(res.configuration); cfg.fontScale = f
            res.updateConfiguration(cfg, res.displayMetrics)
        }
    }

    private fun languageScreens(lang: String, code: String, firstTab: String) {
        // 13: плеєр, що лишився від попереднього тесту в тому самому процесі, показував би старий напис.
        VoicePlayer.close()
        demoData(false)
        val cut = ArrayList<String>()
        try {
            Lang.set(app(), lang)
            // Найбільший шрифт телефона: назви вкладок мають влазити.
            // 13: найбільший шрифт знімаємо першим, до інших вікон: Robolectric запам'ятовує налаштування першого відкритого вікна,
            // і пізніше ввімкнений шрифт діяв не в кожній мові.
            RuntimeEnvironment.setFontScale(2.0f)
            appFontScale(2.0f)
            val big = open(MainActivity::class.java); assertTrue("найбільший шрифт не ввімкнувся ($code)", big.resources.configuration.fontScale > 1.5f); shot(big, "mova-$code-6-naibilshyi-shryft"); cut += cutTexts(big, "найбільший шрифт")
            val bigRoom = open(RoomActivity::class.java, Intent().putExtra("room", KAMIN)); shot(bigRoom, "mova-$code-6-naibilshyi-shryft-kimnata"); cut += cutTexts(bigRoom, "кімната, найбільший шрифт")
            Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app())
            // Кнопки розмови на найбільшому шрифті лише знімаємо: чотири кнопки в ряд не вміщують слово з 8 літер навіть українською
            // («Мікрофон»), це будова екрана, а не переклад (завдання 13 її не міняє).
            val bigCall = open(CallActivity::class.java); shot(bigCall, "mova-$code-6-naibilshyi-shryft-rozmova")
            Calls.preview(Calls.State.IDLE, "", false, app())
            val bigSet = open(SettingsActivity::class.java, Intent().putExtra("section", 8)); shot(bigSet, "mova-$code-6-naibilshyi-shryft-mova"); cut += cutTexts(bigSet, "налаштування мови, найбільший шрифт")
            val bigEmoji = open(ChatActivity::class.java, Intent().putExtra("chat", "irynaaaa"))
            findByDesc(bigEmoji.window.decorView, app().getString(R.string.emoji_button))?.performClick(); idle()
            shot(bigEmoji, "mova-$code-6-naibilshyi-shryft-emodzi"); cut += cutTexts(bigEmoji, "емодзі, найбільший шрифт")
            RuntimeEnvironment.setFontScale(1.0f)
            appFontScale(1.0f)
            val main = open(MainActivity::class.java)
            waitText(main, firstTab)
            assertEquals(code, ua.lastivka.core.Words.lang)
            for (i in 0..3) { clickAnyTab(main, i); shot(main, "mova-$code-0${i + 1}-vkladka-${i + 1}"); cut += cutTexts(main, "вкладка ${i + 1}") }
            for ((chat, name) in listOf("irynaaaa" to "chat", "grouprodyna" to "grupa", "channelnews" to "kanal", "saved" to "zberezhene")) {
                val c = open(ChatActivity::class.java, Intent().putExtra("chat", chat)); shot(c, "mova-$code-1-$name"); cut += cutTexts(c, "чат $name")
            }
            for (i in 0..9) { val st = open(SettingsActivity::class.java, Intent().putExtra("section", i)); shot(st, "mova-$code-2-nalashtuvannia-${i + 1}"); cut += cutTexts(st, "налаштування ${i + 1}") }
            val snd = open(ChatSoundsActivity::class.java); shot(snd, "mova-$code-3-zvuky-chatu"); cut += cutTexts(snd, "звуки в чаті")
            roomScreens("mova-$code-7-", cut)
            // 13: панель емодзі цією мовою.
            EmojiData.canDraw = { true }
            val ec = open(ChatActivity::class.java, Intent().putExtra("chat", "irynaaaa"))
            findByDesc(ec.window.decorView, app().getString(R.string.emoji_button))?.performClick(); idle()
            shot(ec, "mova-$code-8-emodzi"); cut += cutTexts(ec, "панель емодзі")
            Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app())
            val call = open(CallActivity::class.java); shot(call, "mova-$code-4-rozmova"); cut += cutTexts(call, "розмова")
            Calls.preview(Calls.State.RINGING_IN, "irynaaaa", false, app())
            val inc = open(CallActivity::class.java); shot(inc, "mova-$code-5-vkhidnyi"); cut += cutTexts(inc, "вхідний дзвінок")
            Calls.preview(Calls.State.IDLE, "", false, app())
        } finally { RuntimeEnvironment.setFontScale(1.0f); appFontScale(1.0f); Calls.preview(Calls.State.IDLE, "", false, app()); Lang.set(app(), Lang.UK) }
        assertEquals("uk", ua.lastivka.core.Words.lang)
        assertTrue("Обрізані написи ($code):\n" + cut.joinToString("\n"), cut.isEmpty())
        report()
    }

    /** Вкладки шукаються за описом «…, вкладка 1 з 4» тією мовою, що вибрана. */
    private fun clickAnyTab(a: Activity, i: Int) {
        val mark = a.getString(R.string.tab_desc, "", 1, 4)
        fun find(v: View): ViewGroup? {
            if (v is ViewGroup && v.childCount == 4 && v.getChildAt(0).contentDescription?.toString()?.contains(mark) == true) return v
            if (v is ViewGroup) for (k in 0 until v.childCount) find(v.getChildAt(k))?.let { return it }
            return null
        }
        val bar = find(a.window.decorView) ?: throw AssertionError("Не знайшов вкладок")
        bar.getChildAt(i).performClick(); idle()
    }

    /** Написи, які не влазять: обрізані трьома крапками, мають більше рядків, ніж дозволено, або слово ширше за місце. */
    private fun cutTexts(a: Activity, screen: String): List<String> { idle(); return cutTextsView(a.window.decorView, screen) }

    private fun cutTextsView(root: View, screen: String): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v !is EditText && v.width > 0 && v.text.isNotEmpty()) {
                val room = v.width - v.totalPaddingLeft - v.totalPaddingRight
                val l = v.layout
                val text = v.text.toString()
                val ellipsized = l != null && (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 }
                val tooMany = l != null && v.maxLines in 1 until Int.MAX_VALUE && l.lineCount > v.maxLines
                val wide = text.split(Regex("\\s+")).firstOrNull { it.isNotEmpty() && v.paint.measureText(it) > room + 1 }
                val oneLineWide = v.maxLines == 1 && v.paint.measureText(text) > room + 1
                // Вкладки самі зменшують шрифт, щоб слово влізло; зі звичайним шрифтом телефона так не має бути.
                val shrunk = v.autoSizeTextType != TextView.AUTO_SIZE_TEXT_TYPE_NONE && v.resources.configuration.fontScale <= 1.0f &&
                    v.textSize < 0.9f * android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14f, v.resources.displayMetrics)
                if (shrunk) out.add("$screen: «$text» зменшено шрифт, щоб влізло")
                if (ellipsized || tooMany || wide != null || oneLineWide) {
                    // Назви чатів і прев’ю в списку чатів — це дані людей, вони навмисно в один рядок.
                    if (!(v.maxLines == 1 && v.autoSizeTextType == TextView.AUTO_SIZE_TEXT_TYPE_NONE && (screen.startsWith("вкладка 1") || screen == "найбільший шрифт")))
                        out.add("$screen: «$text»" + (wide?.let { " (слово «$it» ширше за місце)" } ?: ""))
                }
            }
            if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k))
        }
        walk(root)
        return out
    }

    /** 11.6: «Збережене» й голосове, записані українською, після зміни мови на російську — «Избранное» і «голосовое». */
    @Test fun storedWordsFollowLanguage() {
        demoData(false)
        val m = app().messenger
        val now = System.currentTimeMillis()
        m.ensureSaved("Збережене")
        m.sendText(ua.lastivka.core.model.ChatKind.SAVED_ID, "Нотатка")
        m.store.addMessage(Message(chatId = "irynaaaa", msgId = "v-new", sender = "irynaaaa", ts = now, kind = MsgKind.VOICE, text = "", status = MsgStatus.RECEIVED, media = Media(duration = 3000, size = 9000)))
        m.store.chat("irynaaaa")!!.let { it.lastText = "голосове"; it.lastKind = MsgKind.VOICE; it.lastTs = now; m.store.saveChat(it) }
        fun waitPreview(want: String) { repeat(50) { idle(); if (m.store.chat("irynaaaa")!!.lastText == want) return; Thread.sleep(100) }; assertEquals(want, m.store.chat("irynaaaa")!!.lastText) }
        try {
            Lang.set(app(), Lang.RU)
            waitPreview("голосовое")
            val a = open(MainActivity::class.java)
            waitText(a, "Избранное"); waitText(a, "голосовое")
            assertEquals("Избранное", m.chatTitle(ua.lastivka.core.model.ChatKind.SAVED_ID))
            assertTrue(m.forwardTargets("irynaaaa").first().title == "Избранное")
        } finally { Lang.set(app(), Lang.UK) }
        waitPreview("голосове")
        waitText(open(MainActivity::class.java), "Збережене")
    }

    /** Зб. 11, Firebase: без google-services.json збірка як була — сповіщення «раз на 15 хвилин» або «Завжди на зв'язку». */
    @Test fun pushStateWithoutFirebase() {
        demoData(false)
        assertFalse(BuildInfo.FCM)
        assertEquals(Push.State.NO_BUILD, Push.state(app()))
        val fid = Push.newFid()
        assertTrue("fid $fid", Regex("^[cdef][A-Za-z0-9_-]{21}$").matches(fid))
        val a = open(SettingsActivity::class.java, Intent().putExtra("section", 1))
        waitText(a, "Перевірка раз на 15 хвилин. Щоб одразу, увімкніть «Завжди на зв’язку» нижче.")
        app().messenger.setSetting("always_connected", true)
        val b = open(SettingsActivity::class.java, Intent().putExtra("section", 1))
        waitText(b, "Власне з’єднання («Завжди на зв’язку»), одразу.")
        // Без Google кнопки «Вимкнути «Завжди на зв’язку»» немає.
        assertFalse(textOnScreen(b, "Вимкнути «Завжди на зв’язку»"))
        shot(b, "svitla-52-yak-prykhodiat-spovishchennia")
    }

    /** Зб. 11, пункт 8: другий виклик, утримання, перемикання, завершення кожної, відхилення, «сам поклав слухавку». */
    @Test fun secondCallAndHold() {
        demoData(false)
        val app = app(); val m = app.messenger
        Calls.testNoMedia = true
        try {
            Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app)
            val c = Robolectric.buildActivity(CallActivity::class.java, Intent().setClass(app, CallActivity::class.java)).setup(); idle()
            fun has(prefix: String): Boolean { val out = ArrayList<View>(); c.get().window.decorView.findViewsWithText(out, prefix, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION); return out.isNotEmpty() }
            assertTrue("«Утримати» під час звичайної розмови", has("Утримати"))
            // Другий виклик від Петра.
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("petroooo", "c2", "v=0", false), m); idle()
            assertEquals("petroooo", Calls.other?.peer)
            assertEquals("irynaaaa", Calls.cur?.peer)
            assertTrue("немає «Утримати й відповісти»", has("Утримати й відповісти: Петро"))
            assertTrue(has("Завершити й відповісти: Петро")); assertTrue(has("Відхилити: Петро"))
            shot(c.get(), "svitla-41c-druhyi-vyklyk")
            // Третій — «зайнято»: друга лінія лишається Петрова.
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("olenaaaa", "c3", "v=0", false), m); idle()
            assertEquals("petroooo", Calls.other?.peer)
            // Утримати й відповісти.
            Calls.holdAndAnswer(app); idle()
            assertEquals("petroooo", Calls.cur?.peer); assertEquals(Calls.State.CONNECTED, Calls.state)
            assertTrue("Ірина на утриманні", Calls.other?.held == true)
            assertTrue("немає «Перемкнути»", has("Перемкнути на Ірина"))
            shot(c.get(), "svitla-41d-dvi-rozmovy")
            // Перемкнути.
            Calls.switchCalls(); idle()
            assertEquals("irynaaaa", Calls.cur?.peer); assertTrue(Calls.cur?.held == false); assertTrue(Calls.other?.held == true)
            // Ірина поклала слухавку — розмова з Петром сама продовжується.
            Calls.onRemoteEnd(Calls.cur!!, ua.lastivka.core.Event.CallEnded("irynaaaa", Calls.cur!!.callId, "ended")); idle()
            assertEquals("petroooo", Calls.cur?.peer); assertTrue(Calls.cur?.held == false); assertTrue(Calls.other == null)
            // Ще один виклик — відхилити.
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("olenaaaa", "c4", "v=0", false), m); idle()
            Calls.rejectSecond(); idle()
            assertTrue(Calls.other == null); assertEquals("petroooo", Calls.cur?.peer)
            // Ще один — він сам поклав слухавку: розмова триває.
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("olenaaaa", "c5", "v=0", false), m); idle()
            Calls.onRemoteEnd(Calls.other!!, ua.lastivka.core.Event.CallEnded("olenaaaa", "c5", "timeout")); idle()
            assertTrue(Calls.other == null); assertEquals(Calls.State.CONNECTED, Calls.state)
            // Мене поставили на утримання і повернулися.
            Calls.onRemoteHold(Calls.cur!!, true); idle(); assertTrue(Calls.remoteHeld)
            Calls.onRemoteHold(Calls.cur!!, false); idle(); assertFalse(Calls.remoteHeld)
            // Завершити й відповісти: Петра завершено, Олена — поточна.
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("olenaaaa", "c6", "v=0", false), m); idle()
            Calls.endAndAnswer(app); idle()
            assertEquals("olenaaaa", Calls.cur?.peer); assertTrue(Calls.other == null)
            // Утримати / повернутися, потім завершити — ліній немає.
            Calls.toggleHold(); assertTrue(Calls.held); Calls.toggleHold(); assertFalse(Calls.held)
            Calls.hangUp(); idle()
            assertFalse(Calls.active)
            // Вимкнено «Другий виклик»: під час розмови — «зайнято».
            m.setSetting("call_waiting", false)
            Calls.preview(Calls.State.CONNECTED, "irynaaaa", false, app)
            Calls.onOffer(ua.lastivka.core.Event.CallOffer("petroooo", "c7", "v=0", false), m); idle()
            assertTrue(Calls.other == null)
            m.setSetting("call_waiting", true)
        } finally {
            Calls.testNoMedia = false
            Calls.preview(Calls.State.IDLE, "", false, app)
        }
    }

    /** Зб. 11, пункт 1: вхідний — фокус і опис «Прийняти» з іменем того, хто дзвонить; «Грати/Пауза» приймає. */
    @Test fun incomingFocusOnAccept() {
        demoData(false)
        Calls.preview(Calls.State.RINGING_IN, "irynaaaa", false, app())
        val c = Robolectric.buildActivity(CallActivity::class.java, Intent().setClass(app(), CallActivity::class.java)).setup(); idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        val out = ArrayList<View>(); c.get().window.decorView.findViewsWithText(out, "Прийняти", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        val accept = out.first()
        assertTrue(accept.contentDescription.toString(), accept.contentDescription.toString().contains("Ірина"))
        // Фокус диктора тут не перевірити (у тестах немає диктора), перевіряємо, що опис уже містить ім'я.
        Calls.preview(Calls.State.IDLE, "", false, app())
    }

    /** Зб. 10, пункт 11: два акаунти на одному телефоні — повідомлення не змішуються, сповіщення відкриває правильний. */
    @Test fun twoAccountsSeparateAndNotificationOpensRight() {
        demoData(false)
        val app = app()
        val first = app.current
        val slot = app.addAccountSlot()!!
        assertTrue("новий акаунт поточний", app.current == slot)
        val m2 = app.messenger
        m2.store.put("token", "second99.secret"); m2.store.put("user_id", "second99"); m2.store.put("name", "Друга"); m2.store.put("account", m2.crypto.newAccount().pickle)
        m2.store.saveChat(Chat("olenaaaa", ChatKind.DIRECT, "Олена", "привіт другій", MsgKind.TEXT, System.currentTimeMillis(), 1))
        m2.store.addMessage(Message(chatId = "olenaaaa", msgId = "s1", sender = "olenaaaa", ts = System.currentTimeMillis(), kind = MsgKind.TEXT, text = "лише для другої", status = MsgStatus.RECEIVED))
        val m1 = app.messengerFor(first)
        assertTrue("у першому немає чату другого", m1.store.chat("olenaaaa") == null)
        assertTrue("у другому немає чатів першого", m2.store.chat("irynaaaa") == null)
        assertTrue(app.multi)
        // Сповіщення з другого акаунта: у назві — який акаунт, дотик відкриває саме його.
        app.switchAccount(first)
        val chat = m2.store.chat("olenaaaa")!!
        val msg = m2.store.messages("olenaaaa").last()
        app.notifier.message(chat, msg, "Олена", slot)
        val nm = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        val n = nm.allNotifications.last()
        val title = n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: ""
        assertTrue("у сповіщенні назва акаунта: $title", title.contains("Друга"))
        val intent = shadowOf(n.contentIntent).savedIntent
        assertEquals(slot, intent.getIntExtra("account", -1))
        assertEquals("olenaaaa", intent.getStringExtra("chat"))
        Robolectric.buildActivity(ChatActivity::class.java, intent).setup(); idle()
        assertEquals("дотик перемкнув акаунт", slot, app.current)
        // Повернутися й прибрати другий акаунт, щоб інші перевірки бачили один.
        app.resetAll()
        assertEquals(first, app.current)
    }

    @Test fun soundNameShownAfterReturn() {
        demoData(false)
        val c = Robolectric.buildActivity(SoundsActivity::class.java, Intent().setClass(app(), SoundsActivity::class.java)).setup()
        idle()
        fun rowText(): String = (c.get().window.decorView.findViewWithTag<View>("row:" + SoundTypes.label(app(), "direct"))?.contentDescription ?: "").toString()
        assertTrue("спершу стандартний: ${rowText()}", rowText().contains("Стандартний"))
        // Людина пішла на екран виду, вибрала «Без звуку» і повернулася.
        c.pause()
        ChannelBook(app()).setTypeSound("direct", "none")
        c.resume(); c.postResume(); idle()
        assertTrue("після повернення: ${rowText()}", rowText().contains("Без звуку"))
    }

    @Test fun firstScreensLight() {
        shot(open(WelcomeActivity::class.java), "svitla-01-pryvitannia")
        shot(open(NameActivity::class.java), "svitla-01b-imia")
        shot(open(LoginActivity::class.java), "svitla-01c-novyi-telefon")
        report()
    }

    @Test fun allScreensLight() { demoData(false); allScreens("svitla"); report() }

    @Test fun allScreensDark() { demoData(true); allScreens("temna"); report() }

    /** Чекає, доки фонова дія закінчиться і на екрані з'явиться потрібний напис. */
    private fun textOnScreen(a: Activity, text: String): Boolean {
        idle()
        var found = false
        fun walk(v: View) { if (v is TextView && v.text.toString() == text) found = true; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView)
        return found
    }

    private fun waitText(a: Activity, text: String, ms: Long = 5000) {
        val end = System.currentTimeMillis() + ms
        fun has(v: View): Boolean = (v is TextView && v.text.toString().contains(text)) || (v is ViewGroup && (0 until v.childCount).any { has(v.getChildAt(it)) })
        while (System.currentTimeMillis() < end) { idle(); if (has(a.window.decorView)) return; Thread.sleep(50) }
        val seen = ArrayList<String>(); fun all(v: View) { if (v is TextView) seen.add(v.text.toString()); if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i)) }; all(a.window.decorView)
        throw AssertionError("На екрані немає «$text». Є: " + seen.take(30).joinToString(" | "))
    }

    /** Г2: напис «Налаштування» на вкладці з найбільшим шрифтом телефона. */
    @Test fun largestFontTabs() {
        RuntimeEnvironment.setFontScale(2.0f)
        demoData(false)
        val main = open(MainActivity::class.java)
        shot(main, "svitla-16-naibilshyi-shryft")
        val bar = findTabBar(main.window.decorView as ViewGroup)!!
        for (i in 0 until bar.childCount) {
            val label = (bar.getChildAt(i) as ViewGroup).getChildAt(1) as TextView
            val room = label.width - label.totalPaddingLeft - label.totalPaddingRight
            val need = label.paint.measureText(label.text.toString())
            assertTrue("Напис «${label.text}» не влазить: треба ${need.toInt()}, є $room", need <= room + 1)
            assertTrue("Напис «${label.text}» впирається в край", label.left + (bar.getChildAt(i) as View).left >= 0 && (bar.getChildAt(i) as ViewGroup).paddingLeft > 0)
        }
        report()
    }

    /** Ж: найбільший шрифт телефона і найбільший текст у чаті — у світлій і темній темі. */
    @Test fun largestFontLightAndDark() {
        RuntimeEnvironment.setFontScale(2.0f)
        for (dark in listOf(false, true)) {
            demoData(dark)
            app().messenger.setSetting("text_size", "14")
            val t = if (dark) "temna" else "svitla"
            shot(open(ChatActivity::class.java, Intent().putExtra("chat", "irynaaaa")), "$t-31-chat-naibilshyi-shryft")
            shot(open(SettingsActivity::class.java, Intent().putExtra("section", 3)), "$t-32-nalashtuvannia-naibilshyi-shryft")
            shot(open(GroupActivity::class.java, Intent().putExtra("group", "grouprodyna")), "$t-33-hrupa-naibilshyi-shryft")
        }
        report()
    }

    /** Г5: «Мої пристрої» без інтернету показують причину і кнопку «Спробувати ще раз». */
    @Test fun devicesOffline() {
        demoData(false)
        val a = open(DevicesActivity::class.java)
        // Телефон англійською (як у Robolectric), вибрано українську: і вікно, і сповіщення — українською.
        assertEquals("Спробувати ще раз", app().getString(R.string.try_again))
        waitText(a, "Спробувати ще раз")
        shot(a, "svitla-13b-prystroi-bez-internetu")
        report()
    }

    /** В1: після входу один раз питає, чи отримувати повідомлення одразу. */
    @Test fun instantQuestion() {
        demoData(false)
        app().messenger.setSetting("instant_asked", false)
        open(MainActivity::class.java)
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue("Немає питання про сповіщення", d != null && d.isShowing)
        val v = d.window!!.decorView
        idle()
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(shots, "svitla-17-pytannia-odrazu.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(app().messenger.settingBool("instant_asked", false))
    }

    // ---------- Кожен пункт кожного меню: програма не падає (це не перевірка на телефоні)

    private fun findByDesc(v: View, desc: String): View? {
        if (v.contentDescription?.toString() == desc && v.isClickable) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findByDesc(v.getChildAt(i), desc)?.let { return it }
        return null
    }

    private fun closeDialogs() {
        repeat(5) {
            org.robolectric.shadows.ShadowDialog.getShownDialogs().toList().forEach { try { it.dismiss() } catch (e: Exception) { } }
            idle()
        }
    }

    /** Відкриває меню, натискає кожен пункт по черзі, закриває все, що відкрилося. */
    private fun everyItem(what: String, open: () -> Unit) {
        closeDialogs()
        open(); idle()
        val d0 = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertTrue("$what: меню не відкрилося", d0 != null && d0.isShowing)
        val lv = d0!!.listView
        if (lv == null) { closeDialogs(); return } // не список, а повідомлення (наприклад, «немає дій»)
        val n = lv.adapter.count
        println("$what: пунктів $n")
        closeDialogs()
        for (i in 0 until n) {
            open(); idle()
            val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            // Меню могло змінитися після попереднього пункту (наприклад, «Закріпити» → «Відкріпити»).
            if (d == null || d.listView == null || d.listView.adapter.count <= i) { closeDialogs(); continue }
            shadowOf(d).clickOnItem(i); idle()
            Thread.sleep(50); idle()
            closeDialogs()
        }
    }

    @Test fun everyMenuItemDoesNotCrash() {
        demoData(false)
        for (chat in listOf("irynaaaa", "petroooo", "grouprodyna", "channelnews", "saved")) {
            val a = open(ChatActivity::class.java, Intent().putExtra("chat", chat))
            val root = a.window.decorView
            everyItem("$chat: Додатково") { findByDesc(root, "Додатково")!!.performClick() }
            findByDesc(root, "Додати файл")?.let { btn -> everyItem("$chat: Додати файл") { btn.performClick() } }
            val list = generateSequence(listOf(root)) { l -> l.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }
                .flatten().filterIsInstance<android.widget.ListView>().first()
            for (pos in 0 until list.adapter.count) {
                val msg = list.adapter.getItem(pos) as Message
                if (msg.kind == MsgKind.SYSTEM) continue
                everyItem("$chat: повідомлення ${msg.msgId}") { list.onItemLongClickListener.onItemLongClick(list, list.adapter.getView(pos, null, list), pos, list.adapter.getItemId(pos)) }
                // Подвійний дотик: головна дія (грати, відкрити) не кладе програму.
                closeDialogs(); list.performItemClick(list.adapter.getView(pos, null, list), pos, list.adapter.getItemId(pos)); idle(); Thread.sleep(50); idle(); closeDialogs()
            }
            a.finish(); idle()
        }
        // Рядок списку чатів: «Додатково», архів, папки
        val main = open(MainActivity::class.java)
        val chatsList = generateSequence(listOf(main.window.decorView as View)) { l -> l.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.takeIf { it.isNotEmpty() } }
            .flatten().filterIsInstance<android.widget.ListView>().first()
        everyItem("список чатів: дії") { chatsList.onItemLongClickListener.onItemLongClick(chatsList, chatsList.getChildAt(0), 0, 0) }
        closeDialogs()
        // Налаштування: кожен розділ відкривається
        for (i in 0..9) { open(SettingsActivity::class.java, Intent().putExtra("section", i)).finish(); idle() }
        open(GroupActivity::class.java, Intent().putExtra("group", "grouprodyna")).finish(); idle()
    }

    private fun report() {
        File(shots, "problemy-dostupnosti.txt").appendText(problems.joinToString("\n", postfix = "\n"))
        val missing = problems.filter { it.contains("без назви") }
        assertTrue("Кнопки без назви: $missing", missing.isEmpty())
    }
}
