package dev.skomlach.biometric.compat

import dev.skomlach.biometric.compat.custom.*
import org.junit.Assert.*
import org.junit.Test

class BiometricTrustPolicyTest {
    @Test
    fun allKeepsAnAdmittedFactorThatPreflightDisables() {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val face = BiometricType.BIOMETRIC_FACE
        var live = setOf(fingerprint, face)
        var required: Set<BiometricType>? = null
        var missing = emptySet<BiometricType>()

        runAuthPreflightStages(
            shouldPrepareModules = { false },
            prepareRoutes = { next -> required = live.toSet(); next() },
            checkPermissions = { next -> next() },
            checkSensor = { next -> live = setOf(fingerprint); next() },
            prepareModulesTask = { error("Preparation is unnecessary") },
            authenticate = {
                val completion = resolveAuthenticationTrustScope(BiometricConfirmation.ALL, required, live, null)
                missing = completion - live
            }
        )
        assertEquals(setOf(face), missing)
    }

    private val behavior = BiometricType.BIOMETRIC_BEHAVIOR
    private val face = BiometricType.BIOMETRIC_FACE
    private val controlled = SoftwareBiometricSecurityProfile(face, SoftwareBiometricAssuranceLevel.PASSIVE_MATCH,
        true, false, false, 30_000L)

    @Test fun everyNamedFactorHasAnAutoRouteWithAnAvailableProvider() {
        val default = BiometricTrustPolicy()
        val hardware = setOf(face, BiometricType.BIOMETRIC_FINGERPRINT, BiometricType.BIOMETRIC_IRIS)
        val software = setOf(BiometricType.BIOMETRIC_VOICE, BiometricType.BIOMETRIC_PALMPRINT,
            BiometricType.BIOMETRIC_HEARTRATE, behavior)
        assertEquals(BiometricType.entries.toSet(), hardware + software + BiometricType.BIOMETRIC_ANY)
        for (type in hardware + software) {
            val request = BiometricAuthRequest.default().withType(type)
            assertTrue(type.name, isAuthRequestRouteSupported(request, hasSystemHardware = false,
                hasLegacyHardware = type in hardware, hasFallbackModule = type in software,
                preferSystemFace = false, highPriorityFallback = false))
            if (type in hardware) assertTrue(type.name, default.permitsAuthentication(type, true, null, false))
        }
    }

    @Test fun defaultRejectsCompatibilitySoftwareButAdmitsControlledCapture() {
        val policy = BiometricTrustPolicy()
        assertFalse(policy.permitsAuthentication(face, false, SoftwareBiometricSecurityProfile.passiveCompatibility(face), false))
        assertTrue(policy.permitsAuthentication(face, false, controlled, true))
        assertFalse(policy.permitsAuthentication(face, false, controlled, false))
    }

