package ua.lastivka.app

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.format.Formatter
import ua.lastivka.core.model.Message
import ua.lastivka.core.model.MsgKind
import java.io.File

/** Фото й файли (версія 2): перед надсиланням фото — «Стиснути» або «Без змін». */
object Attachments {
    fun size(ctx: Context, bytes: Long): String = Formatter.formatShortFileSize(ctx, bytes)

    private fun nameOf(ctx: Context, uri: Uri): Pair<String, Long> {
        var name = "file"; var size = 0L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { name = c.getString(0) ?: name; size = c.getLong(1) }
        }
        return name to size
    }

    fun send(a: BaseActivity, chatId: String, uri: Uri, photo: Boolean, once: Boolean = false) {
        val (name, size) = nameOf(a, uri)
        val mime = a.contentResolver.getType(uri) ?: "application/octet-stream"
        val max = 50L * 1024 * 1024
        val isImage = mime.startsWith("image/")
        val isVideo = mime.startsWith("video/")
        fun go(compress: Boolean) {
            a.task({
                val tmp = File(a.cacheDir, "send-${System.currentTimeMillis()}-$name")
                a.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                val big = tmp.length() > max
                if (big && !(isImage && compress)) { tmp.delete(); throw IllegalStateException("big") }
                if (isImage && compress) {
                    val out = File(a.cacheDir, "photo-${System.currentTimeMillis()}.jpg")
                    val (w, h) = compressPhoto(tmp, out)
                    tmp.delete()
                    a.m.sendMedia(chatId, MsgKind.PHOTO, out, "image/jpeg", name.substringBeforeLast('.') + ".jpg", width = w, height = h, once = once); out.delete()
                } else {
                    val kind = when { isImage && photo -> MsgKind.PHOTO; isVideo -> MsgKind.VIDEO; else -> MsgKind.FILE }
                    a.m.sendMedia(chatId, kind, tmp, mime, name, once = once && kind != MsgKind.FILE); tmp.delete()
                }
            }, { a.say(a.getString(R.string.file_sent)) }, { e ->
                if (e.message == "big") BigFiles.offer(a, chatId, uri, name, size, mime) else a.showError(e)
            })
        }
        if (isImage || isVideo) {
            AlertDialog.Builder(a).setTitle(name).setMessage(a.getString(R.string.compress_q, size(a, size)))
                .setPositiveButton(R.string.compress) { _, _ -> go(isImage) }
                .setNeutralButton(R.string.no_changes) { _, _ -> go(false) }
                .setNegativeButton(R.string.cancel, null).show()
            if (isVideo) a.toast(a.getString(R.string.video_no_compress))
        } else go(false)
    }

    /** Стискання фото: найбільша сторона 1600 пікселів, JPEG 80 %. */
    fun compressPhoto(src: File, out: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / sample > 3200) sample *= 2
        var bmp = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        val scale = 1600f / maxOf(bmp.width, bmp.height)
        val rot = try { when (ExifInterface(src.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f } } catch (e: Exception) { 0f }
        if (scale < 1f || rot != 0f) {
            val mtx = Matrix().apply { if (scale < 1f) postScale(scale, scale); if (rot != 0f) postRotate(rot) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mtx, true)
        }
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return bmp.width to bmp.height
    }

    fun thumb(f: File, maxPx: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > maxPx * 2) s *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /** Відкрити вкладення іншою програмою (переглядач фото, документів). */
    fun open(a: BaseActivity, msg: Message) { if (!ViewOnce.onOpen(a, msg)) PhoneSpace.askManual(a, msg) { openNow(a, msg) } }

    private fun openNow(a: BaseActivity, msg: Message) {
        a.task({ a.m.downloadMedia(msg) }, { f ->
            try {
                a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(FilesProvider.uri(a, f), msg.media?.mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: Exception) { a.info(a.getString(R.string.open), a.getString(R.string.no_app_to_open)) }
        }, { e -> if (e.message == "drive_needed") BigFiles.download(a, msg) else a.showError(e) })
    }

    /** Звичайна папка «Ластівка»: те, що людина сама зберегла. Лишається після видалення програми. */
    fun saveToDownloads(a: BaseActivity, msg: Message) {
        a.task({
            val f = a.m.downloadMedia(msg)
            val name = msg.media?.name?.ifEmpty { f.name } ?: f.name
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, msg.media?.mime ?: "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ластівка")
                }
                val uri = a.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                a.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Ластівка").also { it.mkdirs() }
                f.copyTo(File(dir, name), overwrite = true)
            }
            name
        }, { a.toast(a.getString(R.string.saved_to_folder, it)) })
    }
}

/**
 * Великі файли (версія 2): телефон шифрує файл і кладе на Google Диск того, хто надсилає.
 * Друг отримує ключ у повідомленні, його телефон завантажує файл, після цього файл із Диска видаляється.
 */
object BigFiles {
    fun offer(a: BaseActivity, chatId: String, uri: Uri, name: String, size: Long, mime: String) {
        if (!GoogleAuth.connected(a)) {
            a.confirm(a.getString(R.string.big_file), a.getString(R.string.big_file_need_google, Attachments.size(a, size)), a.getString(R.string.google_connect)) { GoogleAuth.start(a, "link") }
            return
        }
        a.confirm(a.getString(R.string.big_file), a.getString(R.string.big_file_via_drive, Attachments.size(a, size)), a.getString(R.string.send)) {
            a.task({
                val tmp = File(a.cacheDir, "big-${System.currentTimeMillis()}")
                a.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                DriveFiles.sendBig(a, chatId, tmp, name, mime)
                tmp.delete()
            }, { a.say(a.getString(R.string.file_sent)) })
        }
    }

    fun download(a: BaseActivity, msg: Message) {
        a.task({ DriveFiles.receiveBig(a, msg) }, { a.toast(a.getString(R.string.downloaded)) })
    }
}
