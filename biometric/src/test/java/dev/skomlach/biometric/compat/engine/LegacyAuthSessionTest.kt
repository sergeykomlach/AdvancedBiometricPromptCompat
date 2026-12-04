package dev.skomlach.biometric.compat.engine

import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_FACE
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_FINGERPRINT
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_IRIS
import org.junit.Assert.*
import org.junit.Test

class LegacyAuthSessionTest {
    @Test fun readyModulesJoinWithoutReplacingPreviouslyStartedModules() {
        val session = LegacyAuthSession()
        val owner = Any()
        assertTrue(session.claim(owner))
        assertTrue(session.add(owner, BIOMETRIC_FACE, 10))
        assertTrue(session.claim(owner))
        assertTrue(session.add(owner, BIOMETRIC_FINGERPRINT, 20))
        assertFalse(session.add(owner, BIOMETRIC_FACE, 30))
        assertFalse(session.add(owner, BIOMETRIC_IRIS, 10))
        assertFalse(session.finishUnstarted(owner, BIOMETRIC_FACE))
        assertTrue(session.finishUnstarted(owner, BIOMETRIC_IRIS))
        assertFalse(session.finishUnstarted(owner, BIOMETRIC_IRIS))
        assertFalse(session.add(owner, BIOMETRIC_IRIS, 30))
        assertFalse(session.claim(Any()))
    }

    @Test fun cancellationInvalidatesTheOwnerAndAllowsANewRequest() {
        val session = LegacyAuthSession()
        val old = Any()
        session.claim(old)
        session.add(old, BIOMETRIC_FACE, 10)
        session.clear()
        assertFalse(session.owns(old))
        assertFalse(session.add(old, BIOMETRIC_FINGERPRINT, 20))
        val next = Any()
        assertTrue(session.claim(next))
        assertTrue(session.add(next, BIOMETRIC_FACE, 10))
        assertFalse(session.add(old, BIOMETRIC_IRIS, 30))
    }
}
