package dev.skomlach.common.translate

import dev.skomlach.common.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-rUS")
class LocalizationFormatTest {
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
