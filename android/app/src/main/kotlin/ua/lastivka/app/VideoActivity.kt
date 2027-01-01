package ua.lastivka.app

import android.graphics.Color
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import ua.lastivka.core.model.Message
import java.io.File

/**
 * Відео на весь екран (1.3). Невеликі кнопки внизу: «Назад на 10 секунд», «Пауза», «Вперед на 10 секунд»,
 * місце у відео, «Швидкість», «Тільки звук», «Зберегти», «Закрити». Кнопки ховаються за кілька секунд;
 * з диктором — лише коли фокус не на кнопці. Скінчилося — повертаємося на те саме повідомлення в чаті.
 */
class VideoActivity : BaseActivity() {
    private lateinit var video: VideoView
    private lateinit var controls: LinearLayout
    private lateinit var status: TextView
    private lateinit var seek: SeekBar
    private lateinit var playBtn: android.widget.ImageButton
    private lateinit var speedBtn: TextView
    private var mp: MediaPlayer? = null
    private var msg: Message? = null
    private var file: File? = null
    private var controlsFocused = false
    private var seekByUser = false
    private val hide = Runnable { maybeHide() }
    private val tick = object : Runnable {
        override fun run() {
            if (!::video.isInitialized) return
            try { if (video.duration > 0) { seek.max = video.duration; seek.progress = video.currentPosition } } catch (e: Exception) { }
            video.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val chat = intent.getStringExtra("chat") ?: run { finish(); return }
        val id = intent.getStringExtra("msg") ?: run { finish(); return }
        msg = m.store.message(chat, id) ?: run { finish(); return }
        VoicePlayer.pause() // голосове не грає поверх відео
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VideoView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        controls = buildControls()
        root.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.setOnClickListener { showControls() }
        root.contentDescription = getString(R.string.video_position)
        setContentView(root)
        load()
    }

    private fun white(res: Int, desc: Int, onClick: () -> Unit) = ui.icon(res, getString(desc), Color.WHITE) { onClick(); showControls() }.also { b ->
        b.setOnFocusChangeListener { _, f -> controlsFocused = f }
        b.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info) }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) { controlsFocused = true; showControls() }
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) controlsFocused = false
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }

    private fun buildControls(): LinearLayout {
        val col = ui.vertical().apply { setBackgroundColor(0x99000000.toInt()); setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(8)) }
        seek = SeekBar(this).apply {
            contentDescription = getString(R.string.video_position); minimumHeight = ui.dp(48)
            // 11.5: поки відео грає, диктор мовчить. Повзунок сам не розповідає про кожен крок, а місце каже, коли на нього навели.
            stateDescriptionCompat(" ")
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                private fun quiet(type: Int) = !seekByUser && (type == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED || type == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                override fun sendAccessibilityEvent(host: View, type: Int) { if (!quiet(type)) super.sendAccessibilityEvent(host, type) }
                override fun sendAccessibilityEventUnchecked(host: View, e: android.view.accessibility.AccessibilityEvent) { if (!quiet(e.eventType)) super.sendAccessibilityEventUnchecked(host, e) }
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    if (android.os.Build.VERSION.SDK_INT >= 30) info.stateDescription = getString(R.string.player_pos, fmt(seek.progress), fmt(seek.max))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    seekByUser = true
                    return try { super.performAccessibilityAction(host, action, args) } finally { host.postDelayed({ seekByUser = false }, 600) }
                }
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { if (fromUser) video.seekTo(v) }
                override fun onStartTrackingTouch(s: SeekBar) { showControls() }
                override fun onStopTrackingTouch(s: SeekBar) { showControls() }
            })
        }
        col.addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)))
        val row = ui.horizontal().apply { gravity = Gravity.CENTER }
        row.addView(white(R.drawable.ic_replay_10, R.string.video_back) { video.seekTo(maxOf(0, video.currentPosition - 10_000)) })
        playBtn = white(R.drawable.ic_pause, R.string.pause) { if (video.isPlaying) video.pause() else video.start(); updatePlay() }
        row.addView(playBtn)
        row.addView(white(R.drawable.ic_forward_10, R.string.video_fwd) { video.seekTo(minOf(video.duration, video.currentPosition + 10_000)) })
        speedBtn = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER; minWidth = ui.dp(48); minHeight = ui.dp(48); isClickable = true; isFocusable = true
            setOnClickListener { val s = VoicePlayer.nextSpeed(this@VideoActivity); applySpeed(); say(getString(R.string.player_speed, speedLabel(s))); showControls() }
        }
        row.addView(speedBtn)
        row.addView(white(R.drawable.ic_headset, R.string.video_audio_only) { audioOnly() })
        row.addView(white(R.drawable.ic_save_alt, R.string.video_save) { msg?.let { Attachments.saveToDownloads(this, it) } })
        row.addView(white(R.drawable.ic_close, R.string.video_close) { finish() })
        col.addView(row)
        return col
    }

    private fun speedLabel(p: Int) = if (p % 100 == 0) "${p / 100}×" else "%.1f×".format(p / 100f).replace('.', ',')
    private fun fmt(ms: Int): String { val s = maxOf(0, ms) / 1000; return "%d:%02d".format(s / 60, s % 60) }

    private fun load() {
        val message = msg ?: return
        // Доповнення 1 до 12: межу місця досягнуто — спершу спитати (збільшити межу, звільнити, завантажити все одно).
        PhoneSpace.askManual(this, message) { loadNow(message) }
    }

    private fun loadNow(message: ua.lastivka.core.model.Message) {
        val total = message.media?.size ?: 0
        controls.visibility = View.GONE
        status.text = getString(R.string.video_downloading, Attachments.size(this, 0), Attachments.size(this, total))
        if (message.media?.local.isNullOrEmpty()) say(status.text.toString())
        task({ m.downloadMedia(message) { done, all -> runOnUiThread { status.text = getString(R.string.video_downloading, Attachments.size(this, done), Attachments.size(this, all)) } } }, { f ->
            file = f; status.text = ""; start(f)
        }, { status.text = getString(R.string.video_download_failed); say(status.text.toString()); ChatSounds.play(this, "error") })
    }

    private fun start(f: File) {
        video.setOnPreparedListener { p -> mp = p; applySpeed(); video.start(); updatePlay(); showControls(); video.post(tick) }
        video.setOnCompletionListener { nextOrFinish() } // повертаємося на те саме повідомлення в чаті
        video.setOnErrorListener { _, _, _ -> status.text = getString(R.string.video_error); say(status.text.toString()); ChatSounds.play(this, "error"); true }
        video.setVideoPath(f.absolutePath)
    }

    /** «Відео підряд» (від початку вимкнено): наступне відео чату, інакше назад до повідомлення. */
    private fun nextOrFinish() {
        val cur = msg ?: return finish()
        if (!m.settingBool("video_autoplay", false)) { finish(); return }
        val all = m.messages(cur.chatId)
        val next = all.dropWhile { it.msgId != cur.msgId }.drop(1).firstOrNull { MediaKind.isVideo(it) && !it.deleted } ?: run { finish(); return }
        msg = next; load()
    }

    private fun applySpeed() {
        val p = VoicePlayer.speedPercent(this)
        speedBtn.text = speedLabel(p); speedBtn.contentDescription = getString(R.string.player_speed, speedLabel(p))
        try { mp?.let { val was = it.isPlaying; it.playbackParams = it.playbackParams.setSpeed(p / 100f); if (!was) it.pause() } } catch (e: Exception) { }
    }

    private fun updatePlay() {
        val playing = video.isPlaying
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        playBtn.contentDescription = getString(if (playing) R.string.pause else R.string.play)
    }

    /** «Тільки звук»: відео грає як аудіо з погашеним екраном, у плеєрі Ластівки. */
    private fun audioOnly() {
        val f = file ?: return
        val message = msg ?: return
        val pos = video.currentPosition
        video.stopPlayback()
        VoicePlayer.playSoundOf(this, message, f, pos)
        finish()
    }

    private fun showControls() {
        controls.visibility = View.VISIBLE
        controls.removeCallbacks(hide)
        controls.postDelayed(hide, 4000)
    }

    private fun maybeHide() {
        val am = getSystemService(AccessibilityManager::class.java)
        // З диктором ховаємо лише тоді, коли фокус не на кнопці.
        if (am?.isTouchExplorationEnabled == true && controlsFocused) { controls.postDelayed(hide, 4000); return }
        if (video.isPlaying) controls.visibility = View.GONE else controls.postDelayed(hide, 4000)
    }

    override fun onPause() { super.onPause(); if (::video.isInitialized && video.isPlaying) { video.pause(); updatePlay() } }
}
