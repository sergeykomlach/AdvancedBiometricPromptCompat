package dev.skomlach.common.translate

import android.app.LocaleManager
import android.os.LocaleList
import dev.skomlach.common.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-rUS")
class LocalizationFormatTest {
    @Implements(LocaleManager::class)
    class CountingLocaleManager {
        companion object {
            var reads = 0
            var locales: LocaleList = LocaleList.forLanguageTags("en-US")
        }

        @Implementation
        fun getApplicationLocales(): LocaleList {
            reads++
            return locales
        }
    }

    @Test
    @Config(sdk = [33], shadows = [CountingLocaleManager::class])
    fun prefetchReadsTheLocalePerBatchAndHonorsTheNextLanguage() {
        val context = RuntimeEnvironment.getApplication()
        val settings = R.string.biometriccompat_global_action_settings
        assertEquals("Settings", LocalizationHelper.getLocalizedString(context, settings))
        CountingLocaleManager.reads = 0
        LocalizationHelper.prefetch(context, settings)
        val single = CountingLocaleManager.reads
        assertTrue(single > 0)
        CountingLocaleManager.reads = 0
        LocalizationHelper.prefetch(context, *Array(64) { settings })
        assertEquals(single, CountingLocaleManager.reads)

        CountingLocaleManager.locales = LocaleList.forLanguageTags("es-ES")
        LocalizationHelper.prefetch(context, settings)
        assertEquals("Ajustes", LocalizationHelper.getLocalizedString(context, settings))
        CountingLocaleManager.locales = LocaleList.forLanguageTags("en-US")
        assertEquals("Settings", LocalizationHelper.getLocalizedString(context, settings))
    }

    @Test fun webTextCannotAddWidthChangeArgumentsOrEscapeTheTranslationService() {
        val source = "Open %1\$s (%2\$d%%)"
        assertTrue(safeTranslation(source, "Відкрити %1\$s (%2\$d%%)"))
        for (invalid in listOf("%1\$s", "%1\$s %1\$d%%", "%999999999s", "%1\$s %2\$d%% %n", "%")) {
            assertTrue(!safeTranslation(source, invalid))
        }
        assertTrue(!safeTranslation("Settings", "x".repeat(4097)))
        assertTrue(translationEndpoint("https://translate.googleapis.com/translate_a/single?q=test"))
        assertTrue(translationEndpoint("https://clients5.google.com/translate_a/t"))
        for (authority in listOf("clients5.google.com.attacker.invalid", "user@clients5.google.com",
                "clients5.google.com:8443", "clients5.google.com@other.invalid")) {
            assertTrue(!translationEndpoint("https://$authority/translate_a/t"))
        }
        assertTrue(!translationEndpoint("http://clients5.google.com/translate_a/t"))
    }

    @Test fun incompleteResponseCannotDropAnInstructionWithinOneRequest() {
        val source = "Try again! Confirm lock?"
        val incomplete = JSONArray("""[["Повторіть! ","Try again! "],["","Confirm lock?"]]""")
        val primary = { _: String -> translatedSegments(incomplete) }
        assertEquals(source, translateCompleteMessage(source, primary) { null })
        assertEquals("Повторіть! Підтвердити?", translateCompleteMessage(source, primary) { "Повторіть! Підтвердити?" })
        assertNull(translatedSegments(JSONArray("""[[null,"Try again!"],["Підтвердити?","Confirm lock?"]]""")))
    }

    @Test fun translatedSegmentsKeepWhitespaceSeparatorsButRejectMissingText() {
        val segments = JSONArray("""[["Повторіть!","Try again!"],["","\n"],["Підтвердити?","Confirm lock?"]]""")
        assertEquals("Повторіть!\nПідтвердити?", translatedSegments(segments))
        assertNull(translatedSegments(JSONArray("""[["Повторіть!","Try again!"],["  ","Confirm lock?"]]""")))
    }

    @Test
    fun collidingArgumentsAreFormattedIndependently() {
        val context = RuntimeEnvironment.getApplication()
        val resource = R.string.biometriccompat_permissions_settings_message
        assertEquals("Aa".hashCode(), "BB".hashCode())

        val first = LocalizationHelper.getLocalizedString(context, resource, "Aa")
        val second = LocalizationHelper.getLocalizedString(context, resource, "BB")

        assertTrue(first.endsWith("Aa"))
        assertTrue(second.endsWith("BB"))
    }
}
