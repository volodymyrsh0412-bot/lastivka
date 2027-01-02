package ua.lastivka.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Зб. 11, пункт 6: мова програми. Від початку — українська (як було), можна вибрати English або «Як у телефоні».
 * Вибір лежить окремо від акаунтів, бо потрібен ще до входу.
 */
object Lang {
    const val UK = "uk"; const val RU = "ru"; const val EN = "en"; const val PL = "pl"; const val DE = "de"; const val SYSTEM = "system"
    // 13: ще дев'ять мов.
    const val BE = "be"; const val LT = "lt"; const val LV = "lv"; const val ET = "et"; const val CS = "cs"
    const val SK = "sk"; const val SL = "sl"; const val HR = "hr"; const val MK = "mk"

    /**
     * 13: мови у виборі, по порядку: ті, що вже були, далі нові. «Як у телефоні» додає сам список (останнім).
     * Нова мова стоїть тут, лише коли її переклад готовий повністю (tools/strings_КОД.py пройшов tools/check_strings.py).
     */
    val CHOICES: List<Pair<String, Int>> = listOf(
        UK to R.string.lang_uk, RU to R.string.lang_ru, EN to R.string.lang_en, PL to R.string.lang_pl, DE to R.string.lang_de,
        BE to R.string.lang_be, LT to R.string.lang_lt, LV to R.string.lang_lv, ET to R.string.lang_et,
        CS to R.string.lang_cs, SK to R.string.lang_sk, SL to R.string.lang_sl,
        HR to R.string.lang_hr, MK to R.string.lang_mk,
    )

    fun code(ctx: Context): String = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("lang", UK) ?: UK

    fun set(ctx: Context, c: String) {
        ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("lang", c).apply()
        applyToApp(ctx, c)
        try { (ctx.applicationContext as LastivkaApp).languageChanged() } catch (e: Exception) { }
    }

    /** Написи, які бере сама програма (сповіщення, служби), — вибраною мовою. */
    fun applyToApp(ctx: Context, c: String = code(ctx)) {
        try {
            val loc = localeFor(c)
            val l = loc.language
            // 13: дати й час (DateUtils, getRelativeTimeSpanString, розмір файлів) беруть мову за замовчуванням Java,
            // а не мову програми. Без цього при телефоні українською і програмі, скажімо, чеською дати були б українські.
            Locale.setDefault(loc)
            // 11.6: ядро знає мову, якщо для неї є таблиця (words/Words<Код>.kt); інакше — українська, як і самі написи.
            ua.lastivka.core.Words.lang = if (ua.lastivka.core.Words.has(l)) l else UK
            val app = ctx.applicationContext
            val cfg = Configuration(app.resources.configuration)
            cfg.setLocale(localeFor(c))
            @Suppress("DEPRECATION") app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
        } catch (e: Exception) { }
    }

    /** 11.6: мова, якою показувати дати (місяці) — вибрана мова програми, а не завжди українська. */
    fun locale(ctx: Context): Locale = localeFor(code(ctx))

    /** Дата за зразком мови: «1 січня», «1. Januar», «1 stycznia». skeleton — як у DateFormat.getBestDateTimePattern. */
    fun date(ctx: Context, skeleton: String, ts: Long): String {
        val loc = locale(ctx)
        return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(loc, skeleton), loc).format(java.util.Date(ts))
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
