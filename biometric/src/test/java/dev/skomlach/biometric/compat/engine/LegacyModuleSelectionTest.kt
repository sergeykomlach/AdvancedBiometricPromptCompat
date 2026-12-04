package dev.skomlach.biometric.compat.engine

import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModuleState
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyModuleSelectionTest {

    @Test
    fun `above-system module wins during auth even when only system hardware is enrolled`() {
        val zkModule = FakeModule(priority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE, tag = 1)
        val systemModule = FakeModule(priority = BiometricModule.PRIORITY_SYSTEM_HARDWARE, tag = 2)

        val selected = selectPreferredBiometricModule(
            listOf(
                zkModule to moduleState(enrolled = false),
                systemModule to moduleState(enrolled = true)
            ),
            enroll = false
        )

        assertSame(zkModule, selected)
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
        ) { true })
    }

    @Test
    fun `combined face can use software fallback without a system face enrollment`() {
        assertFalse(shouldSuppressSoftwareFaceFallback(
            BiometricType.BIOMETRIC_FACE,
            BiometricProviderType.COMBINED,
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        ) { false })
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
