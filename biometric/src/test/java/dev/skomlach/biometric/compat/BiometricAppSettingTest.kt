package dev.skomlach.biometric.compat

import android.app.Application
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboCursor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class BiometricAppSettingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val context = object : ContextWrapper(app) {
        var reads = 0
        var permissionChecks = 0
        var privileged = false
        var denied = false

        override fun checkSelfPermission(permission: String): Int {
            assertEquals("android.permission.USE_BIOMETRIC_INTERNAL", permission)
            permissionChecks++
            return if (privileged) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }

        override fun getContentResolver(): ContentResolver {
            reads++
            if (denied) throw SecurityException("Restricted by vendor")
            return super.getContentResolver()
        }
    }

    @Test
    fun restrictedSettingIsNeverProbedByAnOrdinaryAppOnAndroid17() {
        val setting = BiometricAppSetting(37)
        assertNull(setting.enabled(context, 0))
        assertNull(setting.enabled(context, 4_999))
        assertEquals(1, context.permissionChecks)
        assertNull(setting.enabled(context, 5_000))
        assertEquals(2, context.permissionChecks)
        assertEquals(0, context.reads)
    }

    @Test
    fun readableOptOutStillAppliesToAPrivilegedCaller() {
        context.privileged = true
        Settings.Secure.putInt(app.contentResolver, "biometric_app_enabled", 0)
        assertEquals(false, BiometricAppSetting(37).enabled(context))
        assertEquals(1, context.reads)
    }

    @Test
    fun legacySettingIsReadAtBootAndRefreshedAfterFiveSeconds() {
        val setting = BiometricAppSetting(36)
        Settings.Secure.putInt(app.contentResolver, "biometric_app_enabled", 1)
        assertEquals(true, setting.enabled(context, 0))
        Settings.Secure.putInt(app.contentResolver, "biometric_app_enabled", 0)
        assertEquals(true, setting.enabled(context, 4_999))
        assertEquals(false, setting.enabled(context, 5_000))
        assertEquals(0, context.permissionChecks)
        assertEquals(2, context.reads)
    }

    @Test
    fun vendorDenialIsUnknownAndCanRecoverToExplicitOptOut() {
        val setting = BiometricAppSetting(34)
        context.denied = true
        assertNull(setting.enabled(context, 0))
        assertNull(setting.enabled(context, 1))
        assertEquals(1, context.reads)
        context.denied = false
        Settings.Secure.putInt(app.contentResolver, "biometric_app_enabled", 0)
        assertEquals(false, setting.enabled(context, 5_000))
    }

    @Test
    fun missingOrUnrecognizedSettingDoesNotAssertAvailability() {
        Settings.Secure.putString(app.contentResolver, "biometric_app_enabled", null)
        assertNull(BiometricAppSetting(34).enabled(context))
        Settings.Secure.putInt(app.contentResolver, "biometric_app_enabled", 42)
        assertNull(BiometricAppSetting(34).enabled(context))
    }

    @Test
    fun legacyOemOptOutStillBlocksWhenTheStandardKeyIsMissing() {
        Settings.Secure.putString(app.contentResolver, "biometric_app_enabled", null)
        val cursor = RoboCursor().apply {
            setColumnNames(listOf(Settings.Secure.NAME, Settings.Secure.VALUE))
            setResults(arrayOf(arrayOf("biometric_vendor_enabled", "0")))
        }
        shadowOf(app.contentResolver).setCursor(Settings.Secure.CONTENT_URI, cursor)
        assertEquals(false, BiometricAppSetting(34).enabled(context))
    }
}
