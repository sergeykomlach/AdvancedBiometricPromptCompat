package dev.skomlach.biometric.compat.engine.internal.face.lava

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrizeFaceServiceTrustTest {
    private val prizePackage = "com.prize.faceunlock"
    private val prizeService = "com.sensetime.faceunlock.service.PrizeFaceDetectService"

    @Test fun preinstalledAndUpdatedVendorServiceRemainAvailable() {
        assertTrue(isTrustedPrizeFaceService(prizePackage, prizeService, ApplicationInfo.FLAG_SYSTEM))
        assertTrue(isTrustedPrizeFaceService(prizePackage, prizeService, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
    }

    @Test fun matchingComponentInAnOrdinaryAppCannotProvideAuthentication() {
        assertFalse(isTrustedPrizeFaceService(prizePackage, prizeService, 0))
        assertFalse(isTrustedPrizeFaceService("other.package", prizeService, ApplicationInfo.FLAG_SYSTEM))
        assertFalse(isTrustedPrizeFaceService(prizePackage, "OtherService", ApplicationInfo.FLAG_SYSTEM))
        assertFalse(isTrustedPrizeFaceService(null, null, ApplicationInfo.FLAG_SYSTEM))
    }
}
