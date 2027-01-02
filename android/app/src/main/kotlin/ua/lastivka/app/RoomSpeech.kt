package ua.lastivka.app

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import ua.lastivka.core.Messenger
import java.util.Locale

/*
 * 12 (ніч), розділ 19. Голос «Ластівки» в кімнатах.
 * «Мій диктор» (від початку) — як було: оголошення для диктора. Або будь-який синтезатор телефона, з його справжніми мовами й голосами.
 * Вибраного синтезатора немає або він не відповідає — говорить диктор. Диктора не ввімкнено — говорить звичайний синтезатор телефона.
 * Події стоять у черзі й не перебивають одна одну; коли їх багато, об'єднуються («Троє зайшли: …»).
 * Власного мовлення диктора не чіпаємо. Після виходу з кімнати синтезатор звільняється.
 */

/** Налаштування голосу кімнат (для всього акаунта, не для однієї кімнати). */
object RoomSpeechPrefs {
    const val READER = "reader"
    fun engine(m: Messenger) = m.setting("room_tts", READER)
    fun lang(m: Messenger) = m.setting("room_tts_lang", "")
    fun voice(m: Messenger) = m.setting("room_tts_voice", "")
    /** Повзунки: 0..30, середина 10 = звичайно (100 %). */
    fun rate(m: Messenger) = m.setting("room_tts_rate", "10").toIntOrNull() ?: 10
    fun pitch(m: Messenger) = m.setting("room_tts_pitch", "10").toIntOrNull() ?: 10
    /** 0..20, 20 = 100 %. */
    fun volume(m: Messenger) = m.setting("room_tts_volume", "20").toIntOrNull() ?: 20
    fun percent(v: Int) = 50 + v * 5
}

/** Одна подія кімнати для черги. */
class RoomSay(val kind: Int, val nick: String, val text: String) {
    companion object { const val IN = 1; const val OUT = 2; const val MSG = 3; const val OTHER = 0 }
}

/** Як об'єднати чергу в фрази. Окремо, щоб перевірити тестом. */
object RoomSpeechMerge {
    fun merge(ctx: Context, list: List<RoomSay>): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < list.size) {
            val k = list[i].kind
            var j = i
            while (j < list.size && list[j].kind == k && k != RoomSay.OTHER) j++
            if (j == i) j = i + 1
            val run = list.subList(i, j)
            val joinable = k == RoomSay.IN || k == RoomSay.OUT
            when {
                joinable && run.size >= 2 -> {
                    val names = run.map { it.nick }.distinct().joinToString(", ")
                    val res = when {
                        run.size == 2 -> if (k == RoomSay.IN) R.string.room_two_in else R.string.room_two_out
                        run.size == 3 -> if (k == RoomSay.IN) R.string.room_three_in else R.string.room_three_out
                        else -> if (k == RoomSay.IN) R.string.room_many_in else R.string.room_many_out
                    }
                    out.add(ctx.getString(res, names))
                }
                k == RoomSay.MSG && run.size > 3 -> out.add(ctx.resources.getQuantityString(R.plurals.room_msgs_n, run.size, run.size))
                else -> run.mapTo(out) { it.text }
            }
            i = j
        }
        return out
    }
}

/** Хто говорить у кімнаті і як. Живе від входу в кімнату до виходу. */
object RoomSpeech {
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayList<RoomSay>()
    private var tts: TextToSpeech? = null
    private var ttsEngine = ""       // для якого синтезатора створено tts ("" — звичайний телефона)
    private var ttsReady = false
    private var broken = false       // вибраний синтезатор не відповів — до кінця кімнати говорить диктор
    private var busyUntil = 0L
    private var pending = 0          // фраз синтезатора ще не доказано
    private val next = Runnable { pump() }
    private var m: Messenger? = null

    /** Поки говорить голос кімнати синтезатором: мікрофон «від голосу» не вмикається від нього. */
    @Volatile var speaking = false; private set

    /** Для тестів: що сказано і яким шляхом. */
    internal var spoken: ((route: String, text: String) -> Unit)? = null

    fun begin(mm: Messenger) { m = mm; broken = false }

    fun say(ctx: Context, e: RoomSay) {
        if (e.text.isBlank()) return
        queue.add(e); main.removeCallbacks(next); main.post(next)
    }

    fun clear() { queue.clear(); main.removeCallbacks(next) }

    /** Вийшли з кімнати: черга порожня, синтезатор звільнено. */
    fun release() {
        clear(); m = null; pending = 0; speaking = false
        try { tts?.stop(); tts?.shutdown() } catch (e: Exception) { }
        tts = null; ttsReady = false; ttsEngine = ""
    }

    private fun readerOn(ctx: Context) = ctx.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true

