package dev.skomlach.biometric.compat.engine

import androidx.biometric.BiometricManager
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.preferExternalFingerprintForAnyAuthentication
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModuleState
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.utils.hardware.SystemFaceEnrollment
import dev.skomlach.biometric.compat.utils.hardware.PlatformFaceSupport
import dev.skomlach.biometric.compat.utils.hardware.resolvePlatformFaceEnrollment
import dev.skomlach.biometric.compat.utils.hardware.resolvePlatformFaceSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyModuleSelectionTest {

    @Test
    fun `unenrolled above-system module yields to enrolled hardware during authentication`() {
        val zkModule = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1)
        val systemModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 2)

        val selected = selectPreferredBiometricModule(
            listOf(
                zkModule to moduleState(enrolled = false),
                systemModule to moduleState(enrolled = true)
            ),
            enroll = false
        )

        assertSame(systemModule, selected)
    }

    @Test
    fun `enrolled above-system module retains priority`() {
        val zkModule = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1)
        val systemModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 2)
        assertSame(zkModule, selectPreferredBiometricModule(
            listOf(zkModule to moduleState(true), systemModule to moduleState(true)), enroll = false
        ))
    }

    @Test
    fun `only a selected above-system software route can replace the system fingerprint`() {
        val route = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FINGERPRINT,
            provider = BiometricProviderType.SOFTWARE,
            usesBiometricPromptHardware = false,
            permissions = emptyList(),
            module = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1)
        )
        assertTrue(route.hasAboveSystemSoftwarePriority)
        assertFalse(route.copy(provider = BiometricProviderType.HARDWARE).hasAboveSystemSoftwarePriority)
        assertFalse(route.copy(module = null).hasAboveSystemSoftwarePriority)
        assertFalse(route.copy(
            module = FakeModule(priority = BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE, tag = 3)
        ).hasAboveSystemSoftwarePriority)
    }

    @Test
    fun `external fingerprint preempts system face only when both can satisfy an any request`() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val face = BiometricType.BIOMETRIC_FACE
        val external = SelectedBiometricRoute(fingerprint, BiometricProviderType.SOFTWARE, false, emptyList(),
            module = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1))
        val systemFace = SelectedBiometricRoute(face, BiometricProviderType.HARDWARE, true, emptyList())
        val eligible = setOf(fingerprint, face)
        val routes = mapOf(fingerprint to external, face to systemFace)
        assertEquals(setOf(fingerprint), preferExternalFingerprintForAnyAuthentication(
            eligible, BiometricConfirmation.ANY, null, routes::get
        ))
        assertEquals(eligible, preferExternalFingerprintForAnyAuthentication(
            eligible, BiometricConfirmation.ALL, null, routes::get
        ))
        assertEquals(eligible, preferExternalFingerprintForAnyAuthentication(
            eligible, BiometricConfirmation.ANY, setOf(face), routes::get
        ))
        assertEquals(eligible, preferExternalFingerprintForAnyAuthentication(
            eligible, BiometricConfirmation.ANY, null,
            mapOf(fingerprint to external, face to systemFace.copy(usesBiometricPromptHardware = false))::get
        ))
        assertEquals(eligible, preferExternalFingerprintForAnyAuthentication(
            eligible, BiometricConfirmation.ANY, null, mapOf(face to systemFace)::get
        ))
    }

    @Test
    fun externalFingerprintOnlyPreemptsRoutesThatUseTheSystemPrompt() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val iris = BiometricType.BIOMETRIC_IRIS
        val voice = BiometricType.BIOMETRIC_VOICE
        val external = SelectedBiometricRoute(fingerprint, BiometricProviderType.SOFTWARE, false, emptyList(),
            module = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1))
        val systemIris = SelectedBiometricRoute(iris, BiometricProviderType.HARDWARE, true, emptyList())
        val legacyVoice = SelectedBiometricRoute(voice, BiometricProviderType.SOFTWARE, false, emptyList())
        val types = setOf(fingerprint, iris, voice)
        val routes = mapOf(fingerprint to external, iris to systemIris, voice to legacyVoice)

        assertEquals(setOf(fingerprint, voice), preferExternalFingerprintForAnyAuthentication(
            types, BiometricConfirmation.ANY, null, routes::get
        ))
        assertEquals(setOf(iris, voice), preferExternalFingerprintForAnyAuthentication(
            types - fingerprint, BiometricConfirmation.ANY, null, routes::get
        ))
        assertEquals(types, preferExternalFingerprintForAnyAuthentication(
            types, BiometricConfirmation.ALL, null, routes::get
        ))
    }

    @Test
    fun `auth falls back to enrolled system module when no above-system module exists`() {
        val systemModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 2)
        val fallbackModule = FakeModule(priority = BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE, tag = 3)

        val selected = selectPreferredBiometricModule(
            listOf(
                systemModule to moduleState(enrolled = true),
                fallbackModule to moduleState(enrolled = false)
            ),
            enroll = false
        )

        assertSame(systemModule, selected)
    }

    @Test
    fun `hardware setup uses the enrolled OEM module just like authentication`() {
        val platformModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 201)
        val miuiModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 207)
        val continuation = dev.skomlach.biometric.compat.resolveBiometricSetupContinuation(false, false, false)
        val selected = selectPreferredBiometricModule(
            listOf(platformModule to moduleState(false), miuiModule to moduleState(true)),
            enroll = continuation == dev.skomlach.biometric.compat.BiometricSetupContinuation.ENROLL_SOFTWARE
        )
        assertSame(miuiModule, selected)
    }

    @Test
    fun `combined face fallback is suppressed when system face is enrolled`() {
        assertTrue(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { SystemFaceEnrollment.ENROLLED })
    }

    @Test
    fun `combined face can use software fallback without a system face enrollment`() {
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { SystemFaceEnrollment.NOT_ENROLLED })
    }

    @Test
    fun `missing face-only label leaves combined face fallback withheld when enrollment is unknown`() {
        val unknown = resolvePlatformFaceEnrollment(
            hasFaceSensorSignal = true, faceAuthenticationAdvertised = false
        )
        assertSame(SystemFaceEnrollment.UNKNOWN, unknown)
        assertTrue(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { unknown })
        assertSame(SystemFaceEnrollment.NOT_ENROLLED, resolvePlatformFaceEnrollment(
            hasFaceSensorSignal = false, faceAuthenticationAdvertised = false
        ))
    }

    @Test
    fun `fingerprint-only app setting permits FaceTF even with a device face sensor`() {
        val support = resolvePlatformFaceSupport("Use fingerprint", "Use face", "Use fingerprint", "Use biometrics", true)
        assertSame(PlatformFaceSupport.UNSUPPORTED, support)
        val platform = resolvePlatformFaceEnrollment(true, false, support)
        assertSame(SystemFaceEnrollment.UNAVAILABLE_TO_APPS, platform)
        val noOemFace = resolveSystemFaceEnrollment(platform, hasLegacyHardware = false) { false }
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { noOemFace })
        assertSame(SystemFaceEnrollment.UNKNOWN, resolveSystemFaceEnrollment(platform, hasLegacyHardware = true) { false })
    }

    @Test
    fun `face remains system-owned without an enrollment-specific button label`() {
        val face = resolvePlatformFaceSupport("Use face", "Use face", "Use fingerprint", "Use biometrics", false)
        val faceAndFingerprint = resolvePlatformFaceSupport(
            "Use biometrics", "Use face", "Use fingerprint", "Use biometrics", true
        )
        for (support in listOf(face, faceAndFingerprint)) {
            assertSame(PlatformFaceSupport.SUPPORTED, support)
            val enrollment = resolvePlatformFaceEnrollment(false, false, support)
            assertSame(SystemFaceEnrollment.UNKNOWN, enrollment)
            assertTrue(shouldSuppressSoftwareFaceFallback(
                BiometricType.BIOMETRIC_FACE,
                BiometricProviderType.COMBINED,
                BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
            ) { enrollment })
        }
    }

    @Test
    fun `missing or ambiguous framework labels do not establish app face support`() {
        for (settingName in listOf(null, "Use biometrics", "Unlock the phone")) {
            assertSame(PlatformFaceSupport.UNKNOWN, resolvePlatformFaceSupport(
                settingName, "Use face", "Use fingerprint", "Use biometrics", false
            ))
        }
        assertSame(PlatformFaceSupport.UNKNOWN, resolvePlatformFaceSupport(
            "Use biometrics", "Use face", "Use biometrics", "Use biometrics", true
        ))
    }

    @Test
    fun `strong Face disambiguates a mixed weak label while weak Face is sufficient on its own`() {
        assertSame(PlatformFaceSupport.SUPPORTED, resolvePlatformFaceSupport(
            "Use biometrics", "Use face", "Use fingerprint", "Use biometrics", false,
            strongSettingName = { "Use face" }
        ))
        assertSame(PlatformFaceSupport.SUPPORTED, resolvePlatformFaceSupport(
            "Use face", "Use face", "Use fingerprint", "Use biometrics", false,
            strongSettingName = { error("Weak Face already establishes app capability") }
        ))
        assertSame(PlatformFaceSupport.UNKNOWN, resolvePlatformFaceSupport(
            "Use biometrics", "Use face", "Use fingerprint", "Use biometrics", false,
            strongSettingName = { "Use fingerprint" }
        ))
    }

    @Test
    fun `a device with no hardware at the weak threshold can fall back even without fingerprint`() {
        val support = resolvePlatformFaceSupport(
            null, "Use face", "Use fingerprint", "Use biometrics", false,
            weakAuthStatus = { BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE }
        )
        assertSame(PlatformFaceSupport.UNSUPPORTED, support)
        val platform = resolvePlatformFaceEnrollment(true, false, support)
        assertTrue(resolveSystemFaceEnrollment(platform, hasLegacyHardware = false) { false }.allowsSoftwareFallback)

        for (status in listOf(
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED
        )) {
            val uncertain = resolvePlatformFaceSupport(
                null, "Use face", "Use fingerprint", "Use biometrics", false,
                weakAuthStatus = { status }
            )
            assertSame(PlatformFaceSupport.UNKNOWN, uncertain)
            assertFalse(resolvePlatformFaceEnrollment(true, false, uncertain).allowsSoftwareFallback)
        }
    }

    @Test
    fun `explicit software face does not depend on system enrollment`() {
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.SOFTWARE,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { error("Explicit software must never query system face") })
    }

    @Test
    fun `Samsung OEM face capability without an accessible manager keeps fallback suppressed`() {
        val enrollment = resolveSystemFaceEnrollment(SystemFaceEnrollment.NOT_ENROLLED, hasLegacyHardware = false) {
            it == "com.samsung.android.bio.face"
        }

        assertSame(SystemFaceEnrollment.UNKNOWN, enrollment)
        assertTrue(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { enrollment })
    }

    @Test
    fun `failed system feature lookup leaves face enrollment unknown`() {
        assertSame(SystemFaceEnrollment.UNKNOWN, resolveSystemFaceEnrollment(
            SystemFaceEnrollment.NOT_ENROLLED, hasLegacyHardware = false
        ) { throw SecurityException("Feature lookup unavailable") })
    }

    @Test
    fun `devices without system face evidence retain combined fallback`() {
        val enrollment = resolveSystemFaceEnrollment(SystemFaceEnrollment.NOT_ENROLLED, hasLegacyHardware = false) {
            it == "com.sec.android.smartface.smart_stay"
        }

        assertSame(SystemFaceEnrollment.NOT_ENROLLED, enrollment)
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { enrollment })
    }

    @Test
    fun `above-system priority and other modalities retain their own selection rules`() {
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE
        ) { error("Above-system providers do not need a fallback check") })
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FINGERPRINT,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { error("Fingerprint selection must never query system face") })
    }

    private fun moduleState(enrolled: Boolean): BiometricModuleState {
        return BiometricModuleState(
            managerAccessible = true,
            hardwarePresent = true,
            enrolled = enrolled,
            lockedOut = false,
            permanentlyLocked = false
        )
    }

    private class FakeModule(
        override val priority: Int,
        private val tag: Int
    ) : BiometricModule {
        override val isManagerAccessible: Boolean = true
        override val isHardwarePresent: Boolean = true
        override val isLockOut: Boolean = false
        override val isUserAuthCanByUsedWithCrypto: Boolean = false
        override val hasEnrolled: Boolean = false

        @Deprecated("Unused in tests")
        override val isBiometricEnrollChanged: Boolean = false

        override fun authenticate(
            biometricCryptoObject: BiometricCryptoObject?,
            cancellationSignal: CancellationSignal?,
            listener: AuthenticationListener?,
            restartPredicate: RestartPredicate?
        ) = Unit

        override fun tag(): Int = tag
    }
}
