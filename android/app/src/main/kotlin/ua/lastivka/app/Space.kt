package ua.lastivka.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import ua.lastivka.core.Messenger
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File

/**
 * Доповнення 1 до завдання 12: межа місця для файлів «Ластівки» на телефоні.
 *
 * Межа одна на весь телефон, рахуються файли всіх акаунтів (голосові, фото, документи, відео — папки media усіх акаунтів).
 * Зайняте рахується після кожного завантаження (додаванням розміру) і повністю раз на добу — без окремої служби.
 * Межу досягнуто: нові файли самі не завантажуються (голосові до 1 МБ — завантажуються), повідомлення й текст приходять як завжди.
 * Програма сама НІЧОГО не видаляє: звільнити місце може лише людина на екрані «Звільнити місце».
 */
object PhoneSpace {
    private const val GB = 1_000_000_000L
    private const val DAY = 24 * 3600_000L
    const val VOICE_ALWAYS = 1_000_000L
    private fun sp(ctx: Context) = ctx.getSharedPreferences("space", 0)

    /** Межа в гігабайтах. Уперше — з колишнього повзунка першого акаунта (phone_space_gb), інакше 5. */
    fun limitGb(ctx: Context): Int {
        val p = sp(ctx)
        if (!p.contains("limit_gb")) {
            val old = try { (ctx.applicationContext as LastivkaApp).messenger.setting("phone_space_gb", "5").toInt() } catch (e: Exception) { 5 }
            p.edit().putInt("limit_gb", old.coerceAtLeast(1)).apply()
        }
        return p.getInt("limit_gb", 5)
    }
    fun setLimitGb(ctx: Context, gb: Int) { sp(ctx).edit().putInt("limit_gb", gb.coerceAtLeast(1)).putBoolean("warned90", false).apply() }
    fun limit(ctx: Context) = limitGb(ctx).toLong() * GB

    /** Папки з файлами всіх акаунтів. */
    fun mediaDirs(ctx: Context): List<File> = (ctx.filesDir.listFiles() ?: emptyArray()).filter { it.isDirectory && (it.name == "lastivka" || it.name.startsWith("lastivka-")) }.map { File(it, "media") }.filter { it.isDirectory }

    @Synchronized fun recount(ctx: Context): Long {
        val n = mediaDirs(ctx).sumOf { d -> d.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.sumOf { it.length() } }
        sp(ctx).edit().putLong("used", n).putLong("counted", System.currentTimeMillis()).apply()
        return n
    }

    /** Скільки зайнято. Раз на добу — справжній перерахунок (викликати не в головному потоці). */
    fun used(ctx: Context): Long {
        val p = sp(ctx)
        if (System.currentTimeMillis() - p.getLong("counted", 0) > DAY) return recount(ctx)
        return p.getLong("used", 0)
    }

    fun full(ctx: Context) = used(ctx) >= limit(ctx)

    /** Підключити до кожного акаунта: самостійне завантаження питає межу, кожен збережений файл додається до зайнятого. */
    fun attach(ctx: Context, m: Messenger) {
        val app = ctx.applicationContext
        m.mayAutoDownload = { msg -> allowAuto(app, msg) }
        m.onMediaSaved = { bytes -> added(app, bytes) }
    }

    fun allowAuto(ctx: Context, msg: Message): Boolean {
        val size = msg.media?.size ?: 0
        if (msg.kind == MsgKind.VOICE && size < VOICE_ALWAYS) return true
        if (used(ctx) + size <= limit(ctx)) return true
        notifyFull(ctx)
        return false
    }

    @Synchronized fun added(ctx: Context, bytes: Long) {
        val p = sp(ctx)
        val used = p.getLong("used", 0) + bytes
        p.edit().putLong("used", used).apply()
        val lim = limit(ctx)
        if (used >= lim) notifyFull(ctx)
        else if (used >= lim * 9 / 10 && !p.getBoolean("warned90", false)) {
            // 90 відсотків — одне попередження (наступне — лише після нової межі або звільнення місця).
            p.edit().putBoolean("warned90", true).apply()
            note(ctx, 41, ctx.getString(R.string.space_90_title), ctx.getString(R.string.space_90_text, Attachments.size(ctx, used), Attachments.size(ctx, lim)))
        }
    }

    /** Після звільнення місця: перерахувати і знову дозволити попередження. */
    fun afterFree(ctx: Context) { recount(ctx); sp(ctx).edit().putBoolean("warned90", false).apply() }

