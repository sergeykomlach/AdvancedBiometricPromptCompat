package dev.skomlach.biometric.app.signature

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.*
import dev.skomlach.biometric.compat.crypto.CryptographyManager
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorBiometricManager
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorSample
import dev.skomlach.common.misc.ExecutorHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal object SignatureSystemPolicy {
    private val systemTypes = setOf(BiometricType.BIOMETRIC_ANY, BiometricType.BIOMETRIC_FINGERPRINT,
        BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_IRIS)

    fun builder(activity: FragmentActivity): BiometricPromptCompat.Builder = BiometricPromptCompat.Builder(
        BiometricAuthRequest.default().withApi(BiometricApi.BIOMETRIC_API)
            .withProvider(BiometricProviderType.HARDWARE).withType(BiometricType.BIOMETRIC_ANY)
            .withConfirmation(BiometricConfirmation.ANY), activity)
        .setBiometricTrustPolicy(BiometricTrustPolicy(BiometricTrustLevel.SYSTEM_BIOMETRIC, false))
        .setDeviceCredentialFallbackAllowed(false)
        .setCryptographyPurpose(BiometricCryptographyPurpose(BiometricCryptographyPurpose.ENCRYPT))
        .setCryptoFallbackAllowed(false)
        .setTitle(activity.getString(R.string.signature_system_title))
        .setSubtitle(activity.getString(R.string.signature_system_prompt))
        .setNegativeButtonText(activity.getString(R.string.signature_system_cancel))

    fun confirmOperation(results: Set<AuthenticationResult>): SystemBiometricOutcome {
        if (results.isEmpty() || results.any {
                it.reason != null || it.type !in systemTypes ||
                    it.cryptoSecurityLevel != CryptoSecurityLevel.HARDWARE_BACKED ||
                    it.cryptoObject?.cryptoSecurityLevel != CryptoSecurityLevel.HARDWARE_BACKED
            }
        ) return SystemBiometricOutcome.FAILED

        // The system route returns the same Keystore cipher it passed to the prompt.
        val confirmation = CryptographyManager.encryptData("Confirm signature demo".encodeToByteArray(), results)
        return if (confirmation != null) SystemBiometricOutcome.SUCCEEDED else SystemBiometricOutcome.FAILED
    }
}

internal class SystemBiometricClient(private val activity: FragmentActivity) {
    fun authenticate(result: (SystemBiometricOutcome) -> Unit): AutoCloseable {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            result(SystemBiometricOutcome.FAILED)
            return AutoCloseable {}
        }
        val builder = SignatureSystemPolicy.builder(activity)
        val closed = AtomicBoolean(false)
        val terminal = AtomicBoolean(false)
        var prompt: BiometricPromptCompat? = null
        var cryptoJob: Job? = null
        val handle = AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                cryptoJob?.cancel()
                prompt?.cancelAuthentication()
                builder.release()
            }
        }
        fun deliver(outcome: SystemBiometricOutcome) {
            if (!closed.get() && terminal.compareAndSet(false, true)) result(outcome)
        }
        try {
            val created = builder.build().also { prompt = it }
            created.authenticate(object : BiometricPromptCompat.AuthenticationCallback() {
                override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
                    if (closed.get() || !terminal.compareAndSet(false, true)) return
                    val results = confirmed.toSet()
                    cryptoJob = activity.lifecycleScope.launch {
                        val outcome = withContext(Dispatchers.IO) { SignatureSystemPolicy.confirmOperation(results) }
                        if (!closed.get()) result(outcome)
                    }
                }

                override fun onFailed(canceled: Set<AuthenticationResult>) = deliver(SystemBiometricOutcome.FAILED)
                override fun onCanceled(canceled: Set<AuthenticationResult>) = deliver(SystemBiometricOutcome.CANCELED)
            })
        } catch (_: Exception) { handle.close(); throw IllegalStateException("System biometric unavailable") }
        return handle
    }
}

/** Compatibility observations are intentionally evaluated outside the system authorization request. */
internal class BehaviorSignalClient(context: Context,
    private val manager: AbstractSoftwareBiometricManager = BehaviorBiometricManager(context.applicationContext),
    private val dispatchBackground: (Runnable) -> Unit = ExecutorHelper::startOnBackground
) {
    fun evaluate(sample: BehaviorSample, result: (SupplementalBiometricOutcome) -> Unit): AutoCloseable {
        val signal = CancellationSignal()
        val closed = AtomicBoolean(false)
        val terminal = AtomicBoolean(false)
        fun deliver(outcome: SupplementalBiometricOutcome) {
            if (!closed.get() && terminal.compareAndSet(false, true)) result(outcome)
        }
        dispatchBackground(Runnable {
            if (closed.get()) return@Runnable
            val stride = 6
            val points = FloatArray(sample.strokePoints.size * stride)
            sample.strokePoints.forEachIndexed { index, point ->
                val offset = index * stride
                points[offset] = point.x
                points[offset + 1] = point.y
                points[offset + 2] = point.timestampMs.toFloat()
                points[offset + 3] = point.pressure ?: -1f
                points[offset + 4] = point.size ?: -1f
                points[offset + 5] = point.strokeId.toFloat()
            }
            val extras = Bundle().apply {
                putString(BehaviorSample.EXTRA_BEHAVIOR_MODE, "SIGNATURE")
                putFloatArray(BehaviorSample.EXTRA_BEHAVIOR_POINTS, points)
                putInt(BehaviorSample.EXTRA_BEHAVIOR_POINTS_STRIDE, stride)
            }
            try {
                if (closed.get()) return@Runnable
                manager.authenticate(null, 0, signal, object : AbstractSoftwareBiometricManager.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: AbstractSoftwareBiometricManager.AuthenticationResult?) =
                        deliver(if (result != null) SupplementalBiometricOutcome.MATCHED else SupplementalBiometricOutcome.UNAVAILABLE)
                    override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) = deliver(
                        if (errMsgId == AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED)
                            SupplementalBiometricOutcome.NOT_MATCHED else SupplementalBiometricOutcome.UNAVAILABLE)
                    override fun onAuthenticationCancelled() = deliver(SupplementalBiometricOutcome.UNAVAILABLE)
                }, Handler(Looper.getMainLooper()), extras)
            } catch (_: Exception) {
                signal.cancel()
                ExecutorHelper.post { deliver(SupplementalBiometricOutcome.UNAVAILABLE) }
            } finally {
                // Manager parses synchronously into its own value objects. Do not retain raw extras in core/Builder.
                extras.clear()
                points.fill(0f)
            }
        })
        return AutoCloseable { if (closed.compareAndSet(false, true)) signal.cancel() }
    }
}
