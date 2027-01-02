package dev.skomlach.biometric.compat

import android.os.Binder
import android.os.Bundle
import dev.skomlach.common.network.TrustedDeadline
import dev.skomlach.common.network.TrustedTimeProvider

/** In-process proof of screen-lock confirmation for one live enrollment flow. */
internal class EnrollmentCredentialProof private constructor(
    private val ownsFlow: () -> Boolean,
    private val deadline: TrustedDeadline
) : Binder() {
    fun isCurrent(): Boolean = ownsFlow() && deadline.remainingMillis() > 0L

    companion object {
        internal const val KEY = "biometric.internal.enrollment.credential"
        fun startWindow() = TrustedTimeProvider.deadline(5 * 60_000L)

        fun confirmed(
            verified: Boolean,
            ownsFlow: () -> Boolean,
            deadline: TrustedDeadline = startWindow()
        ): EnrollmentCredentialProof? = if (verified && ownsFlow()) {
            EnrollmentCredentialProof(ownsFlow, deadline).takeIf { it.isCurrent() }
        } else null

        fun write(extras: Bundle, proof: EnrollmentCredentialProof?) {
            if (proof == null) extras.remove(KEY) else extras.putBinder(KEY, proof)
        }

        fun authorization(extras: Bundle?): (() -> Boolean)? =
            (extras?.getBinder(KEY) as? EnrollmentCredentialProof)?.let { it::isCurrent }
    }
}