    /** «Місце для Ластівки закінчилося» з кнопкою «Звільнити місце» — не частіше ніж раз на добу. */
    private fun notifyFull(ctx: Context) {
        val p = sp(ctx)
        val now = System.currentTimeMillis()
        if (now - p.getLong("full_note", 0) < DAY) return
        p.edit().putLong("full_note", now).apply()
        note(ctx, 42, ctx.getString(R.string.space_full_title), ctx.getString(R.string.space_full_text), action = true)
    }

    private fun note(ctx: Context, id: Int, title: String, text: String, action: Boolean = false) {
        try {
            val open = PendingIntent.getActivity(ctx, id, Intent(ctx, FreeSpaceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val b = Notification.Builder(ctx, Notifier.CH_ALERTS).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
            if (action) b.addAction(Notification.Action.Builder(null, ctx.getString(R.string.space_free), open).build())
            ctx.getSystemService(NotificationManager::class.java)?.notify(id, b.build())
        } catch (e: Exception) { }
    }

    /**
     * Людина сама натиснула «Завантажити», а межу досягнуто: збільшити межу, звільнити місце чи завантажити все одно.
     * Повертає true, якщо можна завантажувати одразу.
     */
    fun askManual(a: BaseActivity, msg: Message, go: () -> Unit) {
        if (msg.media?.local?.isNotEmpty() == true && File(msg.media!!.local).exists()) { go(); return }
        a.task({ used(a) + (msg.media?.size ?: 0) > limit(a) }, { over ->
            if (!over) { go(); return@task }
            val items = listOf(a.getString(R.string.space_raise) to { a.startActivity(Intent(a, BackupActivity::class.java)) },
                a.getString(R.string.space_free) to { a.startActivity(Intent(a, FreeSpaceActivity::class.java)) },
                a.getString(R.string.space_anyway) to go)
            a.choose(a.getString(R.string.space_full_title), items.map { it.first }) { items[it].second() }
        })
    }
}

/**
 * «Звільнити місце»: файли всіх акаунтів, від найбільших і найстаріших, з галочками і сумою «Вибрано …».
 * Біля кожного — «є на Диску» або «лише на телефоні». Від початку позначені лише ті, що є на Диску.
 * Видаляються лише файли на телефоні; текст повідомлень лишається.
 */
/** Підрахунок для екрана «Звільнити місце»: назва → (усього, тільки на телефоні), від найбільшого. */
object SpaceParts {
    fun group(rows: List<Triple<String, Long, Boolean>>): List<Triple<String, Long, Long>> =
        rows.groupBy { it.first }.map { (k, v) -> Triple(k, v.sumOf { it.second }, v.filter { it.third }.sumOf { it.second }) }
            .sortedWith(compareByDescending<Triple<String, Long, Long>> { it.second }.thenBy { it.first })
}

class FreeSpaceActivity : BaseActivity() {
    private class Item(val m: Messenger, val msg: Message, val file: File, val onDrive: Boolean)
    private lateinit var body: LinearLayout
    private lateinit var sum: TextView
    private val chosen = HashSet<Item>()
    private var items: List<Item> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!app.messengerReady) { finish(); return }
        body = screen(getString(R.string.space_free)) {}
        body.addView(ui.text(getString(R.string.space_counting), 16, p.text2))
        task({ load() }, { l -> items = l; show() })
    }

    private fun load(): List<Item> {
        val out = ArrayList<Item>()
        for ((_, mm) in app.readyMessengers()) {
            val drive = mm.store.get("drive_media")?.let { JSONObject(it) } ?: JSONObject()
            for (x in mm.store.allMessages()) {
                val path = x.media?.local?.takeIf { it.isNotEmpty() } ?: continue
                val f = File(path); if (!f.isFile) continue
                out.add(Item(mm, x, f, drive.has(x.msgId)))
            }
        }
        // Від найбільших, серед однакових — від найстаріших.
        return out.sortedWith(compareByDescending<Item> { it.file.length() }.thenBy { it.msg.ts })
    }

    private fun kindName(it: Item) = getString(when (it.msg.kind) { MsgKind.VOICE -> R.string.bk_voice; MsgKind.PHOTO -> R.string.bk_photo; MsgKind.VIDEO -> R.string.bk_video; else -> R.string.bk_files })

    /** Рядки «назва: скільки, з них тільки на цьому телефоні стільки», від найбільшого. */
    private fun breakdown(list: List<Item>, key: (Item) -> String): List<String> =
        SpaceParts.group(list.map { Triple(key(it), it.file.length(), !it.onDrive) })
            .map { (name, all, phone) -> getString(R.string.space_part, name, Attachments.size(this, all), Attachments.size(this, phone)) }

