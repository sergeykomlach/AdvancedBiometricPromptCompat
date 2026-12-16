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
