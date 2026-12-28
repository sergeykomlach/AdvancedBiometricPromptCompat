package dev.skomlach.biometric.bridge

import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.biometricRequest
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RequestDefaultsTest {
    @Test fun omittedBehaviorModeDoesNotOptIntoCapture() {
        assertEquals(null, BridgeRequest.parse(emptyMap<String, Any>()).behaviorMode)
        assertEquals("EXPLICIT", BridgeRequest.parse(mapOf("behaviorMode" to "EXPLICIT")).behaviorMode?.name)
    }

    @Test fun omittedSelectorsUseNativeDefaultsWithoutEnablingCredentials() {
        val request = BridgeRequest.parse(emptyMap<String, Any>()).data
        assertEquals(BiometricAuthRequestData(), request)
        assertEquals(request, biometricRequest())
        assertEquals(BiometricType.BIOMETRIC_ANY, request.biometricAuthRequest.type)
        assertEquals(BiometricProviderType.COMBINED, request.biometricAuthRequest.provider)
        assertEquals(BiometricApi.AUTO, request.biometricAuthRequest.api)
        assertEquals(BiometricConfirmation.ANY, request.biometricAuthRequest.confirmation)
        assertFalse(request.allowDeviceCredentialsFallback)
    }

    @Test fun composeAndBridgeChangeOnlyTheSpecifiedSelectors() {
        val face = biometricRequest(type = BiometricType.BIOMETRIC_FACE)
        assertEquals(BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FACE),
            face.biometricAuthRequest)
        assertEquals(face, BridgeRequest.parse(mapOf("type" to "BIOMETRIC_FACE")).data)
        val software = biometricRequest(type = BiometricType.BIOMETRIC_FACE,
            provider = BiometricProviderType.SOFTWARE)
        assertEquals(software, BridgeRequest.parse(mapOf(
            "type" to "BIOMETRIC_FACE", "provider" to "SOFTWARE"
        )).data)
        assertEquals(BiometricProviderType.SOFTWARE, software.biometricAuthRequest.provider)
    }
}
