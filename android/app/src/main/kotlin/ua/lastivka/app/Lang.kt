package ua.lastivka.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Зб. 11, пункт 6: мова програми. Від початку — українська (як було), можна вибрати English або «Як у телефоні».
 * Вибір лежить окремо від акаунтів, бо потрібен ще до входу.
 */
object Lang {
    const val UK = "uk"; const val RU = "ru"; const val EN = "en"; const val SYSTEM = "system"

    fun code(ctx: Context): String = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("lang", UK) ?: UK

    fun set(ctx: Context, c: String) {
        ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("lang", c).apply()
        applyToApp(ctx, c)
    }

    /** Написи, які бере сама програма (сповіщення, служби), — вибраною мовою. */
    fun applyToApp(ctx: Context, c: String = code(ctx)) {
        try {
            val l = localeFor(c).language
            ua.lastivka.core.Words.lang = if (l == RU || l == EN) l else UK
            val app = ctx.applicationContext
            val cfg = Configuration(app.resources.configuration)
            cfg.setLocale(localeFor(c))
            @Suppress("DEPRECATION") app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
        } catch (e: Exception) { }
    }

    private fun localeFor(c: String): Locale = when (c) {
        SYSTEM -> android.content.res.Resources.getSystem().configuration.locales[0]
        else -> Locale(c)
    }

    /** Лише мова, решта налаштувань телефона (шрифт, тема) не зачіпається. null — «Як у телефоні». */
    fun override(base: Context): Configuration? {
        val c = code(base)
        if (c == SYSTEM) return null
        return Configuration().apply { setLocale(Locale(c)) }
    }

    fun wrap(base: Context): Context {
        val c = code(base)
        if (c == SYSTEM) return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale(c))
        return base.createConfigurationContext(cfg)
    }
}
