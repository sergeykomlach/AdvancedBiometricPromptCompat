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
        var elapsed = 100L
        val proof = checkNotNull(EnrollmentCredentialProof.confirmed(true, { active }, elapsed, { elapsed }))
        val extras = Bundle().also { EnrollmentCredentialProof.write(it, proof) }
        val authorization = checkNotNull(EnrollmentCredentialProof.authorization(Bundle(extras)))
        assertTrue(authorization())
        active = false
        assertFalse(authorization())
        active = true
        elapsed += 6 * 60_000
        assertFalse(authorization())
    }

    @Test
    fun delayedCredentialResultCannotStartANewConfirmationWindow() {
        assertNull(EnrollmentCredentialProof.confirmed(true, { true }, 0L, { 5 * 60_000L }))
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
