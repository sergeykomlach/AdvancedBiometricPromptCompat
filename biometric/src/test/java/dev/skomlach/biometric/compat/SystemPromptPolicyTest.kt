package dev.skomlach.biometric.compat

import androidx.biometric.BiometricManager.Authenticators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptPolicyTest {
    private val request = BiometricAuthRequest.default()
    private val strong = SystemPromptPolicy(BiometricStrength.CLASS_3)

    @Test fun onlyCompatibleSoftwareRoutesMayStartColdOrDeferredPreparation() {
        val policies = listOf(strong, SystemPromptPolicy(BiometricStrength.CLASS_2),
            SystemPromptPolicy(identityCheck = true))
        for (confirmation in BiometricConfirmation.entries) {
            val combined = request.withConfirmation(confirmation)
            for (policy in policies) assertFalse(policy.allowsSoftwarePreparation(combined))
            val compat = SystemPromptPolicy()
            assertTrue(compat.allowsSoftwarePreparation(combined))
            assertTrue(compat.allowsSoftwarePreparation(combined.withProvider(BiometricProviderType.SOFTWARE)))
            assertFalse(compat.allowsSoftwarePreparation(combined.withProvider(BiometricProviderType.HARDWARE)))
        }
    }

    @Test fun defaultsPreserveSoftwareAndCryptoStrength() {
        val policy = SystemPromptPolicy()
        assertFalse(policy.systemOnly)
        assertFalse(policy.confirmationRequired)
        assertTrue(policy.permits(24, request.withProvider(BiometricProviderType.SOFTWARE), true, true))
        assertEquals(Authenticators.BIOMETRIC_WEAK, policy.authenticators(false))
        assertEquals(Authenticators.BIOMETRIC_STRONG, policy.authenticators(true))
        assertEquals(Authenticators.BIOMETRIC_STRONG, SystemPromptPolicy(BiometricStrength.CLASS_2).authenticators(true))
    }

    @Test fun strongWithoutCryptoRejectsUnsupportedRoutes() {
        assertEquals(Authenticators.BIOMETRIC_STRONG, strong.authenticators(false))
        assertTrue(strong.systemOnly)
        assertTrue(strong.permits(30, request, false, false))
        assertFalse(strong.permits(29, request, false, false))
        assertFalse(strong.permits(36, request, false, true))
        assertFalse(strong.permits(36, request, true, false))
        assertFalse(strong.permits(36, request.withApi(BiometricApi.LEGACY_API), false, false))
        assertFalse(strong.permits(36, request.withProvider(BiometricProviderType.SOFTWARE), false, false))
    }

    @Test fun identityCheckNeverRelaxesClassThree() {
        val policy = SystemPromptPolicy(identityCheck = true)
        assertTrue(policy.systemOnly)
        assertFalse(policy.permits(34, request, false, false))
        assertEquals(Authenticators.BIOMETRIC_STRONG or Authenticators.IDENTITY_CHECK,
            policy.authenticators(false))
    }
}
