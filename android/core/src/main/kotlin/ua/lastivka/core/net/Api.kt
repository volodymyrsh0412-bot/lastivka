package ua.lastivka.core.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(val status: Int, val code: String, val detail: String? = null) : IOException("$status $code")

/** Запити до сервера «Ластівки». Адреса сервера задається в одному місці (налаштування збірки). */
class Api(val baseUrl: String) {
    @Volatile var token: String? = null
    /** Додаткові заголовки (лише для автоматичних перевірок). */
    val extraHeaders = java.util.concurrent.ConcurrentHashMap<String, String>()

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun request(path: String): Request.Builder {
        val b = Request.Builder().url(baseUrl.trimEnd('/') + path)
        token?.let { b.header("Authorization", "Bearer $it") }
        for ((k, v) in extraHeaders) b.header(k, v)
        return b
    }

    private fun execute(r: Request): JSONObject {
        http.newCall(r).execute().use { resp -> return parse(resp) }
    }

    private fun parse(resp: Response): JSONObject {
        val text = resp.body?.string() ?: ""
        val j = try { if (text.isEmpty()) JSONObject() else JSONObject(text) } catch (e: Exception) { JSONObject().put("error", "bad_response") }
        if (!resp.isSuccessful) throw ApiException(resp.code, j.optString("error", "http_${resp.code}"), j.optString("detail").ifEmpty { null })
        return j
    }

    fun get(path: String): JSONObject = execute(request(path).get().build())
    fun post(path: String, body: JSONObject = JSONObject()): JSONObject = execute(request(path).post(body.toString().toRequestBody(jsonType)).build())
    fun put(path: String, body: JSONObject): JSONObject = execute(request(path).put(body.toString().toRequestBody(jsonType)).build())
    fun delete(path: String, body: JSONObject = JSONObject()): JSONObject = execute(request(path).delete(body.toString().toRequestBody(jsonType)).build())

    /** Надсилає вже зашифрований файл. */
    fun uploadBlob(file: File): JSONObject {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = file.length()
            override fun writeTo(sink: BufferedSink) { file.source().use { sink.writeAll(it) } }
        }
        return execute(request("/v1/blobs").post(body).build())
    }

    fun downloadBlob(id: String): InputStream {
        val resp = http.newCall(request("/v1/blobs/$id").get().build()).execute()
        if (!resp.isSuccessful) { resp.close(); throw ApiException(resp.code, if (resp.code == 404) "no_blob" else "http_${resp.code}") }
        return resp.body!!.byteStream()
    }

    /** Зв'язок у реальному часі: сервер лише каже «є нове», без тексту. */
    fun openSocket(onEvent: (JSONObject) -> Unit, onClosed: (Throwable?) -> Unit, onOpen: () -> Unit = {}): WebSocket {
        val wsUrl = baseUrl.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/v1/ws"
        val r = Request.Builder().url(wsUrl).header("Authorization", "Bearer ${token ?: ""}").build()
        return http.newWebSocket(r, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onOpen()
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text == "pong") return
                try { onEvent(JSONObject(text)) } catch (e: Exception) { /* незрозуміле повідомлення */ }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onClosed(null)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = onClosed(t)
        })
    }
}
