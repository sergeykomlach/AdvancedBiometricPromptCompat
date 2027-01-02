package dev.skomlach.biometric.compat

import android.os.Binder
import android.os.Bundle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class EnrollmentCredentialProofTest {
    @Test
    fun onlySuccessfulScreenLockConfirmationOnAnActiveRequestCreatesProof() {
        assertNull(EnrollmentCredentialProof.confirmed(false, { true }))
        assertNull(EnrollmentCredentialProof.confirmed(true, { false }))
        assertNotNull(EnrollmentCredentialProof.confirmed(true, { true }))
    }

    @Test
    fun proofCannotOutliveCancellationOrTheConfirmationWindow() {
        var active = true
        val proof = checkNotNull(EnrollmentCredentialProof.confirmed(true, { active }))
        val extras = Bundle().also { EnrollmentCredentialProof.write(it, proof) }
        val authorization = checkNotNull(EnrollmentCredentialProof.authorization(Bundle(extras)))
        assertTrue(authorization())
        active = false
        assertFalse(authorization())
        active = true
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        assertFalse(authorization())
    }

    @Test
    fun delayedCredentialResultCannotStartANewConfirmationWindow() {
        val window = EnrollmentCredentialProof.startWindow()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertNull(EnrollmentCredentialProof.confirmed(true, { true }, window))
    }

    @Test
    fun callerExtrasCannotCreateOrCarryProofIntoAnUnconfirmedFlow() {
        val extras = Bundle().also { it.putBinder(EnrollmentCredentialProof.KEY, Binder()) }
        assertNull(EnrollmentCredentialProof.authorization(extras))
        EnrollmentCredentialProof.write(extras, EnrollmentCredentialProof.confirmed(true, { true }))
        assertNotNull(EnrollmentCredentialProof.authorization(extras))
        EnrollmentCredentialProof.write(extras, null)
        assertNull(EnrollmentCredentialProof.authorization(extras))
    }
}
