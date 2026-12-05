package com.frankdev.xxxcorevpn
import android.content.Context
import android.content.res.Configuration
import java.util.Locale
object AppLanguage {
    private const val PREFS = "xxx_core_language"
    private const val KEY = "language_code"
    val codes = listOf("fr", "en", "es", "pt", "de", "ar", "")
    fun currentCode(context: Context) = context.getSharedPreferences(PREFS, 0).getString(KEY, "fr") ?: "fr"
    fun setLanguage(context: Context, code: String) {
        require(code in codes)
        context.getSharedPreferences(PREFS, 0).edit().putString(KEY, code).apply()
    }
    fun wrap(base: Context): Context {
        val code = currentCode(base)
        val locale = if (code.isBlank()) Locale.getDefault() else Locale.forLanguageTag(code)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}