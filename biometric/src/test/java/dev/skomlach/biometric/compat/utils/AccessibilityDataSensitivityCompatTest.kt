package dev.skomlach.biometric.compat.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AccessibilityDataSensitivityCompatTest {

    @Test
    fun missingPlatformMethodIsTreatedAsUnsupported() {
        val result = invokeAccessibilityDataSensitiveApiOrNull {
            throw NoSuchMethodError("View.isAccessibilityDataSensitive")
        }

        assertNull(result)
    }

    @Test
    @Config(sdk = [29])
    fun unsupportedPlatformDoesNotInvokeAccessibilityDataSensitiveApi() {
        var invoked = false

        val result = invokeAccessibilityDataSensitiveApiOrNull {
            invoked = true
            42
        }

        assertNull(result)
        assertFalse(invoked)
    }

    @Test
    fun availablePlatformInvokesAccessibilityDataSensitiveApi() {
        val result = invokeAccessibilityDataSensitiveApiOrNull { 42 }

        assertEquals(42, result)
    }
}
