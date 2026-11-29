package io.github.haroonjadoon.firmscope

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/** Manages system-detected initial language and optional explicit in-app language selection. */
object PulseLocale {
    const val PREF_KEY = "language"
    const val MODE_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_ZH = "zh"
    const val LANG_KO = "ko"

    fun savedMode(context: Context): String {
        val prefs = runCatching { context.getSharedPreferences("firmscope", Context.MODE_PRIVATE) }.getOrNull()
        return when (val value = prefs?.getString(PREF_KEY, MODE_SYSTEM)) {
            LANG_EN, LANG_ZH, LANG_KO, MODE_SYSTEM -> value
            else -> MODE_SYSTEM
        }
    }

    /** Picks the highest-priority supported language from the device's system locale list, falling back to English. */
    fun detectSystemLanguage(context: Context): String {
        val locales = context.resources.configuration.locales
        for (i in 0 until locales.size()) {
            when (locales[i].language.lowercase(Locale.ROOT)) {
                LANG_ZH -> return LANG_ZH
                LANG_KO -> return LANG_KO
                LANG_EN -> return LANG_EN
            }
        }
        return when (Locale.getDefault().language.lowercase(Locale.ROOT)) {
            LANG_ZH -> LANG_ZH
            LANG_KO -> LANG_KO
            else -> LANG_EN
        }
    }

    fun localeFor(lang: String): Locale = when (lang) {
        LANG_ZH -> Locale.SIMPLIFIED_CHINESE
        LANG_KO -> Locale.KOREA
        else -> Locale.US
    }

    fun wrap(base: Context): Context {
        val mode = savedMode(base)
        val targetLang = if (mode == MODE_SYSTEM) detectSystemLanguage(base) else mode
        val currentLocales = base.resources.configuration.locales
        val primaryLang = if (currentLocales.size() > 0) currentLocales[0].language.lowercase(Locale.ROOT) else ""
        if (mode == MODE_SYSTEM && primaryLang == targetLang) return base
        val locale = localeFor(targetLang)
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }

    fun activeLocale(context: Context): Locale {
        val locales = context.resources.configuration.locales
        return if (locales.size() > 0) locales[0] else Locale.US
    }

    fun nativeLabel(lang: String): String = when (lang) {
        LANG_ZH -> "简体中文"
        LANG_KO -> "한국어"
        else -> "English"
    }
}
