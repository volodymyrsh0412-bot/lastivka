package ua.lastivka.app

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File

/**
 * Голосове в текст (7.3) — лише на самому телефоні (Android 13+ з розпізнаванням без інтернету).
 * Голос нікуди не надсилається. Де телефон цього не вміє, пункту в меню немає.
 */
object Transcribe {
    fun available(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 33 && try { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) } catch (e: Throwable) { false }

    /** Розкодовує голосове (AAC) у звичайний звук PCM 16 біт, моно. Повертає файл і частоту. */
    private fun decode(src: File, out: File): Int {
        val ex = MediaExtractor(); ex.setDataSource(src.absolutePath)
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo()
        out.outputStream().buffered().use { os ->
            var inputDone = false; var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    val bytes = ByteArray(info.size); buf.get(bytes)
                    if (channels == 1) os.write(bytes) else {
                        // Лише перший канал.
                        var k = 0
                        while (k + 1 < bytes.size) { os.write(bytes[k].toInt()); os.write(bytes[k + 1].toInt()); k += 2 * channels }
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
        codec.stop(); codec.release(); ex.release()
        return rate
    }

    /** 12 (ніч): голосове у WAV моно 16 кГц для помічника Ніка. Файл у теці кешу, його видаляють після відповіді. */
    fun toWav16k(ctx: Context, src: File): File {
        val pcm = File(ctx.cacheDir, "nika-help.pcm")
        try {
            val rate = decode(src, pcm)
            val out = File(ctx.cacheDir, "nika-help.wav")
            out.writeBytes(ua.lastivka.core.NikaHelper.wav16k(pcm.readBytes(), rate))
            return out
        } finally { pcm.delete() }
    }

    /** Розпізнає голосове і повертає текст у done (на головному потоці) або помилку в fail. */
    fun run(a: BaseActivity, audio: File, done: (String) -> Unit, fail: () -> Unit) {
        if (Build.VERSION.SDK_INT < 33) { fail(); return }
        val pcm = File(a.cacheDir, "transcribe.pcm")
        a.task({ decode(audio, pcm) }, { rate ->
            try {
                val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(a)
                val pfd = ParcelFileDescriptor.open(pcm, ParcelFileDescriptor.MODE_READ_ONLY)
                val parts = ArrayList<String>()
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { parts.add(it) }; finish() }
                    override fun onSegmentResults(b: Bundle) { b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { parts.add(it) } }
                    override fun onEndOfSegmentedSession() { finish() }
                    override fun onError(error: Int) { if (parts.isNotEmpty()) finish() else { cleanup(); fail() } }
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(b: Bundle?) {}
                    override fun onEvent(t: Int, b: Bundle?) {}
                    private var finished = false
                    private fun cleanup() { try { rec.destroy() } catch (e: Exception) { }; try { pfd.close() } catch (e: Exception) { }; pcm.delete() }
                    private fun finish() { if (finished) return; finished = true; cleanup(); val t = parts.joinToString(" ").trim(); if (t.isEmpty()) fail() else done(t) }
                })
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uk-UA")
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
                rec.startListening(i)
            } catch (e: Throwable) { pcm.delete(); fail() }
        }, { pcm.delete(); fail() })
    }
}
