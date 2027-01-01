package dev.skomlach.biometric.consumer

import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt as PlatformPrompt
import android.os.CancellationSignal
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.AuthenticationResultCallback
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import dev.skomlach.biometric.compat.auth.registerForAuthenticationResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [AuthenticationRegistrationTest.Sensor::class])
class AuthenticationRegistrationTest {
    // Exercise AndroidX registration, lifecycle and callback dispatch with only the sensor replaced.
    @Implements(PlatformPrompt::class)
    class Sensor {
        companion object {
            var active: Sensor? = null
        }

        lateinit var signal: CancellationSignal
        lateinit var callback: PlatformPrompt.AuthenticationCallback

        @Implementation
        fun authenticate(
            cancellation: CancellationSignal,
            executor: Executor,
            listener: PlatformPrompt.AuthenticationCallback
        ) {
            signal = cancellation
            callback = listener
            active = this
        }
    }

    @Before fun declareSensor() {
        // AndroidX selects the credential UI on API 29 when no biometric hardware is declared.
        shadowOf(RuntimeEnvironment.getApplication().packageManager)
            .setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
    }

    @After fun resetSensor() {
        Sensor.active = null
    }

    private val main = shadowOf(Looper.getMainLooper())
    private val request = AuthenticationRequest.biometricRequest(
        "Verify", AuthenticationRequest.Biometric.Fallback.CustomOption("Other")
    ) { setIsConfirmationRequired(true) }

    @Test fun activityAcceptsNamedArgumentsAndPreservesExecutorAndAttemptCallback() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val queued = mutableListOf<Runnable>()
        val results = mutableListOf<AuthenticationResult>()
        var failures = 0
        val launcher: AuthenticationResultLauncher = owner.get().registerForAuthenticationResult(
            callbackExecutor = Executor { queued.add(it) },
            resultCallback = object : AuthenticationResultCallback {
                override fun onAuthResult(result: AuthenticationResult) {
                    results.add(result)
                }

                override fun onAuthAttemptFailed() {
                    failures++
                }
            }
        )
        launcher.launch(input = request)
        assertNull(Sensor.active)
        owner.start().resume().visible()
        main.idle()
        val sensor = checkNotNull(Sensor.active)
        sensor.callback.onAuthenticationFailed()
        main.idle()
        assertEquals(0, failures)
        queued.toList().also { queued.clear() }.forEach { it.run() }
        assertEquals(1, failures)
        assertTrue(results.isEmpty())
        sensor.callback.onAuthenticationError(BiometricPrompt.ERROR_TIMEOUT, "Expired")
        main.idle()
        assertTrue(results.isEmpty())
        queued.forEach { it.run() }
        val result = results.single() as AuthenticationResult.Error
        assertEquals(BiometricPrompt.ERROR_TIMEOUT, result.errorCode)
        assertEquals("Expired", result.errString)
        owner.pause().stop().destroy()
    }

    @Test fun activityLambdaAndCancellationBeforeStartDoNotLaunchAnything() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val launcher = owner.get().registerForAuthenticationResult { result ->
            error("Unexpected result: ${result.javaClass.simpleName}")
        }
        launcher.launch(request)
        launcher.cancel()
        owner.start().resume().visible()
        main.idle()
        assertNull(Sensor.active)
        owner.pause().stop().destroy()
    }

    @Test fun fragmentCanRegisterBeforeAttachmentAndCancelActiveSensor() {
        val fragment = Fragment()
        val launcher = fragment.registerForAuthenticationResult { result: AuthenticationResult ->
            assertFalse(result.isSuccess())
        }
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        owner.get().supportFragmentManager.beginTransaction().add(fragment, "auth").commitNow()
        launcher.launch(request)
        main.idle()
        val sensor = checkNotNull(Sensor.active)
        launcher.cancel()
        main.idle()
        assertTrue(sensor.signal.isCanceled)
        owner.pause().stop().destroy()
    }

    @Test fun fragmentExecutorRegistrationDoesNotResurrectAfterDestruction() {
        val fragment = Fragment()
        val launcher = fragment.registerForAuthenticationResult(Executor { it.run() }) {
            error("Destroyed fragment received a result")
        }
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val manager = owner.get().supportFragmentManager
        manager.beginTransaction().add(fragment, "auth").commitNow()
        manager.beginTransaction().remove(fragment).commitNow()
        launcher.launch(request)
        main.idle()
        assertNull(Sensor.active)
        owner.pause().stop().destroy()
    }

    @Test fun explicitCompatRegistrationUsesExistingHandoffAndCancelsOnce() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java)
        val results = mutableListOf<CompatAuthenticationResult>()
        val launcher = owner.get().registerForAuthenticationResult(BiometricAuthRequestData(title = "Sign in")) {
            results.add(it)
        }
        assertFalse(launcher.launch())
        owner.setup()
        assertTrue(launcher.launch())
        assertFalse(launcher.launch())
        val handoff = shadowOf(owner.get()).nextStartedActivity
        assertEquals("dev.skomlach.biometric.compat.host.CompatPromptActivity", handoff.component?.className)
        launcher.cancel()
        launcher.cancel()
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), results)
        assertTrue(launcher.launch())
        owner.pause().stop().destroy()
        assertFalse(launcher.launch())
        assertEquals(1, results.size)
    }

    @Test fun compatFragmentCannotBorrowAResumedActivityWhenDetachedOrStopped() {
        val fragment = Fragment()
        val launcher = fragment.registerForAuthenticationResult(BiometricAuthRequestData()) {
            error("Inactive fragment received a result")
        }
        assertFalse(launcher.launch())
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val manager = owner.get().supportFragmentManager
        manager.beginTransaction().add(fragment, "auth")
            .setMaxLifecycle(fragment, androidx.lifecycle.Lifecycle.State.STARTED).commitNow()
        assertFalse(launcher.launch())
        manager.beginTransaction().remove(fragment).commitNow()
        assertFalse(launcher.launch())
        owner.pause().stop().destroy()
    }

    @Test fun fragmentActivityUsesTheSamePrivateHostAndCancelDuringConfigureStartsNothing() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java)
        val results = mutableListOf<CompatAuthenticationResult>()
        val launcher = owner.get().registerForAuthenticationResult(BiometricAuthRequestData()) {
            results.add(it)
        }
        owner.setup()
        assertTrue(launcher.launch { launcher.cancel() })
        assertNull(shadowOf(owner.get()).nextStartedActivity)
        assertEquals(1, results.size)
        assertTrue(launcher.launch())
        val intent = shadowOf(owner.get()).nextStartedActivity
        assertEquals("dev.skomlach.biometric.compat.host.CompatPromptActivity", intent.component?.className)
        launcher.cancel()
        assertEquals(2, results.size)
        owner.pause().stop().destroy()
    }
}
