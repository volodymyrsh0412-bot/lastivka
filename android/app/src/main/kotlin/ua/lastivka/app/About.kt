package ua.lastivka.app

import android.content.Intent
import android.os.Bundle

/**
 * «Про програму»: назва, номер збірки, автор і авторське право, кнопка «Ліцензії бібліотек».
 * Рядки автора й авторського права лежать окремими ресурсами app_author і app_copyright.
 */
class AboutActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen(getString(R.string.about)) {
            addView(ui.title(getString(R.string.app_name), 28))
            addView(ui.text(getString(R.string.about_build, BuildInfo.BUILD), 18))
            addView(ui.text(getString(R.string.about_author_line, getString(R.string.app_author)), 18))
            addView(ui.text(getString(R.string.app_copyright), 18))
            addView(ui.space(12))
            addView(ui.text(getString(R.string.about_short), 16, p.text2))
            addView(ui.space(12))
            // Зб. 10, пункт 7: пояснення про дзвінки.
            addView(ui.text(getString(R.string.call_explain_title), 20).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
            addView(ui.text(getString(R.string.call_explain), 16))
            addView(ui.space(12))
            addView(ui.button(getString(R.string.licenses_button)) { startActivity(Intent(this@AboutActivity, LicensesActivity::class.java)) })
        }
    }
}

/** Чужі бібліотеки і тексти їхніх ліцензій. Заборона копіювати код Ластівки на них не поширюється. */
class LicensesActivity : BaseActivity() {
    private data class Lib(val name: String, val license: String, val text: Int)

    private val libs = listOf(
        Lib("vodozemac (Matrix), шифрування", "Apache License 2.0", R.raw.license_apache2),
        Lib("WebRTC (io.github.webrtc-sdk), дзвінки", "BSD 3-Clause", R.raw.license_bsd3_webrtc),
        Lib("OkHttp, Okio (Square), мережа", "Apache License 2.0", R.raw.license_apache2),
        Lib("Kotlin standard library (JetBrains)", "Apache License 2.0", R.raw.license_apache2),
        Lib("Material Symbols (Google), значки кнопок", "Apache License 2.0", R.raw.license_apache2),
        Lib("coat-of-arms (Islomjon Ergashev), обрис тризуба", "MIT", R.raw.license_mit_coat),
        Lib("Unicode CLDR і emoji-test.txt (Unicode, Inc.), назви й розділи емодзі", "Unicode License V3", R.raw.license_unicode),
        Lib("Бібліотеки Rust у шифруванні (список із ліцензіями)", "MIT, Apache 2.0, BSD, Unlicense", R.raw.licenses_rust),
        Lib("Текст ліцензії MIT (для бібліотек Rust)", "MIT", R.raw.license_mit),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen(getString(R.string.licenses_button)) {
            addView(ui.text(getString(R.string.licenses_note), 16, p.text2))
            for (l in libs) addView(ui.row(l.name, l.license) {
                val text = resources.openRawResource(l.text).use { it.readBytes().toString(Charsets.UTF_8) }
                info(l.name, text)
            })
        }
    }
}
