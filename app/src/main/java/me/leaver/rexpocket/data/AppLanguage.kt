package me.leaver.rexpocket.data

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * In-app display language preference matching the app's shipped resource locales
 * (`values`, `values-zh`, `values-zh-rTW`).
 */
enum class AppLanguage(val tag: String) {
    System(""),
    English("en"),
    SimplifiedChinese("zh-CN"),
    TraditionalChinese("zh-TW");

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val normalized = tag?.trim().orEmpty()
            if (normalized.isEmpty()) return System
            val locale = Locale.forLanguageTag(normalized)
            return when {
                locale.language.equals("en", ignoreCase = true) -> English
                locale.language.equals("zh", ignoreCase = true) -> {
                    val traditional = locale.script.equals("Hant", ignoreCase = true) ||
                            locale.country.equals("TW", ignoreCase = true) ||
                            locale.country.equals("HK", ignoreCase = true) ||
                            locale.country.equals("MO", ignoreCase = true)
                    if (traditional) TraditionalChinese else SimplifiedChinese
                }

                else -> System
            }
        }
    }
}

/**
 * Per-app language bridge without AppCompat:
 * - API 33+: delegates to Android's native [LocaleManager], staying in sync with System Settings.
 * - API 28–32: persists to SharedPreferences and applies via [wrap] in `attachBaseContext`.
 */
object AppLocales {
    private const val PREFS_NAME = "rexpocket"
    private const val KEY_LANGUAGE = "app_language"

    fun current(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            val tag = if (locales == null || locales.isEmpty) "" else locales[0].toLanguageTag()
            return AppLanguage.fromTag(tag)
        }
        return readSaved(context)
    }

    /**
     * Persists and applies [language]. Returns `true` on API 28–32 when the caller should call
     * `Activity.recreate()`; on API 33+, [LocaleManager] handles configuration updates itself.
     */
    fun apply(context: Context, language: AppLanguage): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return false
            if (current(context) == language) return false
            manager.applicationLocales = if (language == AppLanguage.System) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(language.tag)
            }
            return false
        }
        if (readSaved(context) == language) return false
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE, language.tag)
            .commit()
        return true
    }

    /** Wraps [base] with the saved locale on API 28–32; no-op on API 33+. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val language = readSaved(base)
        if (language == AppLanguage.System) return base
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(Locale.forLanguageTag(language.tag)))
        return base.createConfigurationContext(config)
    }

    private fun readSaved(context: Context): AppLanguage {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppLanguage.fromTag(prefs.getString(KEY_LANGUAGE, null))
    }
}
