package ua.lastivka.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import ua.lastivka.core.net.ApiException
import java.io.File
import java.io.InputStream

/**
 * Google Диск. «Ластівка» просить найвужчі дозволи: drive.appdata (прихована папка програми
 * для копій) і drive.file (лише файли, які створила сама програма, для великих файлів).
 * Вхід через Google робить сервер, бо таємний ключ проєкту Google лежить лише там.
 */
class Drive(private val http: OkHttpClient, private val token: () -> String) {
    private fun req(url: String) = Request.Builder().url(url).header("Authorization", "Bearer ${token()}")

    private fun exec(r: Request): JSONObject = http.newCall(r).execute().use { resp ->
        val t = resp.body?.string() ?: ""
        if (!resp.isSuccessful) throw ApiException(resp.code, "drive_${resp.code}")
        if (t.isEmpty()) JSONObject() else JSONObject(t)
    }

    data class Quota(val limit: Long, val usage: Long) { val free: Long get() = if (limit <= 0) Long.MAX_VALUE else limit - usage }

    fun quota(): Quota {
        val q = exec(req("https://www.googleapis.com/drive/v3/about?fields=storageQuota").get().build()).getJSONObject("storageQuota")
        return Quota(q.optLong("limit", -1), q.optLong("usage", 0))
    }

    /** Файли копій у прихованій папці програми. */
    fun listBackups(): List<JSONObject> {
        val r = exec(req("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id,name,size,modifiedTime)&orderBy=modifiedTime%20desc").get().build())
        val a = r.getJSONArray("files")
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun fileBody(file: File, mime: String) = object : RequestBody() {
        override fun contentType() = mime.toMediaType()
        override fun contentLength() = file.length()
        override fun writeTo(sink: BufferedSink) { file.source().use { sink.writeAll(it) } }
    }

    fun upload(file: File, name: String, appData: Boolean): String {
        val meta = JSONObject().put("name", name)
        if (appData) meta.put("parents", org.json.JSONArray().put("appDataFolder"))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(fileBody(file, "application/octet-stream")).build()
        return exec(req("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id").post(body).build()).getString("id")
    }

    fun download(id: String): InputStream {
        val resp = http.newCall(req("https://www.googleapis.com/drive/v3/files/$id?alt=media").get().build()).execute()
        if (!resp.isSuccessful) { resp.close(); throw ApiException(resp.code, "drive_${resp.code}") }
        return resp.body!!.byteStream()
    }

    fun delete(id: String) {
        http.newCall(req("https://www.googleapis.com/drive/v3/files/$id").delete().build()).execute().close()
    }

    /** Великий файл для друга: доступ за посиланням (файл зашифрований, ключ лише в повідомленні). */
    fun shareByLink(id: String) {
        exec(req("https://www.googleapis.com/drive/v3/files/$id/permissions").post(JSONObject().put("role", "reader").put("type", "anyone").toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())).build())
    }

    companion object {
        /** Завантаження чужого відкритого за посиланням файлу без входу в Google. */
        fun publicDownload(http: OkHttpClient, id: String, apiKey: String): InputStream {
            val url = if (apiKey.isNotEmpty()) "https://www.googleapis.com/drive/v3/files/$id?alt=media&key=$apiKey"
            else "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
            val resp = http.newCall(Request.Builder().url(url).get().build()).execute()
            if (!resp.isSuccessful) { resp.close(); throw ApiException(resp.code, "drive_${resp.code}") }
            return resp.body!!.byteStream()
        }
    }
}
