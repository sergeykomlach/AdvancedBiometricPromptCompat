package dev.skomlach.biometric.compat.engine.internal.behavior

import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptDelegate
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptHost
import dev.skomlach.biometric.compat.custom.SoftwareBiometricFragmentHost
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.WeakReference

internal class BehaviorPromptDelegate(
    private val host: SoftwareBiometricPromptHost,
    private val manager: BehaviorBiometricManager
) : SoftwareBiometricPromptDelegate {
    private var controller: BehaviorCaptureController? = null
    private var pending = false
    private var stopped = false
    private val deadline = Runnable {
        if (pending) {
            pending = false
            if (host.callbacks.isPromptActive()) fail(AuthenticationFailureReason.TIMEOUT)
        }
    }

    override fun shouldInstall(): Boolean =
        shouldInstallBehaviorPrompt(
            authMode = host.builder.getBehaviorAuthMode(),
            hasController = host.rootView != null
        )

    override fun install() {
        if (stopped || pending || controller != null || host.rootView == null) return
        val account = BehaviorAccount.read(host.builder.getExtras())
            ?: return fail(AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED)
        if (host.enroll) return mount(BehaviorSource.entries)

        // Keep protected storage off the UI thread. A stalled read must not retain the host.
        pending = true
        ExecutorHelper.postDelayed(deadline, PROFILE_TIMEOUT_MS)
        val owner = WeakReference(this)
        try {
            manager.loadEnrolledSources(account) { sources -> owner.get()?.profilesReady(account, sources) }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            profilesReady(account, null)
        }
    }

    private fun profilesReady(account: String, sources: Set<BehaviorSource>?) {
        if (!pending) return
        pending = false
        ExecutorHelper.removeCallbacks(deadline)
        if (!host.callbacks.isPromptActive()) return
        when {
            sources == null -> fail(AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
            account != BehaviorAccount.read(host.builder.getExtras()) -> fail(AuthenticationFailureReason.CANCELED)
            sources.isEmpty() -> fail(AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED)
            else -> mount(sources)
        }
    }

    private fun mount(sources: Collection<BehaviorSource>) {
        val rootView = host.rootView ?: return
        val devices = BehaviorInputDevices.read(rootView.context)
        if (!devices.available) return fail(AuthenticationFailureReason.NO_HARDWARE)
        if (sources.none(devices::supports)) return fail(AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
        val capture = BehaviorCaptureController(
            rootView = rootView,
            builder = host.builder,
            enroll = host.enroll,
            sources = sources,
            onReady = { host.callbacks.onReady(host.builder.getExtras()) }
        )
        controller = capture
        val fragmentHost = host.callbacks as? SoftwareBiometricFragmentHost
        if (fragmentHost == null || !fragmentHost.mountContent(FRAGMENT_TAG,
                BehaviorCaptureFragment().also { it.controller = capture })) {
            fail(AuthenticationFailureReason.INTERNAL_ERROR)
        }
    }

    private fun fail(reason: AuthenticationFailureReason) {
        stopped = true
        host.callbacks.onFailure(AuthenticationResult(BiometricType.BIOMETRIC_BEHAVIOR, reason = reason))
    }

    override fun cancel() {
        stopped = true
        pending = false
        ExecutorHelper.removeCallbacks(deadline)
        controller?.cancel()
    }

    override fun dispose() {
        cancel()
        controller?.dispose()
        if (controller != null) {
            (host.callbacks as? SoftwareBiometricFragmentHost)?.unmountContent(FRAGMENT_TAG)
            controller = null
        }
    }

    override fun isReadyToStartAuth(): Boolean {
        return !stopped && !pending && isBehaviorPromptReady(
            authMode = host.builder.getBehaviorAuthMode(),
            hasController = host.rootView != null,
            hasPreparedPayload = controller?.consumePrepared() == true
        )
    }

    private companion object {
        const val FRAGMENT_TAG = "behavior.capture.content"
        const val PROFILE_TIMEOUT_MS = 5_000L
    }
}
