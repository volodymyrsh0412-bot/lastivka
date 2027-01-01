package ua.lastivka.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Зб. 11: миттєві сповіщення через Google (Firebase Cloud Messaging) — без бібліотек Firebase.
 *
 * Програма сама отримує в Google адресу для сигналу (так, як це робить бібліотека Firebase):
 * 1) реєструє себе у Firebase Installations (звичайний запит https);
 * 2) просить сервіси Google на телефоні видати адресу для сигналів;
 * 3) кладе адресу на сервер Ластівки в кожен акаунт (push_token).
 * Сервер, коли телефон не на зв'язку, шле на цю адресу порожній сигнал. Телефон прокидається, сам забирає
 * зашифровані повідомлення й дзвінки. Текст і імена через Google не йдуть.
 *
 * Працює, лише коли збірка має google-services.json (BuildInfo.FCM) і на телефоні є сервіси Google.
 * Самі значення (адреса, ключі) не пишуться в журнал і не показуються.
 */
object Push {
    private const val GMS = "com.google.android.gms"
    private const val SDK = "a:18.0.0"
    private const val TAG = "LastivkaPush"

    /** Що показати в «Стан сповіщень». */
    enum class State { NO_BUILD, NO_GOOGLE, WAITING, OK, ERROR }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("push", Context.MODE_PRIVATE)

    fun hasGoogle(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(GMS, 0).applicationInfo?.enabled != false
    } catch (e: Exception) { false }

    /** Чи приходять сигнали через Google (на цьому телефоні, з цією збіркою). */
    fun available(ctx: Context): Boolean = BuildInfo.FCM && hasGoogle(ctx)

    fun state(ctx: Context): State = when {
        !BuildInfo.FCM -> State.NO_BUILD
        !hasGoogle(ctx) -> State.NO_GOOGLE
        prefs(ctx).getString("token", null) != null && prefs(ctx).getString("error", null) == null -> State.OK
        prefs(ctx).getString("error", null) != null -> State.ERROR
        else -> State.WAITING
    }

    fun working(ctx: Context) = state(ctx) == State.OK

    fun noteReceived(ctx: Context) = prefs(ctx).edit().putLong("got_at", System.currentTimeMillis()).apply()