    @Test fun behaviorCanOnlySupplySupplementalEvidenceEvenWithLegacyOptIn() {
        val profile = SoftwareBiometricSecurityProfile.passiveCompatibility(behavior)
        assertFalse(BiometricTrustPolicy(minimumTrust = BiometricTrustLevel.COMPATIBILITY)
            .permitsAuthentication(behavior, false, profile, false))
        assertFalse(BiometricTrustPolicy(allowBehaviorOnlySuccess = true)
            .permitsAuthentication(behavior, false, profile, false))
        val legacy = BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY, true)
        assertFalse(legacy.permitsAuthentication(behavior, false, profile, false))
        assertTrue(legacy.permitsExecution(behavior, false, profile, false, supplemental = true))
        assertFalse(legacy.permitsAuthentication(behavior, false,
            controlled.copy(biometricType = behavior), true))
    }

    @Test fun systemMinimumRejectsVendorClaimsAndAllowsHardwareRoutes() {
        val policy = BiometricTrustPolicy(BiometricTrustLevel.SYSTEM_BIOMETRIC)
        assertFalse(policy.permitsAuthentication(face, false,
            controlled.copy(assurance = SoftwareBiometricAssuranceLevel.VENDOR_BACKED), true))
        assertTrue(policy.permitsAuthentication(face, true, null, false))
    }

    @Test fun untypedPlatformEnrollmentCanSatisfyAnyAtEveryTrustFloor() {
        val request = BiometricAuthRequest.default()
        val platform = SelectedBiometricRoute(BiometricType.BIOMETRIC_ANY, BiometricProviderType.HARDWARE,
            usesBiometricPromptHardware = true, permissions = emptyList(), api = BiometricApi.BIOMETRIC_API)
        for (minimum in BiometricTrustLevel.entries) {
            val policy = BiometricTrustPolicy(minimum)
            assertTrue(policy.permitsSelectedAuthenticationRoute(request, platform, null, false))
            assertTrue(policy.permitsSelectedAuthenticationRoute(request.withApi(BiometricApi.BIOMETRIC_API),
                platform, null, false))
            assertFalse(policy.permitsAuthentication(BiometricType.BIOMETRIC_ANY, true, null, false))
        }
    }

    @Test fun untypedResultCannotStandInForSpecificFactorsOrNonPlatformProviders() {
        val policy = BiometricTrustPolicy()
        val request = BiometricAuthRequest.default()
        val platform = SelectedBiometricRoute(BiometricType.BIOMETRIC_ANY, BiometricProviderType.HARDWARE,
            usesBiometricPromptHardware = true, permissions = emptyList(), api = BiometricApi.BIOMETRIC_API)
        for (restricted in listOf(request.withType(face), request.withConfirmation(BiometricConfirmation.ALL),
            request.withApi(BiometricApi.LEGACY_API), request.withProvider(BiometricProviderType.SOFTWARE))) {
            assertFalse(policy.permitsSelectedAuthenticationRoute(restricted, platform, null, false))
        }
        assertFalse(policy.permitsSelectedAuthenticationRoute(request, platform.copy(usesBiometricPromptHardware = false), null, false))
        assertFalse(policy.permitsSelectedAuthenticationRoute(request, platform.copy(api = BiometricApi.LEGACY_API), null, false))
        assertFalse(policy.permitsSelectedAuthenticationRoute(request, platform.copy(provider = BiometricProviderType.SOFTWARE), null, true))
    }

    @Test fun invalidUnknownOrMismatchedSoftwareCannotMeetAnyFloor() {
        for (level in BiometricTrustLevel.entries) {
            val policy = BiometricTrustPolicy(level, true)
            assertFalse(policy.permitsAuthentication(face, false, null, true))
            assertFalse(policy.permitsAuthentication(face, false, controlled.copy(maxCaptureDurationMs = 0L), true))
            assertFalse(policy.permitsAuthentication(face, false, controlled.copy(biometricType = behavior), true))
        }
    }

    @Test fun higherAssuranceEnumDoesNotReplaceCaptureRequirements() {
        val vendor = controlled.copy(assurance = SoftwareBiometricAssuranceLevel.VENDOR_BACKED)
        assertFalse(BiometricTrustPolicy().permitsAuthentication(face, false, vendor, false))
        assertFalse(BiometricTrustPolicy().permitsAuthentication(face, false,
            vendor.copy(allowsCompatibilityCapture = true), true))
        assertFalse(BiometricTrustPolicy().permitsAuthentication(face, false,
            vendor.copy(requiresTrustedCapture = false), true))
    }

    @Test fun supplementalBehaviorCanBeMeasuredWithoutBecomingAnAuthenticator() {
        val policy = BiometricTrustPolicy(BiometricTrustLevel.SYSTEM_BIOMETRIC)
        val profile = SoftwareBiometricSecurityProfile.passiveCompatibility(behavior)
        assertTrue(policy.permitsExecution(behavior, false, profile, false, supplemental = true))
        assertFalse(policy.permitsExecution(face, false, controlled, true, supplemental = true))
        assertFalse(policy.permitsAuthentication(behavior, false, profile, false))
    }

    @Test fun allRetainsItsAdmittedProvidersWhenLiveAvailabilityShrinks() {
        val required = setOf(face, BiometricType.BIOMETRIC_FINGERPRINT)
        assertEquals(required, resolveAuthenticationTrustScope(BiometricConfirmation.ALL, required,
            setOf(BiometricType.BIOMETRIC_FINGERPRINT), null))
        assertEquals(setOf(face), resolveAuthenticationTrustScope(BiometricConfirmation.ALL, required,
            emptySet(), setOf(face)))
    }

    @Test fun anyCanUseLiveEligibleRoutesWithoutChangingTheFrozenAllRule() {
        val initial = setOf(face, BiometricType.BIOMETRIC_FINGERPRINT)
        val live = setOf(BiometricType.BIOMETRIC_FINGERPRINT)
        assertEquals(live, resolveAuthenticationTrustScope(BiometricConfirmation.ANY, initial, live, null))
        assertTrue(resolveAuthenticationTrustScope(BiometricConfirmation.ALL, emptySet(), live, null).isEmpty())
    }
}
