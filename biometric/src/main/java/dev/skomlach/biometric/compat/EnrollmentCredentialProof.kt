package dev.skomlach.biometric.compat

import android.os.Binder
import android.os.Bundle
import android.os.SystemClock

/** In-process proof of screen-lock confirmation for one live enrollment flow. */
internal class EnrollmentCredentialProof private constructor(
    private val ownsFlow: () -> Boolean,
    private val requestedAt: Long,
    private val elapsedRealtime: () -> Long
) : Binder() {
    fun isCurrent(): Boolean = ownsFlow() &&
        elapsedRealtime() - requestedAt in 0L until VALID_FOR_MILLIS

    companion object {
        internal const val KEY = "biometric.internal.enrollment.credential"
        private const val VALID_FOR_MILLIS = 5 * 60_000L

        fun confirmed(
            verified: Boolean,
            ownsFlow: () -> Boolean,
            requestedAt: Long = SystemClock.elapsedRealtime(),
            elapsedRealtime: () -> Long = SystemClock::elapsedRealtime
        ): EnrollmentCredentialProof? = if (verified && ownsFlow()) {
            EnrollmentCredentialProof(ownsFlow, requestedAt, elapsedRealtime).takeIf { it.isCurrent() }
        } else null

        fun write(extras: Bundle, proof: EnrollmentCredentialProof?) {
            if (proof == null) extras.remove(KEY) else extras.putBinder(KEY, proof)
        }

        fun authorization(extras: Bundle?): (() -> Boolean)? =
            (extras?.getBinder(KEY) as? EnrollmentCredentialProof)?.let { it::isCurrent }
    }
}
