package dev.skomlach.biometric.app.utils

import android.app.Application
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricAuthSnapshot
import dev.skomlach.biometric.compat.BiometricAuthState
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.R as BiometricR
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class BiometricFailureMessageTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val request = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FACE)
    private val route = "AUTO/BIOMETRIC_FACE"

    private fun failure(reason: AuthenticationFailureReason) = context.biometricFailureMessage(
        request, setOf(AuthenticationResult(request.type, reason = reason))
    )

    @Test fun unavailableDoesNotImplyPermanentLockout() {
        assertEquals(
            context.getString(BiometricR.string.biometriccompat_api_disabled_error) + "\n" + route,
            failure(AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
        )
    }

    @Test fun confirmedLockoutUsesTheSpecificMessage() {
        val state = BiometricAuthState(hardwareDetected = true, enrolled = true, lockedOut = false, permanentlyLocked = true)
        val snapshot = BiometricAuthSnapshot(request, emptyList(), state)
        assertEquals(context.getString(R.string.biometric_demo_perm_lockout, route),
            biometricUnavailableMessage(snapshot, false, context))
        assertEquals(context.getString(R.string.biometric_demo_temp_lockout, route),
            failure(AuthenticationFailureReason.LOCKED_OUT))
    }

    @Test fun missingHardwareAndMissingEnrollmentStayDistinct() {
        assertEquals(context.getString(R.string.biometric_demo_no_hardware, route),
            failure(AuthenticationFailureReason.NO_HARDWARE))
        assertEquals(context.getString(R.string.biometric_demo_not_enrolled, route),
            failure(AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED))
    }
}
