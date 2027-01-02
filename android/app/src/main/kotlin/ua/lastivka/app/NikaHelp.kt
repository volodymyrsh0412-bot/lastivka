package ua.lastivka.app

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import java.io.File
import ua.lastivka.core.NikaHelper

/**
 * 12 (ніч), розділ 24: «Помічник Ніка». Ластівка просить Ніку описати фото, перетворити голосове на текст, перекласти
 * або відповісти на питання. Нічого не надсилається само: лише коли людина натиснула. Ключ у Ластівку не потрапляє.
 * Програма з іншим підписом нічого не отримує (та сама перевірка, що й у NikaService).
 */
object NikaHelp {
    class Result(val ok: Boolean, val text: String, val error: String)

    /** Програма Ніки зі службою помічника і справжнім підписом, або null. */
    fun nikaPackage(ctx: Context): String? = NikaHelper.PACKAGES.firstOrNull { pkg ->
        serviceOf(ctx, pkg) != null && Nika.trustedPackage(ctx, pkg)
    }

    /** Чи є Ніка взагалі (щоб показати розділ). */
    fun installed(ctx: Context): Boolean = NikaHelper.PACKAGES.any { try { ctx.packageManager.getPackageInfo(it, 0); true } catch (e: Exception) { false } }

    private fun serviceOf(ctx: Context, pkg: String): ComponentName? = try {
        val found = ctx.packageManager.queryIntentServices(Intent(NikaHelper.ACTION).setPackage(pkg), 0)
        found.firstOrNull()?.serviceInfo?.let { ComponentName(it.packageName, it.name) }
    } catch (e: Exception) { null }

    fun mode(ctx: Context): String = mess(ctx)?.setting("nika_helper", NikaHelper.OFF) ?: NikaHelper.OFF

    private fun mess(ctx: Context): ua.lastivka.core.Messenger? = ctx.app.let { if (it.messengerReady) it.messenger else null }

    fun enabled(ctx: Context): Boolean = mode(ctx) != NikaHelper.OFF && installed(ctx)

    // ------------------------------------------------------------------ розмова з Нікою

    private val main = Handler(Looper.getMainLooper())
    private var remote: Messenger? = null
    private var bound: ComponentName? = null
    private var ctxBound: Context? = null
    private val waiting = HashMap<String, (Result) -> Unit>()
    private val queued = ArrayList<Message>()
    private var counter = 0

