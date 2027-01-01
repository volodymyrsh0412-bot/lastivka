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
    softUntil("s_send", 300) { p.sync(); p.messages(phone).firstOrNull { it.kind == MsgKind.TEXT && !it.outgoing && it.text.contains("555") } }?.let { mark("got-text.ok") }
    softUntil("s_voice", 300) { p.sync(); p.messages(phone).firstOrNull { it.kind == MsgKind.VOICE && !it.outgoing } }?.let { mark("got-voice.ok") }
    // Зб. 10: другий спосіб запису (утримання) — друге голосове.
    softUntil("s_voice", 300) { p.sync(); if (p.messages(phone).count { it.kind == MsgKind.VOICE && !it.outgoing } >= 2) true else null }?.let { mark("got-voice2.ok") }
    // Зб. 10, 13Д: два голосові підряд (подвійний дотик). Записуємо тривалість кожного, щоб побачити, чи не обрізано початок.
    softUntil("s_voice2", 300) { p.sync(); if (p.messages(phone).count { it.kind == MsgKind.VOICE && !it.outgoing } >= 4) true else null }?.let {
        val d = p.messages(phone).filter { it.kind == MsgKind.VOICE && !it.outgoing }.map { it.media?.duration ?: 0 }
        File(dir, "voice-durations.txt").writeText(d.joinToString(" "))
        mark("got-voice4.ok")
    }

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
        softUntil("s_group", 300) { p.sync(); p.messages(g.id).firstOrNull { it.kind == MsgKind.TEXT && !it.outgoing && it.text.contains("777") } }?.let { mark("got-group.ok") }
    }
    // Дзвінки (розділ 2): телефон дзвонить — другий телефон відхиляє; потім сам дзвонить і кладе слухавку (пропущений).
    val offers = java.util.concurrent.CopyOnWriteArrayList<Event.CallOffer>()
    val ended = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    p.addListener { if (it is Event.CallOffer) offers.add(it); if (it is Event.CallEnded) ended.add(it.callId) }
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

    // Зб. 10: далі другий телефон робить кроки на замовлення скрипта (файли <дія>-<назва>.go), поки його не зупинять.
    //  say-X.go       — надіслати текст із файла;              відповідь say-X.ok
    //  callme-X.go    — подзвонити на телефон;                 callme-X.ok, потім чекає hangup-X.go (до 60 с) і кладе слухавку
    //  offbase-X.go   — запам'ятати, скільки дзвінків уже було;  offbase-X.ok
    //  ring-X.go      — «дзвоню» на новий дзвінок; reject — відхилити за 4 с;  ring-X.ok
    //  offers-X.go    — за 15 с порахувати нові дзвінки, які не завершено;  offers-X.ok «open=N total=M»
    val base = HashMap<String, Int>()
    val done = HashSet<String>()
    val end = System.currentTimeMillis() + 110 * 60_000L
    while (System.currentTimeMillis() < end) {
        try { p.sync() } catch (e: Exception) { }
        val goes = dir.listFiles { f -> f.name.endsWith(".go") }?.map { it.name }?.sorted() ?: emptyList()
        for (g in goes) {
            if (!done.add(g)) continue
            val name = g.removeSuffix(".go")
            val arg = try { File(dir, g).readText().trim() } catch (e: Exception) { "" }
            try {
                when {
                    name.startsWith("say-") -> { p.sendText(phone, arg.ifEmpty { name }); mark("$name.ok") }
                    name.startsWith("callme-") -> {
                        val id = p.startCall(phone, "v=0 перевірка", video = false); mark("$name.ok", id)
                        val x = name.removePrefix("callme-"); val stop = System.currentTimeMillis() + 60_000
                        while (!File(dir, "hangup-$x.go").exists() && System.currentTimeMillis() < stop && !ended.contains(id)) { try { p.sync() } catch (e: Exception) { }; Thread.sleep(1000) }
                        if (!ended.contains(id)) p.endCall(phone, id, "timeout")
                        done.add("hangup-$x.go"); mark("hangup-$x.ok", if (ended.contains(id)) "ended-by-phone" else "ended-by-peer")
                    }
                    // Зб. 10, 14Г: ring-X.go — дочекатися нового дзвінка з телефона, надіслати «дзвоню»;
                    // у файлі «reject» — за 4 с відхилити, «none» — не відповідати (телефон сам покладе слухавку).
                    name.startsWith("ring-") -> {
                        val from = offers.size; val stop = System.currentTimeMillis() + 60_000
                        while (offers.size <= from && System.currentTimeMillis() < stop) { try { p.sync() } catch (e: Exception) { }; Thread.sleep(700) }
                        val o = offers.drop(from).firstOrNull() ?: throw IllegalStateException("дзвінка не було")
                        p.callRinging(o.peer, o.callId); mark("$name.ok")
                        if (arg == "reject") { Thread.sleep(4000); p.endCall(o.peer, o.callId, "rejected"); mark("$name-rejected.ok") }
                    }
                    name.startsWith("offbase-") -> { base[name.removePrefix("offbase-")] = offers.size; mark("$name.ok", offers.size.toString()) }
                    name.startsWith("offers-") -> {
                        val x = name.removePrefix("offers-"); val from = base[x] ?: 0
                        val stop = System.currentTimeMillis() + 15_000
                        while (System.currentTimeMillis() < stop) { try { p.sync() } catch (e: Exception) { }; Thread.sleep(1500) }
                        val fresh = offers.drop(from)
                        mark("$name.ok", "open=${fresh.count { !ended.contains(it.callId) }} total=${fresh.size}")
                    }
                    name == "stop" -> return
                }
            } catch (e: Exception) { mark("$name.err", e.message ?: "помилка") }
        }
        Thread.sleep(1000)
    }
}

private fun fail(msg: String): Nothing { System.err.println("peer: НЕ ВИЙШЛО: $msg"); kotlin.system.exitProcess(1) }
