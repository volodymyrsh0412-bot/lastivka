package ua.lastivka.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.ContactsContract
import android.widget.CheckBox
import android.widget.EditText
import ua.lastivka.core.model.Message

/** Опитування, контакт і місце (Б8). Дозвіл на місцезнаходження питаємо лише в момент надсилання. */
object Extras {
    const val REQ_CONTACT = 21
    const val REQ_LOCATION = 22

    fun newPoll(a: BaseActivity, chatId: String) {
        val q = EditText(a).apply { hint = a.getString(R.string.poll_question); contentDescription = hint }
        val o = EditText(a).apply { hint = a.getString(R.string.poll_options); contentDescription = hint; minLines = 3; setSingleLine(false) }
        val multi = StateCheck(a).apply { text = a.getString(R.string.poll_multi); textSize = 17f }
        val box = a.ui.vertical(20).apply { addView(q); addView(o); addView(multi) }
        android.app.AlertDialog.Builder(a).setTitle(R.string.poll_title).setView(box)
            .setPositiveButton(R.string.send) { _, _ ->
                val opts = o.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (q.text.isBlank() || opts.size < 2) { a.info(a.getString(R.string.poll_title), a.getString(R.string.poll_need)); return@setPositiveButton }
                a.bg { a.m.sendPoll(chatId, q.text.toString(), opts, multi.isChecked) }
                ChatSounds.play(a, "sent")
            }.setNegativeButton(R.string.cancel, null).show()
    }

    fun pollText(a: BaseActivity, msg: Message): String {
        val opts = msg.extra.optJSONArray("o") ?: return msg.text
        val counts = a.m.pollCounts(msg); val mine = a.m.myVote(msg)
        val lines = (0 until opts.length()).map { i -> a.getString(R.string.poll_option_desc, opts.getString(i), counts.getOrElse(i) { 0 }) + if (i in mine) " (" + a.getString(R.string.poll_my) + ")" else "" }
        val q = msg.text.trim().let { if (it.isNotEmpty() && it.last() in "?!.…") it else "$it." }
        return a.getString(R.string.poll_desc, q, lines.joinToString("; "))
    }

    fun vote(a: BaseActivity, msg: Message) {
        val opts = msg.extra.optJSONArray("o") ?: return
        val names = (0 until opts.length()).map { opts.getString(it) }
        if (msg.extra.optBoolean("multi")) a.pickMany(a.getString(R.string.poll_vote), names, a.getString(R.string.poll_vote)) { picked -> a.bg { a.m.vote(msg, picked) } }
        else a.choose(msg.text, names) { i -> a.bg { a.m.vote(msg, listOf(i)) } }
    }

    fun pickContact(a: BaseActivity) {
        // Вибір одного контакту системою: читати всю книгу контактів не потрібно, дозволу теж.
        a.startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_CONTACT)
    }

    fun onContactPicked(a: BaseActivity, chatId: String, uri: Uri) {
        try {
            a.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0) ?: ""; val phone = c.getString(1) ?: ""
                    a.bg { a.m.sendContact(chatId, name, phone) }
                    ChatSounds.play(a, "sent")
                }
            }
        } catch (e: Exception) { a.showError(e) }
    }

    fun callContact(a: BaseActivity, msg: Message) {
        try { a.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + msg.extra.optString("p")))) } catch (e: Exception) { a.showError(e) }
    }

    fun saveContact(a: BaseActivity, msg: Message) {
        val i = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, msg.extra.optString("n")).putExtra(ContactsContract.Intents.Insert.PHONE, msg.extra.optString("p"))
        try { a.startActivity(i) } catch (e: Exception) { a.showError(e) }
    }

    fun sendLocation(a: BaseActivity, chatId: String) {
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            a.pendingLocationChat = chatId
            a.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            return
        }
        findAndSend(a, chatId)
    }

    @Suppress("MissingPermission", "DEPRECATION")
    fun findAndSend(a: BaseActivity, chatId: String) {
        val lm = a.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { try { lm.isProviderEnabled(it) } catch (e: Exception) { false } }
        if (providers.isEmpty()) { a.info(a.getString(R.string.attach_location), a.getString(R.string.location_off)); return }
        a.say(a.getString(R.string.location_finding)); a.toast(a.getString(R.string.location_finding))
        var done = false
        val confirmSend = { l: Location ->
            if (!done && LiveLocation.pendingMinutes > 0) { done = true; LiveLocation.confirm(a, chatId, l) }
            if (!done) {
                done = true
                a.confirm(a.getString(R.string.attach_location), a.getString(R.string.location_send_q, l.accuracy.toInt()), a.getString(R.string.send)) {
                    a.bg { a.m.sendLocation(chatId, l.latitude, l.longitude, l.accuracy) }
                    ChatSounds.play(a, "sent")
                }
            }
        }
        val recent = providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }
            .filter { System.currentTimeMillis() - it.time < 2 * 60_000 }.minByOrNull { it.accuracy }
        if (recent != null) { confirmSend(recent); return }
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) { lm.removeUpdates(this); a.runOnUiThread { confirmSend(l) } }
            override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        for (p in providers) try { lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper()) } catch (e: Exception) { }
        a.app.main.postDelayed({
            lm.removeUpdates(listener)
            if (!done) { done = true; a.info(a.getString(R.string.attach_location), a.getString(R.string.location_off)) }
        }, 60_000)
    }
}
