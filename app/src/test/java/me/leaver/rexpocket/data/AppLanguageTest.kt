package me.leaver.rexpocket.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {
    @Test fun resolvesStandardAndSystemLocaleTags() {
        assertEquals(AppLanguage.System, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.System, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.System, AppLanguage.fromTag("   "))
        assertEquals(AppLanguage.System, AppLanguage.fromTag("ja-JP"))

        assertEquals(AppLanguage.English, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.English, AppLanguage.fromTag("en-US"))

        assertEquals(AppLanguage.SimplifiedChinese, AppLanguage.fromTag("zh"))
        assertEquals(AppLanguage.SimplifiedChinese, AppLanguage.fromTag("zh-CN"))
        assertEquals(AppLanguage.SimplifiedChinese, AppLanguage.fromTag("zh-Hans-CN"))

        assertEquals(AppLanguage.TraditionalChinese, AppLanguage.fromTag("zh-TW"))
        assertEquals(AppLanguage.TraditionalChinese, AppLanguage.fromTag("zh-Hant"))
        assertEquals(AppLanguage.TraditionalChinese, AppLanguage.fromTag("zh-Hant-TW"))
        assertEquals(AppLanguage.TraditionalChinese, AppLanguage.fromTag("zh-HK"))
    }

    @Test fun roundTripsEveryShippedLanguageTag() {
        for (language in AppLanguage.entries) {
            assertEquals(language, AppLanguage.fromTag(language.tag))
        }
    }
}
