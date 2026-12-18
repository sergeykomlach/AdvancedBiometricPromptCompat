package dev.skomlach.biometric.compat.impl

import android.app.Application
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt as FrameworkPrompt
import android.os.CancellationSignal
import android.os.Looper
import androidx.biometric.BiometricPrompt
import dev.skomlach.biometric.compat.AuthFlowRouteCache
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.impl.dialogs.CompatFallbackHostActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE,
    shadows = [SystemPromptLifecycleTest.Sensor::class])
class SystemPromptLifecycleTest {
    // Only replace the framework sensor. AndroidX owns the real fragment and signal.
    @Implements(FrameworkPrompt::class)
    class Sensor {
        companion object {
            var current: Sensor? = null
        }

        lateinit var signal: CancellationSignal
        lateinit var callback: FrameworkPrompt.AuthenticationCallback

        @Implementation
        fun authenticate(
            cancel: CancellationSignal,
            executor: Executor,
            listener: FrameworkPrompt.AuthenticationCallback
        ) {
            signal = cancel
            callback = listener
            current = this
            cancel.setOnCancelListener {
                executor.execute { listener.onAuthenticationError(BiometricPrompt.ERROR_CANCELED, "Canceled") }
            }
        }
    }

    private val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
    private val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
        .setTitle("Auth")
    private val backend = BiometricPromptApi28Impl(builder)
    private val main = shadowOf(Looper.getMainLooper())
    private val results = mutableListOf<String>()
    private val sensor get() = checkNotNull(Sensor.current) { "No framework prompt, results=$results" }

    @Before
    fun start() {
        shadowOf(host.get().packageManager).setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        builder.beginAuthFlow(1L) {}
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val types = ReflectionHelpers.getField<AuthFlowRouteCache<Boolean, Set<BiometricType>>>(
            builder, "filteredTypeCache"
        )
        types.setPrepared(true, setOf(fingerprint))
        types.setPrepared(false, emptySet())
        ReflectionHelpers.getField<AuthFlowRouteCache<BiometricType, SelectedBiometricRoute?>>(
            builder, "selectedRouteCache"
        ).setPrepared(fingerprint, SelectedBiometricRoute(
            fingerprint, BiometricProviderType.HARDWARE, true, emptyList(), BiometricApi.BIOMETRIC_API
        ))
        backend.authenticate(object : BiometricPromptCompat.AuthenticationCallback() {
            override fun onCanceled(canceled: Set<AuthenticationResult>) {
                results += "canceled:${canceled.single().reason}"
            }

            override fun onFailed(canceled: Set<AuthenticationResult>) {
                results += "failed:${canceled.single().reason}"
            }

            override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
                super.onSucceeded(confirmed)
                results += "success"
            }
        })
        main.idle()
        assertFalse(sensor.signal.isCanceled)
    }

    @After
    fun tearDown() {
        backend.cancelAuthentication()
        builder.endAuthFlow(1L)
        host.pause().stop().destroy()
        Sensor.current = null
    }

    private fun assertFinished(expected: String) {
        main.idle()
        backend.cancelAuthentication()
        assertEquals(listOf(expected), results)
        assertFalse(ShadowLog.getLogs().any { it.msg.contains("BiometricFragment not found") })
        assertFalse(sensor.signal.isCanceled)
    }

    @Test fun negativeButtonDoesNotCancelAnAlreadyDismissedPrompt() {
        sensor.callback.onAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Cancel")
        assertFinished("canceled:${AuthenticationFailureReason.CANCELED_BY_USER}")
    }

    @Test fun timeoutDoesNotCancelAnAlreadyDismissedPrompt() {
        sensor.callback.onAuthenticationError(BiometricPrompt.ERROR_TIMEOUT, "Timeout")
        assertFinished("failed:${AuthenticationFailureReason.TIMEOUT}")
    }

    @Test fun successDoesNotCancelTheCompletedSensor() {
        sensor.callback.onAuthenticationSucceeded(null)
        assertFinished("success")
    }

    @Test fun mismatchKeepsTheSensorCancelableByTheClient() {
        sensor.callback.onAuthenticationFailed()
        main.idle()
        assertFalse(sensor.signal.isCanceled)
        backend.cancelAuthentication()
        main.idle()
        assertTrue(sensor.signal.isCanceled)
        assertTrue(results.isEmpty())
    }

    @Test fun lateErrorFromPausedAttemptCannotReleaseTheReplacement() {
        val oldCallback = ReflectionHelpers.getField<BiometricPrompt.AuthenticationCallback>(
            backend, "systemAuthCallback"
        )
        val previous = sensor.signal
        backend.pauseAuth()
        main.idle()
        assertTrue(previous.isCanceled)
        backend.startAuth()
        main.idle()
        val replacement = sensor.signal
        assertNotSame(previous, replacement)
        assertFalse(replacement.isCanceled)

        oldCallback.onAuthenticationError(BiometricPrompt.ERROR_TIMEOUT, "Late timeout")
        main.idle()
        assertTrue(results.isEmpty())
        assertFalse(replacement.isCanceled)
        backend.cancelAuthentication()
        assertTrue(replacement.isCanceled)
    }
}