    private fun label(it: Item): String {
        val kind = kindName(it)
        val name = it.msg.media?.name?.takeIf { n -> n.isNotEmpty() } ?: kind
        val date = android.text.format.DateUtils.formatDateTime(this, it.msg.ts, android.text.format.DateUtils.FORMAT_SHOW_DATE)
        return getString(R.string.space_item, name, Attachments.size(this, it.file.length()), it.m.chatTitle(it.msg.chatId), date,
            getString(if (it.onDrive) R.string.space_on_drive else R.string.space_phone_only))
    }

    private fun show() {
        body.removeAllViews()
        if (items.isEmpty()) { body.addView(ui.text(getString(R.string.space_no_files), 17)); return }
        sum = ui.text("", 18).apply { setTypeface(null, android.graphics.Typeface.BOLD) }
        body.addView(sum)
        body.addView(ui.button(getString(R.string.space_delete_chosen)) { deleteChosen() })
        chosen.clear(); chosen.addAll(items.filter { it.onDrive })
        // 12 (ніч), розділ 20: скільки займає кожен чат і кожен вид файлів, і скільки з того є тільки на цьому телефоні.
        body.addView(ui.title(getString(R.string.space_by_chat), 17))
        for (line in breakdown(items) { it.m.chatTitle(it.msg.chatId) }) body.addView(ui.text(line, 16))
        body.addView(ui.title(getString(R.string.space_by_kind), 17))
        for (line in breakdown(items) { kindName(it) }) body.addView(ui.text(line, 16))
        body.addView(ui.title(getString(R.string.space_files_list), 17))
        for (it in items.take(500)) body.addView(ui.check(label(it), it in chosen) { on -> if (on) chosen.add(it) else chosen.remove(it); updateSum() })
        updateSum()
    }

    private fun updateSum() { sum.text = getString(R.string.space_chosen, Attachments.size(this, chosen.sumOf { it.file.length() })) }

    private fun deleteChosen() {
        if (chosen.isEmpty()) { info(getString(R.string.space_free), getString(R.string.space_nothing_chosen)); return }
        val phoneOnly = chosen.count { !it.onDrive }
        val total = Attachments.size(this, chosen.sumOf { it.file.length() })
        val text = if (phoneOnly > 0) getString(R.string.space_delete_phone_only_q, chosen.size, total, phoneOnly) else getString(R.string.space_delete_q, chosen.size, total)
        confirm(getString(R.string.space_delete_chosen), text, getString(R.string.delete)) {
            val list = chosen.toList()
            task({
                for (x in list) {
                    x.file.delete()
                    x.msg.media?.let { md -> md.local = ""; if (x.onDrive) md.onDrive = true }
                    x.m.store.updateMessage(x.msg)
                }
                PhoneSpace.afterFree(this)
            }, { toast(getString(R.string.freed, total)); say(getString(R.string.freed, total)); task({ load() }, { l -> items = l; show() }) })
        }
    }
}

/** Доповнення 1 до 12: чи налаштовано Google на сервері (/v1/config, поле google). Коли ключ з'явиться — запрацює само. */
object GoogleCheck {
    @Volatile private var known: Boolean? = null
    @Volatile private var at = 0L
    /** Для перевірок: наче сервер щойно відповів. */
    fun setForTest(v: Boolean?) { known = v; at = if (v == null) 0 else Long.MAX_VALUE / 2 }

    fun enabled(ctx: Context): Boolean? {
        if (known != null && (at > System.currentTimeMillis() || System.currentTimeMillis() - at < 60_000)) return known
        return try {
            val j = ctx.app.messenger.api.get("/v1/config")
            (j.optBoolean("google", false)).also { known = it; at = System.currentTimeMillis() }
        } catch (e: Exception) { known }
    }

    /** Перед входом чи підключенням Google: якщо ключа на сервері немає — браузер не відкривати, а сказати, що робити. */
    fun thenOpen(a: android.app.Activity, open: () -> Unit) {
        Thread {
            val on = enabled(a)
            a.runOnUiThread {
                when (on) {
                    true -> open()
                    false -> { a.info(a.getString(R.string.google_not_ready_title), a.getString(R.string.google_not_ready)); (a as? BaseActivity)?.say(a.getString(R.string.google_not_ready)) }
                    null -> a.info(a.getString(R.string.error_title), a.getString(R.string.no_connection))
                }
            }
        }.start()
    }
}
