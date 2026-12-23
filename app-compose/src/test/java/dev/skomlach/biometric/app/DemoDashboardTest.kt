package dev.skomlach.biometric.app

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoDashboardTest {
    @Test fun softwareRouteKeepsItsSelectorsAndCannotEnableCredentials() {
        val route = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FACE)
            .withApi(BiometricApi.LEGACY_API).withProvider(BiometricProviderType.SOFTWARE)
            .withConfirmation(BiometricConfirmation.ALL)
        val data = route.demoRequest("Title", "Subtitle", "Description", silent = true, credentials = true)
        assertEquals(route, data.biometricAuthRequest)
        assertTrue(data.enableSilent)
        assertFalse(data.allowDeviceCredentialsFallback)
        assertEquals("LEGACY_API/BIOMETRIC_FACE/SOFTWARE/ALL", route.key)
    }

    @Test fun defaultRouteHonorsTheCredentialSwitch() {
        val route = BiometricAuthRequest.default()
        for (enabled in listOf(false, true)) {
            val data = route.demoRequest("Title", "Subtitle", "Description", silent = false, credentials = enabled)
            assertEquals(enabled, data.allowDeviceCredentialsFallback)
            assertFalse(data.enableSilent)
        }
    }

    @Test fun replacingRoutesOrRecoveringFromAnErrorRetiresPreviousResults() {
        val routes = DemoRoutes()
        val face = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FACE)
        routes.replace(listOf(face))
        val version = routes.version
        routes.replace(listOf(face))
        assertEquals(version, routes.version)
        routes.replace(emptyList())
        routes.replace(listOf(face))
        assertFalse(version == routes.version)
        val recovered = routes.version
        routes.replace(listOf(BiometricAuthRequest.default()))
        assertFalse(recovered == routes.version)
    }

    @Test fun terminalStatusOmitsPrivateDetailsAndNeverPromotesCancellationOrFallback() {
        val factors = setOf(AuthenticationResult(BiometricType.BIOMETRIC_FINGERPRINT,
            reason = AuthenticationFailureReason.CANCELED_BY_USER, description = "private detail"))
        assertEquals("canceled · BIOMETRIC_FINGERPRINT CANCELED_BY_USER",
            CompatAuthenticationResult.Canceled(factors).demoStatus())
        assertEquals("error", CompatAuthenticationResult.Error(emptySet()).demoStatus())
        assertEquals("fallback", CompatAuthenticationResult.CustomFallbackSelected(0).demoStatus())
        assertEquals("success · BIOMETRIC_FACE UNKNOWN", CompatAuthenticationResult.Success(
            setOf(AuthenticationResult(BiometricType.BIOMETRIC_FACE))).demoStatus())
    }
}
