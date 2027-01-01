package ua.lastivka.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.util.Patterns

/**
 * Посилання в повідомленнях (Б11). Кілька посилань — людина вибирає. Запрошення Ластівки завжди
 * відкриваються тут. Як відкривати решту — налаштування: як вирішить телефон, у браузері або питати.
 */
object Links {
    fun find(text: String): List<String> {
        val out = mutableListOf<String>()
        val mt = Patterns.WEB_URL.matcher(text)
        while (mt.find()) {
            var u = mt.group()
            if (!u.startsWith("http://", true) && !u.startsWith("https://", true) && !u.startsWith("lastivka:", true)) {
                if (!u.contains('.')) continue
                u = "https://$u"
            }
            out.add(u)
        }
        Regex("lastivka://[^\\s]+").findAll(text).forEach { out.add(it.value) }
        return out.distinct()
    }

    fun isInvite(u: String): Boolean {
        if (u.startsWith("lastivka://", true)) return true
        val host = Uri.parse(BuildInfo.SERVER).host ?: return false
        val p = Uri.parse(u)
        return p.host.equals(host, true) && p.path == "/i" && !p.fragment.isNullOrEmpty()
    }

    /** Відкриває посилання з повідомлення: одне — одразу, кілька — дає вибрати. */
    fun openFrom(a: BaseActivity, text: String, from: String? = null) {
        val list = find(text)
        when (list.size) {
            0 -> return
            1 -> openChecked(a, list[0], from)
            else -> a.choose(a.getString(R.string.open_links_pick), list.map { pretty(it) }) { openChecked(a, list[it], from) }
        }
    }

    /**
     * Зб. 10, пункт 9: перед відкриттям — попередження, якщо посилання від людини, якої немає в друзях,
     * або адреса схожа на нашу, але чужа. Справжню адресу диктор читає знак за знаком.
     */
    fun openChecked(a: BaseActivity, u: String, from: String?) {
        val host = Uri.parse(u).host?.lowercase() ?: ""
        val lookalike = looksLikeOurs(host)
        val stranger = from != null && a.m.store.contact(from)?.state != "friend"
        if (!lookalike && !stranger) { open(a, u); return }
        val reason = if (lookalike) a.getString(R.string.link_lookalike) else a.getString(R.string.link_stranger)
        android.app.AlertDialog.Builder(a).setTitle(R.string.link_warn_title)
            .setMessage(reason + "\n\n" + a.getString(R.string.link_real_address, spelled(host.ifEmpty { u })))
            .setPositiveButton(R.string.link_open_anyway) { _, _ -> open(a, u) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Адреса схожа на адресу Ластівки, але не вона (підміна літер, зайві знаки, інше закінчення). */
    fun looksLikeOurs(host: String): Boolean {
        val ours = Uri.parse(BuildInfo.SERVER).host?.lowercase() ?: return false
        if (host.isEmpty() || host == ours || host.endsWith(".$ours")) return false
        fun norm(s: String) = s.replace("0", "o").replace("1", "l").replace("3", "e").replace("rn", "m").replace("vv", "w").replace("-", "").replace("_", "")
        val h = norm(host); val o = norm(ours)
        if (h == o) return true
        if (h.contains("lastivka") || h.contains("lastivca") || h.contains("lastlvka") || h.contains("lastiwka")) return true
        return distance(h, o) <= 2
    }

    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        return d[a.length][b.length]
    }

    fun pretty(u: String): String = u.removePrefix("https://").removePrefix("http://").removeSuffix("/")

    fun readFull(a: BaseActivity, text: String) {
        val list = find(text)
        if (list.isEmpty()) return
        a.info(a.getString(R.string.read_full_address), list.joinToString("\n\n") { spelled(it) })
    }

    /** Повна адреса з назвами знаків, щоб диктор прочитав кожну крапку й похилу риску. */
    private fun spelled(u: String): String = u + "\n" + u.map {
        when (it) { '.' -> " крапка "; '/' -> " похила риска "; ':' -> " двокрапка "; '-' -> " дефіс "; '_' -> " підкреслення "; '?' -> " знак питання "; '=' -> " дорівнює "; '&' -> " і "; '#' -> " решітка "; else -> it.toString() }
    }.joinToString("").replace(Regex(" +"), " ").trim()

    fun open(a: BaseActivity, u: String) {
        if (isInvite(u)) {
            a.toast(a.getString(R.string.link_is_invite))
            a.startActivity(Intent(a, MainActivity::class.java).setData(Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return
        }
        when (a.m.setting("link_open", "system")) {
            "browser" -> browser(a, u)
            "ask" -> a.choose(a.getString(R.string.link_how, pretty(u)), listOf(a.getString(R.string.link_in_app), a.getString(R.string.link_in_browser))) { if (it == 0) inApp(a, u) else browser(a, u) }
            else -> inApp(a, u)
        }
    }

    /** Встановлені браузери (7.1): програми, що відкривають будь-яку адресу в інтернеті. */
    fun browsers(ctx: android.content.Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/")).addCategory(Intent.CATEGORY_BROWSABLE)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(probe, android.content.pm.PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
    }

    /** «Відкривати в програмі, якщо вона є» (7.1): посилання YouTube — у YouTube тощо; інакше — у вибраному браузері. */
    private fun inApp(a: BaseActivity, u: String) {
        if (!a.m.settingBool("open_in_app", true)) { browser(a, u); return }
        val pm = a.packageManager
        val browserPkgs = browsers(a).map { it.first }.toSet()
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE), android.content.pm.PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.filter { it !in browserPkgs && it != a.packageName }
        if (apps.isNotEmpty()) system(a, u) else browser(a, u)
    }

    private fun system(a: BaseActivity, u: String) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
        catch (e: ActivityNotFoundException) { a.info(a.getString(R.string.open_link), a.getString(R.string.link_no_app)) }
    }

    private fun browser(a: BaseActivity, u: String) {
        // Вибраний браузер, якщо він ще встановлений; видалили — як вирішить телефон.
        val pkg = a.m.setting("browser_pkg", "")
        if (pkg.isNotEmpty() && browsers(a).any { it.first == pkg }) {
            try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).setPackage(pkg)); return } catch (e: Exception) { }
        }
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE)
        i.selector = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)
        try { a.startActivity(i) } catch (e: Exception) { system(a, u) } // якщо браузера не знайшли — як вирішить телефон
    }
}
