package ua.lastivka.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.widget.LinearLayout

/**
 * «Потрібна допомога» (В8). Від початку вимкнено. Людина сама вибирає, кому надсилати, і текст.
 * Після натискання — 5 секунд, щоб скасувати. Це не виклик 112.
 */
object Help {
    fun enabled(ctx: Context) = ctx.app.messenger.settingBool("help_on", false)
    fun recipients(ctx: Context): List<String> = ctx.app.messenger.setting("help_to", "").split(",").filter { it.isNotEmpty() }

    fun press(a: BaseActivity) {
        val to = recipients(a).filter { a.m.store.contact(it)?.state == "friend" }
        if (to.isEmpty()) { a.info(a.getString(R.string.help_title), a.getString(R.string.help_need_setup)); return }
        var left = 5
        var cancelled = false
        val d = android.app.AlertDialog.Builder(a).setTitle(R.string.help_title).setMessage(a.getString(R.string.help_countdown, left))
            .setNegativeButton(R.string.cancel) { _, _ -> cancelled = true; a.say(a.getString(R.string.help_cancelled)) }.setCancelable(false).show()
        a.say(a.getString(R.string.help_countdown, left))
        val tick = object : Runnable {
            override fun run() {
                if (cancelled) return
                left--
                if (left > 0) { d.setMessage(a.getString(R.string.help_countdown, left)); a.app.main.postDelayed(this, 1000) }
                else { d.dismiss(); send(a, to) }
            }
        }
        a.app.main.postDelayed(tick, 1000)
    }

    private fun send(a: BaseActivity, to: List<String>) {
        val m = a.m
        val text = m.setting("help_text", "").ifBlank { a.getString(R.string.help_text_default) }
        a.bg { for (u in to) try { m.sendText(u, text) } catch (e: Exception) { } }
        a.toast(a.getString(R.string.help_sent, to.size)); a.say(a.getString(R.string.help_sent, to.size))
        if (m.settingBool("help_loc", true)) location(a) { l -> a.bg { for (u in to) try { m.sendLocation(u, l.latitude, l.longitude, l.accuracy) } catch (e: Exception) { } } }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun location(a: BaseActivity, done: (Location) -> Unit) {
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = a.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { try { lm.isProviderEnabled(it) } catch (e: Exception) { false } }
        val recent = providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }.filter { System.currentTimeMillis() - it.time < 5 * 60_000 }.minByOrNull { it.accuracy }
        if (recent != null) { done(recent); return }
        var sent = false
        val l = object : LocationListener {
            override fun onLocationChanged(loc: Location) { lm.removeUpdates(this); if (!sent) { sent = true; done(loc) } }
            override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        for (p in providers) try { lm.requestLocationUpdates(p, 0L, 0f, l, Looper.getMainLooper()) } catch (e: Exception) { }
        a.app.main.postDelayed({ lm.removeUpdates(l) }, 120_000)
    }
}

class HelpSettingsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); body = screen(getString(R.string.help_title)) {} }
    override fun onResume() { super.onResume(); build() }

    private fun build() {
        body.removeAllViews()
        body.addView(ui.text(getString(R.string.help_not_112), 16, p.danger))
        body.addView(ui.check(getString(R.string.help_enable), m.settingBool("help_on", false)) { m.setSetting("help_on", it) })
        val friends = m.store.contacts().filter { it.state == "friend" }.sortedBy { it.name.lowercase() }
        val chosen = Help.recipients(this).toSet()
        val names = friends.filter { it.id in chosen }.map { it.name }
        body.addView(ui.row(getString(R.string.help_recipients), if (names.isEmpty()) getString(R.string.help_recipients_none) else names.joinToString(", ")) {
            if (friends.isEmpty()) { info(getString(R.string.help_recipients), getString(R.string.no_friends_yet)); return@row }
            val checked = BooleanArray(friends.size) { friends[it].id in chosen }
            android.app.AlertDialog.Builder(this).setTitle(R.string.help_recipients)
                .setMultiChoiceItems(friends.map { it.name }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setPositiveButton(R.string.save) { _, _ -> m.setSetting("help_to", friends.filterIndexed { i, _ -> checked[i] }.joinToString(",") { it.id }); build() }
                .setNegativeButton(R.string.cancel, null).show()
        })
        val text = ui.input(getString(R.string.help_text_field), multiline = true).apply {
            setText(m.setting("help_text", "").ifBlank { getString(R.string.help_text_default) }); contentDescription = getString(R.string.help_text_field)
        }
        body.addView(text)
        body.addView(ui.button(getString(R.string.save), primary = false) { m.setSetting("help_text", text.text.toString().trim()); toast(getString(R.string.saved)) })
        body.addView(ui.check(getString(R.string.help_with_location), m.settingBool("help_loc", true)) { on ->
            m.setSetting("help_loc", on)
            if (on && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 41)
        })
    }
}