    /** Рядок «Сигнал від Google»: чи надсилав його сервер, що відповів Google і чи дійшов він до телефона. */
    fun lastSignal(ctx: Context, server: JSONObject): String {
        fun time(t: Long) = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.US).format(java.util.Date(t))
        val at = server.optLong("push_at"); val code = server.optInt("push_code"); val got = prefs(ctx).getLong("got_at", 0)
        val a = when {
            at == 0L -> ctx.getString(R.string.sig_not_sent)
            code in 200..299 -> ctx.getString(R.string.sig_sent, time(at))
            else -> ctx.getString(R.string.sig_refused, time(at), code.toString())
        }
        return a + " " + if (got == 0L) ctx.getString(R.string.sig_never) else ctx.getString(R.string.sig_got, time(got))
    }

    /** Отримати (або оновити) адресу і покласти її в усі акаунти. Викликати не з головного потоку. */
    @Synchronized fun refresh(ctx: Context) {
        if (!available(ctx)) return
        val p = prefs(ctx)
        try {
            val token = p.getString("token", null)?.takeIf { System.currentTimeMillis() - p.getLong("token_at", 0) < 7 * DAY } ?: run {
                val auth = fisAuth(ctx)
                val t = register(ctx, auth)
                p.edit().putString("token", t).putLong("token_at", System.currentTimeMillis()).remove("error").apply()
                android.util.Log.i(TAG, "ok")
                t
            }
            p.edit().remove("error").apply()
            upload(ctx, token)
            // Google сказав серверу, що ця адреса вже не діє: беремо нову, а не кладемо ту саму ще раз.
            if (ctx.app.readyMessengers().any { (_, m) -> m.serverSettings().let { it.optInt("push_code", 200) == 404 && it.optLong("push_at") > p.getLong("token_at", 0) } }) {
                val t = register(ctx, fisAuth(ctx))
                p.edit().putString("token", t).putLong("token_at", System.currentTimeMillis()).apply()
                upload(ctx, t)
            }
        } catch (e: Exception) {
            p.edit().putString("error", e.javaClass.simpleName + ": " + (e.message ?: "").take(80)).apply()
            android.util.Log.w(TAG, "error " + e.javaClass.simpleName + " " + (e.message ?: "").take(80))
        }
    }

    /** Кожному акаунту — адреса для сигналу (один телефон, кілька акаунтів — кожен отримає свій сигнал). */
    private fun upload(ctx: Context, token: String) {
        for ((_, m) in ctx.app.readyMessengers()) try {
            if (m.serverSettings().optString("push_token") != token) m.updateProfile(JSONObject().put("push_token", token))
        } catch (e: Exception) { }
    }

    // ---------- Firebase Installations ----------

    private fun fisAuth(ctx: Context): String {
        val p = prefs(ctx)
        var fid = p.getString("fid", null)
        var refresh = p.getString("refresh", null)
        val auth = p.getString("auth", null)
        if (auth != null && p.getLong("auth_until", 0) > System.currentTimeMillis() + 3600_000L) return auth
        if (fid != null && refresh != null) {
            val r = http("https://firebaseinstallations.googleapis.com/v1/projects/${BuildInfo.FCM_PROJECT}/installations/$fid/authTokens:generate", ctx,
                JSONObject().put("installation", JSONObject().put("sdkVersion", SDK).put("appId", BuildInfo.FCM_APP_ID)), "FIS_v2 $refresh")
            if (r.first in 200..299) return saveAuth(ctx, JSONObject(r.second))
            // Запис у Google зник або зіпсувався — реєструємося заново.
            if (r.first != 401 && r.first != 404) throw java.io.IOException("fis ${r.first}")
        }
        fid = newFid()
        val r = http("https://firebaseinstallations.googleapis.com/v1/projects/${BuildInfo.FCM_PROJECT}/installations", ctx,
            JSONObject().put("fid", fid).put("appId", BuildInfo.FCM_APP_ID).put("authVersion", "FIS_v2").put("sdkVersion", SDK), null)
        if (r.first !in 200..299) throw java.io.IOException("fis ${r.first}")
        val j = JSONObject(r.second)
        refresh = j.getString("refreshToken")
        p.edit().putString("fid", j.optString("fid", fid)).putString("refresh", refresh).remove("token").apply()
        return saveAuth(ctx, j.getJSONObject("authToken"))
    }

    private fun saveAuth(ctx: Context, a: JSONObject): String {
        val token = a.getString("token")
        val secs = a.optString("expiresIn", "3600s").removeSuffix("s").toLongOrNull() ?: 3600L
        prefs(ctx).edit().putString("auth", token).putLong("auth_until", System.currentTimeMillis() + secs * 1000).apply()
        return token
    }

    /** Ідентифікатор установки, як у Firebase: 17 випадкових байтів, перші 4 біти 0111, base64 без доповнення, 22 знаки. */
    internal fun newFid(): String {
        val b = ByteArray(17); SecureRandom().nextBytes(b)
        b[0] = ((0x70) or (b[0].toInt() and 0x0f)).toByte()
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).substring(0, 22)
    }

    private fun http(url: String, ctx: Context, body: JSONObject, authorization: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("x-goog-api-key", BuildInfo.FCM_KEY)
            c.setRequestProperty("X-Android-Package", ctx.packageName)
            certSha1(ctx)?.let { c.setRequestProperty("X-Android-Cert", it) }
            if (authorization != null) c.setRequestProperty("Authorization", authorization)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes()) } ?: ""
            return code to text
        } finally { c.disconnect() }
    }

    private fun certSha1(ctx: Context): String? = try {
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            @Suppress("DEPRECATION") ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
        }
        sig?.let { MessageDigest.getInstance("SHA-1").digest(it.toByteArray()).joinToString("") { b -> "%02X".format(b) } }
    } catch (e: Exception) { null }

    // ---------- сервіси Google на телефоні ----------

    private fun gmsVersion(ctx: Context): Long = try {
        val i = ctx.packageManager.getPackageInfo(GMS, 0)
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else @Suppress("DEPRECATION") i.versionCode.toLong()
    } catch (e: Exception) { 0L }

    /** Просить сервіси Google видати адресу для сигналів. Так само, як це робить бібліотека Firebase. */
    private fun register(ctx: Context, fisAuth: String): String {
        val data = Bundle().apply {
            putString("scope", "*")
            putString("sender", BuildInfo.FCM_SENDER)
            putString("subtype", BuildInfo.FCM_SENDER)
            putString("gmp_app_id", BuildInfo.FCM_APP_ID)
            putString("gmsv", gmsVersion(ctx).toString())
            putString("osv", Build.VERSION.SDK_INT.toString())
            putString("app_ver", BuildInfo.BUILD.toString())
            putString("app_ver_name", BuildInfo.BUILD.toString())
            putString("firebase-app-name-hash", Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest("[DEFAULT]".toByteArray()), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            putString("Goog-Firebase-Installations-Auth", fisAuth)
            putString("appid", prefs(ctx).getString("fid", "") ?: "")
            putString("cliv", "fcm-24.1.0")
            putParcelable("app", PendingIntent.getBroadcast(ctx, 0, Intent("com.google.example.invalidpackage"), PendingIntent.FLAG_IMMUTABLE))
        }
        val reply = ask(ctx, data)
        reply.getString("registration_id")?.let { if (it.isNotEmpty() && !it.startsWith("RST")) return it }
        throw java.io.IOException("gms " + (reply.getString("error") ?: if (reply.containsKey("unregistered")) "unregistered" else "empty"))
    }

    /** Запит до сервісів Google через Messenger (так робить Firebase на сервісах Google від версії 12). */
    private fun ask(ctx: Context, data: Bundle): Bundle {
        val thread = HandlerThread("push-rpc").also { it.start() }
        val done = CountDownLatch(1)
        var result: Bundle? = null
        val replyTo = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                if (msg.arg1 != 1) return
                val d = msg.data
                result = if (d.getBoolean("unsupported", false)) Bundle().apply { putString("error", "unsupported") } else d.getBundle("data")
                done.countDown()
            }
        })
        var bound = false
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    val msg = Message.obtain().apply {
                        what = 1; arg1 = 1; this.replyTo = replyTo
                        setData(Bundle().apply { putBoolean("oneWay", false); putString("pkg", ctx.packageName); putBundle("data", data) })
                    }
                    Messenger(service).send(msg)
                } catch (e: Exception) { done.countDown() }
            }
            override fun onServiceDisconnected(name: ComponentName?) { done.countDown() }
        }
        try {
            bound = ctx.applicationContext.bindService(Intent("com.google.android.c2dm.intent.REGISTER").setPackage(GMS), conn, Context.BIND_AUTO_CREATE)
            if (!bound) throw java.io.IOException("gms bind")
            done.await(30, TimeUnit.SECONDS)
        } finally {
            if (bound) try { ctx.applicationContext.unbindService(conn) } catch (e: Exception) { }
            thread.quitSafely()
        }
        return result ?: throw java.io.IOException("gms timeout")
    }

    private const val DAY = 24 * 3600_000L
}

/**
 * Сигнал від Google: «є нове». Дані — лише вид сигналу, без тексту. Програма прокидається, з'єднується з сервером
 * для кожного акаунта і забирає повідомлення або дзвінок. Повідомлення показує звичайне сповіщення Ластівки,
 * тому двох однакових сповіщень не буває: сам сигнал нічого не показує.
 */
class PushReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
        val real = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("wrapped_intent", Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra("wrapped_intent")) ?: intent
        if (real.action != null && real.action != "com.google.android.c2dm.intent.RECEIVE") return
        Push.noteReceived(ctx)
        val kind = real.getStringExtra("t") ?: real.getStringExtra("message_type") ?: "new"
        val app = ctx.app
        val pending = goAsync()
        app.wakeFromPush(kind) { try { pending.finish() } catch (e: Exception) { } }
    }
}
