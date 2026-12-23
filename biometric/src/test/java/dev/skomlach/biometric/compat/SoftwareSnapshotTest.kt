package dev.skomlach.biometric.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SoftwareSnapshotTest {
    @Test fun softwareNeverProbesOrReadsCachedSystemEnrollment() {
        for (type in BiometricType.entries) {
            val request = BiometricAuthRequest.default().withType(type)
                .withProvider(BiometricProviderType.SOFTWARE)
            val legacy = request.withApi(BiometricApi.LEGACY_API)
            assertEquals(legacy, request.snapshotRequest())
            assertSame(legacy, legacy.snapshotRequest())
            assertNull(request.withApi(BiometricApi.BIOMETRIC_API).snapshotRequest())
        }
    }

    @Test fun otherProviderSelectionsKeepTheirApiAndConfirmation() {
        for (provider in listOf(BiometricProviderType.COMBINED, BiometricProviderType.HARDWARE)) {
            for (api in BiometricApi.entries) {
                val request = BiometricAuthRequest.default().withProvider(provider).withApi(api)
                    .withConfirmation(BiometricConfirmation.ALL)
                assertSame(request, request.snapshotRequest())
            }
        }
    }
}
