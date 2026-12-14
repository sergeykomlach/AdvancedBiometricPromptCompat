package dev.skomlach.biometric.compat

import android.os.Bundle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthenticationTrustContextTest {
    @Test
    fun providerExtrasCannotTurnLoginIntoEnrollmentOrOverrideSetup() {
        for (requested in listOf(null, false, true)) {
            val request = Bundle().apply {
                if (requested != null) putBoolean(BundleBuilder.ENROLL, requested)
                putBoolean("is_enrollment", requested != true)
            }
            assertFalse(AuthenticationTrustContext.hasConsistentOperation(
                request, AuthenticationTrustContext.snapshot(request)))
        }
    }

    @Test
    fun providerCannotChangeBothFlagsAfterTheRequestWasCaptured() {
        val request = Bundle()
        AuthenticationTrustContext.write(request, BiometricTrustPolicy(), supplemental = false, enrollment = false)
        val snapshot = AuthenticationTrustContext.snapshot(request)
        request.putBoolean(BundleBuilder.ENROLL, true)
        request.putBoolean("is_enrollment", true)
        assertFalse(AuthenticationTrustContext.hasConsistentOperation(request, snapshot))
    }

    @Test
    fun legacyAndBuilderOperationsRemainSupported() {
        assertTrue(AuthenticationTrustContext.hasConsistentOperation(null, null))
        for (enrollment in listOf(false, true)) {
            val request = Bundle().apply { putBoolean(BundleBuilder.ENROLL, enrollment) }
            assertTrue(AuthenticationTrustContext.hasConsistentOperation(
                request, AuthenticationTrustContext.snapshot(request)))
            AuthenticationTrustContext.write(request, BiometricTrustPolicy(), supplemental = false, enrollment = enrollment)
            assertTrue(AuthenticationTrustContext.hasConsistentOperation(
                request, AuthenticationTrustContext.snapshot(request)))
        }
    }
}