    /** Яким шляхом говорити зараз: "reader" або пакет синтезатора ("" — звичайний синтезатор телефона). */
    internal fun route(ctx: Context): String {
        val mm = m
        val want = mm?.let { RoomSpeechPrefs.engine(it) } ?: RoomSpeechPrefs.READER
        if (want == RoomSpeechPrefs.READER) return if (readerOn(ctx)) "reader" else ""
        val installed = TtsVoices.engines(ctx).map { it.first }
        return if (broken || want !in installed) (if (readerOn(ctx)) "reader" else "") else want
    }

    private fun pump() {
        val app = LastivkaApp.instance
        val now = android.os.SystemClock.uptimeMillis()
        if (now < busyUntil || pending > 0) { main.postDelayed(next, maxOf(200L, busyUntil - now)); return }
        if (queue.isEmpty()) return
        val phrases = RoomSpeechMerge.merge(app, queue.toList()); queue.clear()
        val r = route(app)
        if (r == "reader") {
            // Як раніше: оголошення для диктора, наступне — коли попереднє приблизно дочиталося.
            var delay = 0L
            for (p in phrases) { main.postDelayed({ announce(app, p) }, delay); delay += length(p) }
            busyUntil = now + delay
        } else speakTts(app, r, phrases)
    }

    private fun length(t: String) = (700 + t.length * 65).toLong().coerceAtMost(8_000)

    private fun announce(ctx: Context, text: String) {
        spoken?.invoke("reader", text)
        try {
            val am = ctx.getSystemService(AccessibilityManager::class.java)
            if (am?.isEnabled != true) return
            val ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            ev.text.add(text); ev.packageName = ctx.packageName; ev.className = javaClass.name
            am.sendAccessibilityEvent(ev)
        } catch (e: Exception) { }
    }

    private fun speakTts(ctx: Context, engine: String, phrases: List<String>) {
        val mm = m
        if (tts == null || ttsEngine != engine) {
            try { tts?.shutdown() } catch (e: Exception) { }
            ttsReady = false; ttsEngine = engine
            tts = TtsVoices.open(ctx, engine) { ok -> main.post { if (ok) { ttsReady = true; speakTts(ctx, engine, phrases) } else fail(ctx, phrases) } }
            return
        }
        val t = tts ?: return
        if (!ttsReady) { main.postDelayed({ speakTts(ctx, engine, phrases) }, 300); return }
        mm?.let { TtsVoices.apply(t, it) }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { speaking = true }
            override fun onDone(id: String?) { main.post { pending = maxOf(0, pending - 1); if (pending == 0) { speaking = false; main.post(next) } } }
            @Deprecated("old") override fun onError(id: String?) { onDone(id) }
        })
        val vol = (mm?.let { RoomSpeechPrefs.volume(it) } ?: 20) / 20f
        for ((i, p) in phrases.withIndex()) {
            spoken?.invoke("tts:$engine", p)
            val b = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, vol) }
            if (t.speak(p, TextToSpeech.QUEUE_ADD, b, "room-" + System.nanoTime() + "-" + i) == TextToSpeech.SUCCESS) pending++
        }
        if (pending == 0) { fail(ctx, phrases); return }
        // Не відповів за розумний час — кажемо диктором і далі до кінця кімнати говорить диктор.
        val expect = phrases.sumOf { length(it) } + 6_000
        main.postDelayed({ if (pending > 0 && !speaking && ttsEngine == engine) { pending = 0; fail(ctx, phrases) } }, expect)
    }

    private fun fail(ctx: Context, phrases: List<String>) {
        val was = ttsEngine
        if (was.isNotEmpty()) broken = true
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null; ttsReady = false; ttsEngine = ""; speaking = false
        // Вибраний синтезатор не відповів: диктор, а якщо його немає — звичайний синтезатор телефона (один раз, без кола).
        if (readerOn(ctx)) { var d = 0L; for (p in phrases) { main.postDelayed({ announce(ctx, p) }, d); d += length(p) }; busyUntil = android.os.SystemClock.uptimeMillis() + d }
        else if (was.isNotEmpty()) { speakTts(ctx, "", phrases); return }
        main.post(next)
    }
}

