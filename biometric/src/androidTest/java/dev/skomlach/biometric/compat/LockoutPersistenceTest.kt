package dev.skomlach.biometric.compat

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Run this class alone on a fresh test install in four consecutive am instrument invocations
 * with -e lockoutPhase temporary, reset, permanent, then verify. Keep the first gap below 31 seconds.
 * No sleep, lifecycle transition or subsequent preference write may flush the lockout for us.
 */
class LockoutPersistenceTest {
    @Test fun survivesImmediateProcessExit() {
        val phase = InstrumentationRegistry.getArguments().getString("lockoutPhase")
        assumeTrue("Requires separate instrumentation processes", phase != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = context.getSharedPreferences("lockout-test-process", 0)
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        val permanent = BiometricErrorLockoutPermanentFix
        when (phase) {
            "temporary" -> {
                assertFalse(BiometricLockoutFix.isLockOut(finger))
                assertFalse(permanent.isBiometricSensorPermanentlyLocked(finger))
                assertTrue(marker.edit().putInt("temporary", Process.myPid()).commit())
                BiometricLockoutFix.lockout(finger)
            }
            "reset" -> {
                assertTrue(marker.contains("temporary"))
                assertNotEquals(marker.getInt("temporary", 0), Process.myPid())
                assertTrue(BiometricLockoutFix.isLockOut(finger))
                assertTrue(marker.edit().putInt("reset", Process.myPid()).commit())
                BiometricLockoutFix.reset()
            }
            "permanent" -> {
                assertTrue(marker.contains("reset"))
                assertNotEquals(marker.getInt("reset", 0), Process.myPid())
                assertFalse(BiometricLockoutFix.isLockOut(finger))
                assertFalse(permanent.isBiometricSensorPermanentlyLocked(finger))
                assertTrue(marker.edit().putInt("permanent", Process.myPid()).commit())
                permanent.setBiometricSensorPermanentlyLocked(finger)
            }
            "verify" -> {
                assertTrue(marker.contains("permanent"))
                assertNotEquals(marker.getInt("permanent", 0), Process.myPid())
                assertTrue(permanent.isBiometricSensorPermanentlyLocked(finger))
                permanent.resetBiometricSensorPermanentlyLocked()
                assertFalse(permanent.isBiometricSensorPermanentlyLocked(finger))
                assertFalse(BiometricLockoutFix.isLockOut(finger))
            }
            else -> error("Unexpected lockoutPhase")
        }
    }
}
