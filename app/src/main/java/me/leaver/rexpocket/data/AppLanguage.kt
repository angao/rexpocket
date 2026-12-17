package me.leaver.rexpocket.data

import android.app.LocaleManager
import android.content.Context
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

/** Per-app language bridge delegating directly to Android's native [LocaleManager]. */
object AppLocales {
    fun current(context: Context): AppLanguage {
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
        val tag = if (locales == null || locales.isEmpty) "" else locales[0].toLanguageTag()
        return AppLanguage.fromTag(tag)
    }

    /** Persists and applies [language]; [LocaleManager] handles configuration updates itself. */
    fun apply(context: Context, language: AppLanguage) {
        val manager = context.getSystemService(LocaleManager::class.java) ?: return
        if (current(context) == language) return
        manager.applicationLocales = if (language == AppLanguage.System) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(language.tag)
        }
    }
}
