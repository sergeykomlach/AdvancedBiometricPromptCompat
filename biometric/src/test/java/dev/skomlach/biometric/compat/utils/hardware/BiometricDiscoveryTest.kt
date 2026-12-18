package dev.skomlach.biometric.compat.utils.hardware

import android.app.Application
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.fingerprint.FingerprintManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.utils.hardware.BiometricPromptHardware.BiometricModalityDetector
import dev.skomlach.common.contextprovider.AndroidContext
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowFingerprintManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [BiometricDiscoveryTest.CountingPackageManager::class])
class BiometricDiscoveryTest {
    // Robolectric can reuse AndroidContext across tests while replacing the framework shadows.
    // Bind the current Application only for this test, even when an earlier test cached another one.
    private val reference = ReflectionHelpers.getStaticField<Any>(AndroidContext::class.java, "applicationReference")
    private val previousApplication = ReflectionHelpers.getField<Application?>(reference, "application")
    private val wasReady = ReflectionHelpers.getField<Boolean>(reference, "ready")

    @Before fun useCurrentApplication() {
        ReflectionHelpers.setField(reference, "application", RuntimeEnvironment.getApplication())
        ReflectionHelpers.setField(reference, "ready", true)
    }

    @After fun restoreApplication() {
        ReflectionHelpers.setField(reference, "application", previousApplication)
        ReflectionHelpers.setField(reference, "ready", wasReady)
    }

    @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
    class CountingPackageManager : ShadowApplicationPackageManager() {
        companion object {
            var featureReads = 0
        }

        @Implementation
        override fun getSystemAvailableFeatures(): Array<FeatureInfo> {
            featureReads++
            return super.getSystemAvailableFeatures() ?: emptyArray()
        }
    }

    @Before
    @After
    fun resetShadowState() {
        CountingPackageManager.featureReads = 0
        CountingBiometricManager.labels.clear()
        CountingBiometricManager.statuses.clear()
        CountingBiometricManager.status = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        CountingBiometricManager.denyStatus = false
        CountingStrings.buttons = 0
        CountingStrings.settings = 0
        CountingStrings.prompts = 0
        CountingStrings.fail = false
    }

    @Test
    fun availableRequestsReadDeviceFeaturesOnceAcrossModalities() {
        val initialized = ReflectionHelpers.getStaticField<AtomicBoolean>(
            BiometricPromptCompat::class.java, "isBiometricInit"
        )
        val previous = initialized.getAndSet(true)
        try {
            BiometricPromptCompat.invalidateAvailableAuthRequests()
            BiometricPromptCompat.getAvailableAuthRequests()
            assertEquals(1, CountingPackageManager.featureReads)
        } finally {
            initialized.set(previous)
            BiometricPromptCompat.invalidateAvailableAuthRequests()
        }
    }

    @Test
    fun observationsAreLocalToOneSynchronousDiscoveryEvenOnFailure() {
        val context = AndroidContext.appContext
        fun face() = BiometricModalityDetector.detect(context, BiometricType.BIOMETRIC_FACE)
        val pm = shadowOf(context.packageManager)
        pm.clearSystemAvailableFeatures()
        pm.setSystemFeature(PackageManager.FEATURE_FACE, false)
        val failure = IllegalStateException("aborted discovery")
        val thrown = assertThrows(IllegalStateException::class.java) {
            withBiometricDiscovery {
                val first = face()
                assertFalse(first.hardwarePresent)
                pm.addSystemAvailableFeature(FeatureInfo().apply { name = "vendor.hardware.face" })
                val otherThread = FutureTask { face().hardwarePresent }
                Thread(otherThread).start()
                assertTrue(otherThread.get(5, TimeUnit.SECONDS))
                withBiometricDiscovery { assertTrue(face().hardwarePresent) }
                assertSame(first, face())
                throw failure
            }
        }
        assertSame(failure, thrown)
        assertTrue(face().hardwarePresent)
        withBiometricDiscovery { assertTrue(face().hardwarePresent) }
        pm.clearSystemAvailableFeatures()
        assertFalse(face().hardwarePresent)
    }

    @Implements(BiometricManager::class)
    class CountingBiometricManager {
        companion object {
            val labels = mutableListOf<Int>()
            val statuses = mutableListOf<Int>()
            var status = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
            var denyStatus = false
        }

        @Implementation
        fun canAuthenticate(): Int = canAuthenticate(BIOMETRIC_WEAK)

        @Implementation
        fun getStrings(authenticators: Int): BiometricManager.Strings {
            labels += authenticators
            return Shadow.newInstanceOf(BiometricManager.Strings::class.java)
        }

        @Implementation
        fun canAuthenticate(authenticators: Int): Int {
            statuses += authenticators
            if (denyStatus) throw SecurityException()
            return status
        }
    }

    @Test
    @Config(sdk = [29], shadows = [CountingBiometricManager::class])
    fun unavailableFingerprintCorrectsBothMissingRouteErrorsAndRecoversOnNextRead() {
        val context = AndroidContext.appContext
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        val fingerprint = Shadow.extract<ShadowFingerprintManager>(context.getSystemService(FingerprintManager::class.java))
        fingerprint.setIsHardwareDetected(false)
        CountingBiometricManager.status = BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
        val any = BiometricAuthRequest.default()
        val fp = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val missing = AuthenticationFailureReason.NO_HARDWARE
        val empty = AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
        val unavailable = AuthenticationFailureReason.HARDWARE_UNAVAILABLE
        withBiometricDiscovery {
            assertEquals(unavailable, BiometricManagerCompat.resolveHardwareFailure(any, empty))
            for (api in BiometricApi.entries) {
                assertEquals(unavailable, BiometricManagerCompat.resolveHardwareFailure(fp.withApi(api), missing))
            }
        }
        assertEquals(listOf(BIOMETRIC_WEAK), CountingBiometricManager.statuses)

        fingerprint.setIsHardwareDetected(true)
        fingerprint.setHasEnrolledFingerprints(false)
        // An aggregate error may refer to a different sensor.
        assertEquals(empty, BiometricManagerCompat.resolveHardwareFailure(fp, empty))
        CountingBiometricManager.status = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        assertEquals(empty, BiometricManagerCompat.resolveHardwareFailure(any, empty))
    }

