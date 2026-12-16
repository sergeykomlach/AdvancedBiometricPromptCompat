package dev.skomlach.biometric.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRequestSupportPolicyTest {
    @Test fun discoveryReusesTheDefaultSnapshotAndPreservesTheSystemOnlyPrompt() {
        val any = BiometricAuthRequest.default()
        val finger = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val face = any.withType(BiometricType.BIOMETRIC_FACE)
        val legacy = finger.withApi(BiometricApi.LEGACY_API)
        val detected = BiometricAuthState(true, false, false, false)
        val snapshot = BiometricAuthSnapshot(any, listOf(
            BiometricAuthRouteState(legacy, BiometricAuthRouteSource.LEGACY, detected),
            BiometricAuthRouteState(face.withApi(BiometricApi.LEGACY_API),
                BiometricAuthRouteSource.LEGACY, detected.copy(hardwareDetected = false)),
            BiometricAuthRouteState(face.withApi(BiometricApi.BIOMETRIC_API),
                BiometricAuthRouteSource.BIOMETRIC_PROMPT, detected),
            BiometricAuthRouteState(any.withApi(BiometricApi.BIOMETRIC_API).withProvider(BiometricProviderType.HARDWARE),
                BiometricAuthRouteSource.BIOMETRIC_PROMPT, detected.copy(enrolled = true))
        ), detected)
        val candidates = discoveryCandidates(snapshot) { error("Repeated hardware query") }
        assertEquals(setOf(any, finger, legacy, face), candidates.toSet())
        assertEquals(4, candidates.size)
        val vetoed = snapshot.copy(state = detected.copy(hardwareDetected = false))
        assertTrue(discoveryCandidates(vetoed) { error("Veto bypassed") }.isEmpty())
        assertEquals(listOf(any), discoveryCandidates(snapshot.copy(routes = snapshot.routes.takeLast(1))) {
            error("Untyped system route must not trigger another discovery")
        })
    }

    @Test fun beforeInitializationCachedTypedRoutesCanStillSupplyCandidates() {
        val any = BiometricAuthRequest.default()
        val finger = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val legacy = finger.withApi(BiometricApi.LEGACY_API)
        val cached = BiometricAuthSnapshot(any, emptyList(), BiometricAuthState(false, false, false, false))
        assertEquals(setOf(finger, legacy), discoveryCandidates(cached) { it == legacy }.toSet())
    }

    @Test fun probesAreSharedWithinOneReadAndRefreshedOnTheNext() {
        val voice = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_VOICE)
        val legacy = voice.withApi(BiometricApi.LEGACY_API)
        var hardwareReads = 0
        var fallbackReads = 0
        var systemReads = 0
        fun read(blocked: Boolean) = filterSupportedAuthRequests(
            listOf(voice, legacy),
            preferSystemFace = { error("Unexpected face probe") },
            hasLegacyHardware = { hardwareReads++; false },
            fallbackPriority = { _, _ -> fallbackReads++; if (blocked) null else -100 },
            hasSystemHardware = { systemReads++; true }
        )
        assertEquals(listOf(legacy), read(false))
        assertEquals(listOf(1, 1, 1), listOf(hardwareReads, fallbackReads, systemReads))
        assertTrue(read(true).isEmpty())
        assertEquals(listOf(2, 2, 1), listOf(hardwareReads, fallbackReads, systemReads))
    }

    @Test fun platformFaceAndWorkingHardwareSkipUnneededFallbackProbes() {
        val any = BiometricAuthRequest.default()
        val finger = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val legacy = finger.withApi(BiometricApi.LEGACY_API)
        val candidates = listOf(any, finger, legacy, any.withType(BiometricType.BIOMETRIC_FACE))
        var probes = 0
        val supported = filterSupportedAuthRequests(candidates,
            preferSystemFace = { true },
            hasLegacyHardware = { assertEquals(finger.type, it); probes++; true },
            fallbackPriority = { _, _ -> error("Unnecessary fallback") },
            hasSystemHardware = { error("Unnecessary platform query") })
        assertEquals(setOf(any, finger, legacy), supported.toSet())
        assertEquals(1, probes)
    }

    @Test fun priorityAndSensorPolicyStaySpecificToTheProvider() {
        val finger = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val external = finger.withProvider(BiometricProviderType.SOFTWARE)
        val legacy = external.withApi(BiometricApi.LEGACY_API)
        val supported = filterSupportedAuthRequests(listOf(finger, external, legacy),
            preferSystemFace = { error("Unexpected face probe") },
            hasLegacyHardware = { false },
            fallbackPriority = { _, provider -> if (provider == BiometricProviderType.SOFTWARE) 100 else null },
            hasSystemHardware = { error("External priority already decides the route") })
        assertEquals(listOf(external, legacy), supported)
    }

    private fun request(api: BiometricApi, type: BiometricType) = BiometricAuthRequest.default().withApi(api).withType(type)
    @Test fun nativeSpecificFaceAndFingerAreNotAdvertised() {
        for (type in listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_FINGERPRINT)) {
            assertFalse(isAuthRequestRouteSupported(request(BiometricApi.BIOMETRIC_API, type), true, true, true, false, false))
            assertFalse(isAuthRequestRouteSupported(request(BiometricApi.BIOMETRIC_API, type), false, true, true, false, false))
        }
    }
    @Test fun systemFaceIsHandledByTheUntypedPromptEvenIfALegacyModuleExists() {
        for (api in listOf(BiometricApi.AUTO, BiometricApi.LEGACY_API)) {
            assertFalse(isAuthRequestRouteSupported(
                request(api, BiometricType.BIOMETRIC_FACE), true, true, true, true, false
            ))
        }
        assertTrue(isAuthRequestRouteSupported(
            BiometricAuthRequest.default(), true, false, false, true, false
        ))
    }
    @Test fun anyRetainsSystemFaceCapability() {
        assertTrue(isAuthRequestRouteSupported(BiometricAuthRequest.default(), true, false, false, true, false))
    }
    @Test fun realLegacyFaceAndSoftwareVoiceRemain() {
        assertTrue(isAuthRequestRouteSupported(request(BiometricApi.LEGACY_API, BiometricType.BIOMETRIC_FACE), false, true, true, false, false))
        assertTrue(isAuthRequestRouteSupported(request(BiometricApi.LEGACY_API, BiometricType.BIOMETRIC_VOICE), false, false, true, false, false))
    }
    @Test fun softwareOnlyDeviceOffersFaceAndVoiceWithoutSystemOrLegacyHardware() {
        for (api in listOf(BiometricApi.AUTO, BiometricApi.LEGACY_API)) {
            for (type in listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_VOICE)) {
                assertTrue(isAuthRequestRouteSupported(request(api, type), false, false, true, false, false))
                assertFalse(isAuthRequestRouteSupported(request(api, type), false, false, false, false, false))
            }
        }
    }
    @Test fun priorityDoesNotOverridePreferredNativeFace() {
        assertFalse(isAuthRequestRouteSupported(request(BiometricApi.AUTO, BiometricType.BIOMETRIC_FACE), true, false, true, true, true))
        assertTrue(isAuthRequestRouteSupported(request(BiometricApi.AUTO, BiometricType.BIOMETRIC_VOICE), true, false, true, false, true))
    }

    @Test fun externalFingerprintKeepsTypedRoutesWhenSystemFingerprintIsAvailable() {
        for (api in listOf(BiometricApi.AUTO, BiometricApi.LEGACY_API)) {
            assertTrue(isAuthRequestRouteSupported(
                request(api, BiometricType.BIOMETRIC_FINGERPRINT), true, false, true, false, true
            ))
        }
    }
}