/** Синтезатори телефона: відкрити, мови й голоси, застосувати налаштування. */
object TtsVoices {
    /** Встановлені синтезатори: пакет → назва. Без з'єднання з ними. */
    fun engines(ctx: Context): List<Pair<String, String>> = try {
        val pm = ctx.packageManager
        pm.queryIntentServices(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .mapNotNull { r -> r.serviceInfo?.let { it.packageName to (r.loadLabel(pm)?.toString()?.takeIf { l -> l.isNotBlank() } ?: it.packageName) } }
            .distinctBy { it.first }.sortedBy { it.second.lowercase() }
    } catch (e: Exception) { emptyList() }

    fun open(ctx: Context, engine: String, done: (Boolean) -> Unit): TextToSpeech {
        var t: TextToSpeech? = null
        val l = TextToSpeech.OnInitListener { st -> done(st == TextToSpeech.SUCCESS) }
        t = if (engine.isEmpty()) TextToSpeech(ctx.applicationContext, l) else TextToSpeech(ctx.applicationContext, l, engine)
        // 14: голос кімнати — звичайний звук, як і голоси людей: «розмова» перемикала Samsung у режим дзвінка.
        t.setAudioAttributes(RoomAudio.playbackAttributes())
        return t
    }

    fun voices(t: TextToSpeech): List<Voice> = try { (t.voices ?: emptySet()).filter { !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }.sortedWith(compareBy({ it.locale.toLanguageTag() }, { it.isNetworkConnectionRequired }, { it.name })) } catch (e: Exception) { emptyList() }

    fun languages(t: TextToSpeech): List<Locale> = voices(t).map { it.locale }.distinctBy { it.toLanguageTag() }.sortedBy { it.getDisplayName(it) }

    fun apply(t: TextToSpeech, m: Messenger) {
        val all = voices(t)
        val lang = RoomSpeechPrefs.lang(m); val vname = RoomSpeechPrefs.voice(m)
        val v = all.firstOrNull { it.name == vname && (lang.isEmpty() || it.locale.toLanguageTag() == lang) }
        try {
            if (v != null) t.voice = v
            else if (lang.isNotEmpty()) t.language = Locale.forLanguageTag(lang)
            t.setSpeechRate(RoomSpeechPrefs.percent(RoomSpeechPrefs.rate(m)) / 100f)
            t.setPitch(RoomSpeechPrefs.percent(RoomSpeechPrefs.pitch(m)) / 100f)
        } catch (e: Exception) { }
    }

    /** Назва голосу для людини: «Голос 2, без інтернету» — справжні назви синтезаторів незрозумілі. */
    fun label(ctx: Context, list: List<Voice>, v: Voice): String {
        val same = list.filter { it.locale.toLanguageTag() == v.locale.toLanguageTag() }
        return ctx.getString(R.string.room_tts_voice_n, same.indexOf(v) + 1, ctx.getString(if (v.isNetworkConnectionRequired) R.string.room_tts_online else R.string.room_tts_offline))
    }
}

/** Налаштування › Вітальня › Голос у кімнатах. */
object RoomSpeechSettings {
    private var preview: TextToSpeech? = null
    private var previewEngine: String? = null

    fun stopPreview() { try { preview?.stop(); preview?.shutdown() } catch (e: Exception) { }; preview = null; previewEngine = null }

