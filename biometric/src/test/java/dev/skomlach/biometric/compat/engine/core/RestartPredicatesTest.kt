package dev.skomlach.biometric.compat.engine.core

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import org.junit.Assert.*
import org.junit.Test

class RestartPredicatesTest {
    @Test fun timeoutBudgetIsFiniteAndIndependentOfMismatches() {
        val timeout = AuthenticationFailureReason.TIMEOUT
        assertFalse(RestartPredicatesImpl.neverRestart()(timeout))
        assertFalse(RestartPredicatesImpl.restartTimeouts(0)(timeout))
        val retry = RestartPredicatesImpl.restartTimeouts(2)
        repeat(2) {
            assertTrue(retry(AuthenticationFailureReason.AUTHENTICATION_FAILED))
            assertTrue(retry(timeout))
        }
        assertFalse(retry(timeout))
        assertFalse(retry(AuthenticationFailureReason.SENSOR_FAILED))
        assertFalse(retry(AuthenticationFailureReason.LOCKED_OUT))
    }
}