    @Test
    @Config(sdk = [29], shadows = [CountingBiometricManager::class])
    fun ambiguousFingerprintSignalsDoNotOverrideTheReportedFailure() {
        val context = AndroidContext.appContext
        val pm = shadowOf(context.packageManager)
        val request = BiometricAuthRequest.default()
        val missing = AuthenticationFailureReason.NO_HARDWARE
        val empty = AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
        pm.setSystemFeature(PackageManager.FEATURE_FINGERPRINT, false)
        CountingBiometricManager.status = BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
        assertEquals(missing, BiometricManagerCompat.resolveHardwareFailure(request, missing))
        pm.setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        Shadow.extract<ShadowFingerprintManager>(context.getSystemService(FingerprintManager::class.java))
            .setIsHardwareDetected(false)
        val unrelatedRequests = listOf(
            request.withProvider(BiometricProviderType.SOFTWARE),
            request.withType(BiometricType.BIOMETRIC_FACE),
            request.withType(BiometricType.BIOMETRIC_VOICE)
        )
        for (unrelated in unrelatedRequests) {
            assertEquals(empty, BiometricManagerCompat.resolveHardwareFailure(unrelated, empty))
        }
        for (reason in listOf(AuthenticationFailureReason.LOCKED_OUT, AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR)) {
            assertEquals(reason, BiometricManagerCompat.resolveHardwareFailure(request, reason))
        }
        assertTrue(CountingBiometricManager.statuses.isEmpty())
        val otherStatuses = listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_SUCCESS,
            1001
        )
        for (code in otherStatuses) {
            CountingBiometricManager.status = code
            assertEquals(empty, BiometricManagerCompat.resolveHardwareFailure(request, empty))
        }
        CountingBiometricManager.denyStatus = true
        assertEquals(missing, BiometricManagerCompat.resolveHardwareFailure(request, missing))
    }

    @Implements(BiometricManager.Strings::class)
    class CountingStrings {
        companion object {
            var buttons = 0
            var settings = 0
            var prompts = 0
            var fail = false
        }

        @Implementation
        fun getButtonLabel(): CharSequence? {
            buttons++
            if (fail) throw SecurityException()
            return null
        }

        @Implementation
        fun getSettingName(): CharSequence? {
            settings++
            return null
        }

        @Implementation
        fun getPromptMessage(): CharSequence? {
            prompts++
            return null
        }
    }

    @Test
    @Config(sdk = [33], shadows = [CountingBiometricManager::class, CountingStrings::class])
    fun statusOnlyDiscoverySkipsLabelsAndReadsEachStrengthOnce() {
        withBiometricDiscovery {
            val hardware = BiometricPromptHardware(BiometricAuthRequest.default())
            assertFalse(hardware.getAuthState().enrolled)
            assertFalse(hardware.getAuthState().enrolled)
        }
        assertEquals(listOf(BIOMETRIC_WEAK, BIOMETRIC_STRONG), CountingBiometricManager.statuses)
        assertTrue(CountingBiometricManager.labels.isEmpty())
    }

    @Test
    @Config(sdk = [33], shadows = [CountingBiometricManager::class, CountingStrings::class])
    fun labelsAndStatusAreReadOncePerStrengthIncludingNullAndFailure() {
        val context = AndroidContext.appContext
        val expected = listOf(BIOMETRIC_WEAK, BIOMETRIC_STRONG)
        fun detect(type: BiometricType) = BiometricModalityDetector.detect(context, type)
        withBiometricDiscovery {
            assertFalse(detect(BiometricType.BIOMETRIC_FACE).enrolledLikely)
            assertFalse(detect(BiometricType.BIOMETRIC_IRIS).enrolledLikely)
            detect(BiometricType.BIOMETRIC_FINGERPRINT)
            BiometricPromptHardware(BiometricAuthRequest.default()).getAuthState()
        }
        assertEquals(expected, CountingBiometricManager.labels)
        assertEquals(expected, CountingBiometricManager.statuses)
        assertEquals(2, CountingStrings.buttons)
        assertEquals(2, CountingStrings.settings)
        assertEquals(2, CountingStrings.prompts)

        CountingStrings.fail = true
        withBiometricDiscovery {
            val face = detect(BiometricType.BIOMETRIC_FACE)
            assertFalse(face.enrolledLikely)
            assertEquals(PlatformFaceSupport.UNKNOWN, face.faceSupport)
            assertSame(face, detect(BiometricType.BIOMETRIC_FACE))
        }
        assertEquals(3, CountingStrings.buttons)
        // Missing WEAK settings require the independent STRONG label and WEAK hardware status.
        assertEquals(expected + expected, CountingBiometricManager.labels)
        assertEquals(4, CountingStrings.settings)
        assertEquals(2, CountingStrings.prompts)
        assertEquals(expected + BIOMETRIC_WEAK, CountingBiometricManager.statuses)
    }
}