    /** Скільки чекати відповіді: голосове й фото локальною моделлю бувають довгими. */
    var timeoutMs = 5 * 60_000L

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != 2) return
            val d = msg.data ?: return
            val id = d.getString("id") ?: return
            val cb = synchronized(waiting) { waiting.remove(id) } ?: return
            val error = d.getString("error").orEmpty()
            cb(Result(d.getBoolean("ok"), d.getString("text").orEmpty(), if (d.getBoolean("ok")) "" else error.ifEmpty { "failed" }))
            if (d.containsKey("allowed")) lastStatus = d
            unbindIfIdle()
        }
    })

    @Volatile var lastStatus: Bundle? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            remote = binder?.let { Messenger(it) }
            val list = ArrayList(queued); queued.clear()
            for (m in list) sendNow(m)
        }
        override fun onServiceDisconnected(name: ComponentName?) { remote = null; failAll("gone") }
        override fun onBindingDied(name: ComponentName?) { unbind(); failAll("gone") }
        override fun onNullBinding(name: ComponentName?) { unbind(); failAll("gone") }
    }

    private fun failAll(error: String) {
        val all = synchronized(waiting) { val l = waiting.values.toList(); waiting.clear(); l }
        queued.clear()
        for (cb in all) cb(Result(false, "", error))
    }

    /** Надсилає прохання Ніці. [done] завжди викликається один раз, на головному потоці. Повертає id (для «Скасувати»). */
    fun request(ctx: Context, command: String, mode: String, extras: Bundle = Bundle(), file: File? = null, done: (Result) -> Unit): String {
        val app = ctx.applicationContext
        val pkg = nikaPackage(app)
        val id = "lv" + (++counter) + "_" + System.currentTimeMillis()
        if (pkg == null) { main.post { done(Result(false, "", "not_allowed")) }; return id }
        val data = Bundle(extras)
        data.putInt("version", NikaHelper.VERSION); data.putString("id", id); data.putString("command", command); data.putString("mode", mode)
        if (file != null) {
            try { data.putParcelable("file", ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) }
            catch (e: Exception) { main.post { done(Result(false, "", "failed")) }; return id }
        }
        var answered = false
        val once: (Result) -> Unit = { r -> if (!answered) { answered = true; main.removeCallbacksAndMessages(id); done(r) } }
        synchronized(waiting) { waiting[id] = once }
        main.postAtTime({ val cb = synchronized(waiting) { waiting.remove(id) }; cb?.invoke(Result(false, "", "timeout")) }, id, android.os.SystemClock.uptimeMillis() + timeoutMs)
        val msg = Message.obtain().apply { what = 1; this.data = data; replyTo = replies }
        if (remote != null) sendNow(msg) else { queued.add(msg); bind(app, pkg) }
        return id
    }

    /** Скасувати прохання. Ніка отримує cancel, а людина одразу бачить, що скасовано. */
    fun cancel(ctx: Context, id: String) {
        val cb = synchronized(waiting) { waiting.remove(id) }
        cb?.invoke(Result(false, "", "cancelled"))
        val data = Bundle().apply { putInt("version", NikaHelper.VERSION); putString("id", id); putString("command", "cancel"); putString("mode", NikaHelper.LOCAL) }
        val msg = Message.obtain().apply { what = 1; this.data = data; replyTo = replies }
        if (remote != null) sendNow(msg)
    }

    private fun sendNow(m: Message) {
        try { remote?.send(m) } catch (e: Exception) { remote = null; failAll("gone") }
        // Копія файлу в Ластівці не лишається: дескриптор закривається одразу після передачі.
        try { (m.data?.get("file") as? ParcelFileDescriptor)?.close() } catch (e: Exception) { }
    }

    private fun bind(ctx: Context, pkg: String) {
        if (bound != null) return
        val comp = serviceOf(ctx, pkg) ?: run { failAll("not_allowed"); return }
        val ok = try { ctx.bindService(Intent().setComponent(comp), connection, Context.BIND_AUTO_CREATE) } catch (e: Exception) { false }
        if (!ok) { try { ctx.unbindService(connection) } catch (e: Exception) { }; failAll("not_allowed"); return }
        bound = comp; ctxBound = ctx
    }

    private fun unbind() {
        val c = ctxBound
        if (bound != null && c != null) try { c.unbindService(connection) } catch (e: Exception) { }
        bound = null; ctxBound = null; remote = null
    }

    private fun unbindIfIdle() { if (synchronized(waiting) { waiting.isEmpty() } && queued.isEmpty()) main.postDelayed({ if (synchronized(waiting) { waiting.isEmpty() }) unbind() }, 30_000) }

    /** Для тестів: забути зв'язок і все, що чекає. */
    internal fun resetForTest() { unbind(); synchronized(waiting) { waiting.clear() }; queued.clear(); lastStatus = null; timeoutMs = 5 * 60_000L }

    // ------------------------------------------------------------------ людські слова

    fun errorText(ctx: Context, error: String): String = ctx.getString(when (error) {
        "not_allowed" -> R.string.nh_err_not_allowed
        "no_model" -> R.string.nh_err_no_model
        "no_key" -> R.string.nh_err_no_key
        "no_memory" -> R.string.nh_err_no_memory
        "busy" -> R.string.nh_err_busy
        "offline" -> R.string.nh_err_offline
        "limit" -> R.string.nh_err_limit
        "too_long" -> R.string.nh_err_too_long
        "gone" -> R.string.nh_err_gone
        "timeout" -> R.string.nh_err_timeout
        else -> R.string.nh_err_failed
    }) + if (error in setOf("no_model", "no_memory", "failed") && mode(ctx) == NikaHelper.LOCAL) " " + ctx.getString(R.string.nh_try_key) else ""

    // ------------------------------------------------------------------ діалоги

    /**
     * Запускає прохання з вікном «Ніка думає» і кнопкою «Скасувати». Перед першим проханням через ключ питає згоди.
     * Результат показується з кнопками «Копіювати», «Вставити в поле» і «Закрити».
     */
    fun ask(a: BaseActivity, title: String, command: String, extras: Bundle = Bundle(), file: () -> File? = { null }, insert: ((String) -> Unit)? = null) {
        val mode = mode(a)
        if (mode == NikaHelper.OFF) return
        val m = mess(a) ?: return
        if (mode == NikaHelper.KEY && !m.settingBool("nika_helper_key_ok", false)) {
            AlertDialog.Builder(a).setTitle(R.string.nh_consent_title).setMessage(R.string.nh_consent_text)
                .setPositiveButton(R.string.nh_agree) { _, _ -> m.setSetting("nika_helper_key_ok", true); ask(a, title, command, extras, file, insert) }
                .setNegativeButton(R.string.nh_no_thanks, null).show()
            return
        }
        var id = ""
        val thinking = AlertDialog.Builder(a).setTitle(title).setMessage(R.string.nh_thinking)
            .setNegativeButton(R.string.cancel) { _, _ -> if (id.isNotEmpty()) cancel(a, id) }.setCancelable(false).show()
        a.say(a.getString(R.string.nh_thinking))
        a.task({ file() }, { f ->
            id = request(a, command, mode, extras, f) { r ->
                f?.takeIf { it.parentFile == a.cacheDir }?.delete()
                try { thinking.dismiss() } catch (e: Exception) { }
                if (r.error == "cancelled") return@request
                if (r.ok) result(a, title, r.text, insert)
                else AlertDialog.Builder(a).setTitle(title).setMessage(errorText(a, r.error)).setPositiveButton(android.R.string.ok, null).show()
            }
        }, { try { thinking.dismiss() } catch (e: Exception) { }; a.showError(it) })
    }

    private fun result(a: BaseActivity, title: String, text: String, insert: ((String) -> Unit)?) {
        val b = AlertDialog.Builder(a).setTitle(title).setMessage(text)
            .setPositiveButton(R.string.copy) { _, _ -> Share.copy(a, text) }
            .setNegativeButton(R.string.close, null)
        if (insert != null) b.setNeutralButton(R.string.nh_insert) { _, _ -> insert(text) }
        b.show()
    }
}
