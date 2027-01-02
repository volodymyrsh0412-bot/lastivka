package ua.lastivka.core

import org.json.JSONObject
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.Chat
import ua.lastivka.core.model.ChatKind
import ua.lastivka.core.net.Api
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** 13, розділ 9: чернетка лише з пробілів і порожніх рядків не вважається чернеткою. */
class DraftTest {
    @Test fun blankDraftIsNotSaved() {
        val dir = Files.createTempDirectory("draft").toFile()
        val store = MemoryStore()
        val m = Messenger(store, Api("http://127.0.0.1:1"), Crypto.random(32), File(dir, "files"))
        store.saveChat(Chat("c1", ChatKind.DIRECT, "Anna", lastText = "Привіт", lastTs = 100))
        m.setDraft("c1", "  \n\t \n")
        assertEquals("", store.chat("c1")!!.draft)
        m.setDraft("c1", " ще пишу ")
        assertEquals(" ще пишу ", store.chat("c1")!!.draft)
        m.setDraft("c1", "\n")
        assertEquals("", store.chat("c1")!!.draft)
        assertEquals("Привіт", store.chat("c1")!!.lastText)
    }

    @Test fun oldBlankDraftOnPhoneIsIgnored() {
        val old = Chat("c2", ChatKind.DIRECT, "Anna").toJson().put("draft", " \n \n")
        assertEquals("", Chat.fromJson(JSONObject(old.toString())).draft)
        val saved = Chat(ChatKind.SAVED_ID, ChatKind.SAVED, "").toJson().put("draft", "   ")
        assertEquals("", Chat.fromJson(saved).draft)
        assertEquals("так", Chat.fromJson(Chat("c3", ChatKind.DIRECT, "B").toJson().put("draft", "так")).draft)
    }
}
