package dev.skomlach.biometric.compat.utils

import android.os.SystemClock
import androidx.annotation.RestrictTo

/**
 * One serial camera callback stream or recording worker. Check the first frame immediately.
 * Once access is lost no further frame from this attempt may be used, even if access returns.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal class SensorCaptureCheck(private val blocked: () -> Boolean) {
    private var nextCheckMs = 0L
    private var denied = false

    @JvmSynthetic
    fun blocksFrame(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!denied && nowMs >= nextCheckMs) {
            denied = blocked()
            nextCheckMs = nowMs + SensorPrivacyCheck.CHECK_TIMEOUT
        }
        return denied
    }
}
