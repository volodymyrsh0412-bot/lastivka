package ua.lastivka.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Якщо програма впала, показує зрозумілий екран зі звітом, а не просто зникає.
 * Звіт: версія, модель телефона і назви місць у коді. Текст помилки не додається,
 * бо в ньому могли б опинитися дані людини. Сам нікуди не надсилається.
 */
object CrashReport {
    private const val LAST = "crash_last"

    fun isReportProcess(): Boolean =
        try { File("/proc/self/cmdline").readText().trim { it <= ' ' }.endsWith(":zvit") } catch (e: Exception) { false }

    fun install(ctx: Context) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val prefs = ctx.getSharedPreferences("crash", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val again = now - prefs.getLong(LAST, 0L) < 3000L
                prefs.edit().putLong(LAST, now).commit()
                if (again) { before?.uncaughtException(t, e) }
                else ctx.startActivity(Intent(ctx, CrashActivity::class.java).putExtra("report", text(e)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            } catch (x: Throwable) {
                before?.uncaughtException(t, e)
            }
            Process.killProcess(Process.myPid())
        }
    }

    fun text(e: Throwable): String {
        val b = StringBuilder()
        b.append("Ластівка ").append(BuildInfo.BUILD).append(", Android ").append(Build.VERSION.SDK_INT).append(", ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        var x: Throwable? = e
        var depth = 0
        while (x != null && depth < 5) {
            b.append(if (depth == 0) "" else "Причина: ").append(x.javaClass.name).append('\n')
            for (s in x.stackTrace.take(25)) b.append("  ").append(s.toString()).append('\n')
            x = x.cause
            depth++
        }
        return b.toString()
    }
}

/** Працює в окремому процесі, тому відкривається навіть тоді, коли решта програми не запускається. */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.crash_title)
        val report = intent.getStringExtra("report") ?: ""
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); fitsSystemWindows = true }
        box.addView(TextView(this).apply { text = getString(R.string.crash_title); textSize = 22f; if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        box.addView(TextView(this).apply { text = getString(R.string.crash_text); textSize = 18f })
        box.addView(Button(this).apply {
            text = getString(R.string.crash_send)
            setOnClickListener { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), getString(R.string.crash_send))) }
        })
        box.addView(Button(this).apply {
            text = getString(R.string.crash_copy)
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText(getString(R.string.crash_send), report))
                Toast.makeText(this@CrashActivity, getString(R.string.crash_copied), Toast.LENGTH_LONG).show()
            }
        })
        box.addView(Button(this).apply { text = getString(R.string.crash_close); setOnClickListener { finishAndRemoveTask() } })
        box.addView(TextView(this).apply { text = report; textSize = 14f })
        setContentView(ScrollView(this).apply { addView(box) })
    }
}
