package ua.lastivka.core.tools

import ua.lastivka.core.Event
import ua.lastivka.core.Messenger
import ua.lastivka.core.crypto.Crypto
import ua.lastivka.core.model.MsgKind
import ua.lastivka.core.net.Api
import ua.lastivka.core.store.MemoryStore
import java.io.File
import java.nio.file.Files

/**
 * «Другий телефон» для перевірки на віртуальному телефоні (tools/emulator/check.sh).
 * Працює з тим самим сервером на комп'ютері і домовляється зі скриптом через файли в теці DIR:
 * пише invite.txt, friend.ok, sent.ok, got-text.ok і так далі, чекає closed.ok від скрипта.
 */
fun main(args: Array<String>) {
    val server = args[0]
    val dir = File(args[1]).also { it.mkdirs() }
    fun mark(name: String, text: String = "") { File(dir, name).writeText(text); println("peer: $name $text") }
    /** Як until, але не падає: повертає null, якщо вийшов час або телефон пропустив крок (файл skip-<крок>). */
    fun <T> softUntil(step: String, sec: Int, f: () -> T?): T? {
        val end = System.currentTimeMillis() + sec * 1000L
        while (System.currentTimeMillis() < end) {
            if (File(dir, "skip-$step").exists()) return null
            try { f()?.let { return it } } catch (e: Exception) { }
            Thread.sleep(1500)
        }
        println("не дочекався: $step"); return null
    }
    fun waitFile(name: String, sec: Int) { val end = System.currentTimeMillis() + sec * 1000L; while (!File(dir, name).exists()) { if (System.currentTimeMillis() > end) fail("не дочекався $name"); Thread.sleep(500) } }
    fun <T> until(what: String, sec: Int, check: () -> T?): T {
        val end = System.currentTimeMillis() + sec * 1000L
        while (System.currentTimeMillis() < end) { try { check()?.let { return it } } catch (e: Exception) { println("peer: $what: ${e.message}") }; Thread.sleep(1500) }
        fail("не дочекався: $what")
    }
    val p = Messenger(MemoryStore(), Api(server), Crypto.random(32), File(Files.createTempDirectory("peer").toFile(), "f"))
    p.register("Петро Перевірка")
    mark("invite.txt", p.createInvite().link)

    // Телефон прийняв запрошення.
    val phone = until("друг", 300) { p.sync(); p.refreshContacts(); p.store.contacts().firstOrNull { it.state == "friend" }?.id }
    mark("friend.ok", phone)

    // Текст і голосове на телефон.
    p.sendText(phone, "Привіт з перевірки")
    val voice = File(dir, "voice.m4a")
    if (!voice.exists()) voice.writeBytes(ByteArray(8000) { (it % 97).toByte() })
    p.sendMedia(phone, MsgKind.VOICE, voice, "audio/mp4", "голосове.m4a", durationMs = 3000)
    mark("sent.ok")

    // Відповіді з телефона: текст і голосове.
    // Якщо крок на телефоні не вийшов, скрипт пише skip-<крок>, і другий телефон іде далі, а не чекає марно.
    softUntil("s_send", 300) { p.sync(); p.messages(phone).firstOrNull { it.kind == MsgKind.TEXT && !it.outgoing && it.text.contains("telefona") } }?.let { mark("got-text.ok") }
    softUntil("s_voice", 300) { p.sync(); p.messages(phone).firstOrNull { it.kind == MsgKind.VOICE && !it.outgoing } }?.let { mark("got-voice.ok") }

    // Програма закрита: повідомлення має прийти сповіщенням.
    if (softUntil("s_closed", 400) { if (File(dir, "closed.ok").exists()) true else null } != null) {
        p.sendText(phone, "Коли програма закрита")
        mark("sent-closed.ok")
    }

    // Група.
    if (softUntil("s_group", 400) { if (File(dir, "reopened.ok").exists()) true else null } != null) {
        val g = p.createGroup("Перевірна група", listOf(phone))
        p.sendText(g.id, "Всім привіт у групі")
        mark("group.ok", g.id)
        softUntil("s_group", 300) { p.sync(); p.messages(g.id).firstOrNull { it.kind == MsgKind.TEXT && !it.outgoing && it.text.contains("grupi") } }?.let { mark("got-group.ok") }
    }
    // Дзвінки (розділ 2): телефон дзвонить — другий телефон відхиляє; потім сам дзвонить і кладе слухавку (пропущений).
    val offers = java.util.concurrent.CopyOnWriteArrayList<Event.CallOffer>()
    p.addListener { if (it is Event.CallOffer) offers.add(it) }
    softUntil("s_calls", 600) { p.sync(); offers.firstOrNull() }?.let { o ->
        p.endCall(o.peer, o.callId, "rejected"); mark("call-rejected.ok")
        if (softUntil("s_calls", 300) { if (File(dir, "call-in.go").exists()) true else null } != null) {
            val id = p.startCall(phone, "v=0 перевірка", video = false)
            mark("call-in.ok")
            Thread.sleep(12_000)
            p.endCall(phone, id, "timeout"); mark("call-missed.ok")
        }
    }
    mark("peer-done.ok")
}

private fun fail(msg: String): Nothing { System.err.println("peer: НЕ ВИЙШЛО: $msg"); kotlin.system.exitProcess(1) }