    fun build(a: BaseActivity, body: LinearLayout, refill: () -> Unit) {
        val m = a.m
        // 14, розділ 14: з якого мікрофона говорити в кімнатах. Міняється й посеред розмови.
        val micOpts = listOf(RoomAudio.MIC_PHONE to a.getString(R.string.room_mic_phone), RoomAudio.MIC_HEADSET to a.getString(R.string.room_mic_headset))
        body.addView(a.ui.row(a.getString(R.string.room_mic_from), micOpts.firstOrNull { it.first == RoomAudio.micChoice(a) }?.second ?: micOpts[0].second) {
            a.choose(a.getString(R.string.room_mic_from), micOpts.map { it.second }) { i -> RoomAudio.setMicChoice(a, micOpts[i].first); refill() }
        })
        body.addView(a.ui.text(a.getString(R.string.room_mic_explain), 15, a.p.text2))
        body.addView(a.ui.title(a.getString(R.string.room_tts_title), 20))
        body.addView(a.ui.text(a.getString(R.string.room_tts_explain), 15, a.p.text2))
        val engines = TtsVoices.engines(a)
        val cur = RoomSpeechPrefs.engine(m)
        val opts = listOf(RoomSpeechPrefs.READER to a.getString(R.string.room_tts_reader)) + engines
        val curLabel = opts.firstOrNull { it.first == cur }?.second ?: a.getString(R.string.room_tts_reader)
        body.addView(a.ui.row(a.getString(R.string.room_tts_engine), curLabel) {
            a.choose(a.getString(R.string.room_tts_engine), opts.map { it.second }) { i ->
                m.setSetting("room_tts", opts[i].first); m.setSetting("room_tts_lang", ""); m.setSetting("room_tts_voice", ""); stopPreview(); refill()
            }
        })
        val readerOn = a.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true
        if (cur == RoomSpeechPrefs.READER) {
            body.addView(a.ui.text(a.getString(if (readerOn) R.string.room_tts_reader_own else R.string.room_tts_reader_off), 15, a.p.text2))
        } else if (engines.none { it.first == cur }) {
            body.addView(a.ui.text(a.getString(R.string.room_tts_missing), 15, a.p.text2))
        } else {
            val langRow = a.ui.row(a.getString(R.string.room_tts_lang), a.getString(R.string.room_tts_loading)) {}
            val voiceRow = a.ui.row(a.getString(R.string.room_tts_voice), a.getString(R.string.room_tts_loading)) {}
            body.addView(langRow); body.addView(voiceRow)
            withPreview(a, cur) { t ->
                if (t == null) { setSub(langRow, a.getString(R.string.room_tts_no_answer)); setSub(voiceRow, ""); return@withPreview }
                val langs = TtsVoices.languages(t)
                val curLang = RoomSpeechPrefs.lang(m)
                val langOpts = listOf("" to a.getString(R.string.room_tts_as_phone)) + langs.map { it.toLanguageTag() to it.getDisplayName(it).replaceFirstChar { c -> c.titlecase(it) } }
                setSub(langRow, langOpts.firstOrNull { it.first == curLang }?.second ?: langOpts[0].second)
                langRow.setOnClickListener { a.choose(a.getString(R.string.room_tts_lang), langOpts.map { it.second }) { i -> m.setSetting("room_tts_lang", langOpts[i].first); m.setSetting("room_tts_voice", ""); refill() } }
                val vs = TtsVoices.voices(t).filter { curLang.isNotEmpty() && it.locale.toLanguageTag() == curLang }
                val voiceOpts = listOf("" to a.getString(R.string.room_tts_as_phone)) + vs.map { it.name to TtsVoices.label(a, vs, it) }
                setSub(voiceRow, voiceOpts.firstOrNull { it.first == RoomSpeechPrefs.voice(m) }?.second ?: voiceOpts[0].second)
                voiceRow.setOnClickListener { a.choose(a.getString(R.string.room_tts_voice), voiceOpts.map { it.second }) { i -> m.setSetting("room_tts_voice", voiceOpts[i].first); refill() } }
            }
            body.addView(a.ui.slider(a.getString(R.string.room_tts_rate), 30, RoomSpeechPrefs.rate(m), { "${RoomSpeechPrefs.percent(it)} %" }) { m.setSetting("room_tts_rate", it.toString()) })
            body.addView(a.ui.slider(a.getString(R.string.room_tts_pitch), 30, RoomSpeechPrefs.pitch(m), { "${RoomSpeechPrefs.percent(it)} %" }) { m.setSetting("room_tts_pitch", it.toString()) })
            body.addView(a.ui.slider(a.getString(R.string.room_tts_volume), 20, RoomSpeechPrefs.volume(m), { "${it * 5} %" }) { m.setSetting("room_tts_volume", it.toString()) })
        }
        body.addView(a.ui.button(a.getString(R.string.room_tts_listen)) { listen(a) })
    }

    private fun setSub(row: LinearLayout, text: String) {
        // Рядок ui.row: останній TextView у ньому — підпис.
        fun find(v: android.view.View): android.widget.TextView? {
            if (v is android.view.ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i))?.let { return it }
            return v as? android.widget.TextView
        }
        find(row)?.text = text
        row.contentDescription = null
    }

    private fun withPreview(a: BaseActivity, engine: String, done: (TextToSpeech?) -> Unit) {
        val have = preview
        if (have != null && previewEngine == engine) { done(have); return }
        stopPreview()
        var answered = false
        val h = Handler(Looper.getMainLooper())
        previewEngine = engine
        preview = TtsVoices.open(a, if (engine == RoomSpeechPrefs.READER) "" else engine) { ok -> h.post { if (!answered) { answered = true; done(if (ok) preview else null) } } }
        h.postDelayed({ if (!answered) { answered = true; done(null) } }, 8_000)
    }

    private fun listen(a: BaseActivity) {
        val m = a.m
        val cur = RoomSpeechPrefs.engine(m)
        val readerOn = a.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true
        val text = a.getString(R.string.room_tts_sample)
        if (cur == RoomSpeechPrefs.READER && readerOn) { a.say(text); return }
        val engine = if (cur == RoomSpeechPrefs.READER) "" else cur
        withPreview(a, engine) { t ->
            if (t == null) { if (readerOn) a.say(a.getString(R.string.room_tts_no_answer) + " " + text) else a.toast(a.getString(R.string.room_tts_no_answer)); return@withPreview }
            TtsVoices.apply(t, m)
            t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, RoomSpeechPrefs.volume(m) / 20f) }, "preview")
        }
    }
}
