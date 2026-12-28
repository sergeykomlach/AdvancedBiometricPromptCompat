package dev.skomlach.biometric.compat.impl

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.MainThread
import androidx.biometric.BiometricPrompt
import androidx.biometric.CancellationHelper
import androidx.biometric.internal.BiometricFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.WeakReference

/** Keeps the AndroidX-internal fallback in one adapter; authentication never depends on lookup. */
@SuppressLint("RestrictedApi")
@MainThread
internal class AndroidXPromptCancellation(
    private val fragmentManager: FragmentManager,
    prompt: BiometricPrompt,
    private val ownsSession: () -> Boolean
) {
    private val cancellation = PromptCancellation<BiometricFragment>(
        cancelPrompt = prompt::cancelAuthentication,
        cancelFragment = CancellationHelper::forceCancel,
        onError = { BiometricLoggerImpl.e(it, "AndroidXPromptCancellation") }
    )
    private var observing = false
    private var closed = false
    private val observer = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentPreAttached(fm: FragmentManager, fragment: Fragment, context: Context) {
            capture(fragment)
        }
    }

    fun observe() {
        if (closed || observing || !ownsSession()) return
        fragmentManager.registerFragmentLifecycleCallbacks(observer, false)
        observing = true
        // AndroidX can reuse a fragment from the preceding completed attempt.
        fragmentManager.fragments.forEach(::capture)
    }

    private fun capture(fragment: Fragment) {
        if (!closed && ownsSession() && fragment is BiometricFragment) {
            cancellation.capture(fragment)
        }
        // Do not clear on detach: the retained reference is the cancellation fallback.
    }

    fun pendingDismissal(): PendingDismissal? =
        fragmentManager.fragments.firstOrNull { it is BiometricFragment }?.let {
            PendingDismissal(fragmentManager, it)
        }

    /** AndroidX can deliver an old cancellation to a new client until the old fragment detaches. */
    class PendingDismissal(
        private val manager: FragmentManager,
        previous: Fragment
    ) : FragmentManager.FragmentLifecycleCallbacks() {
        private val previous = WeakReference(previous)
        private val pending = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
        private var resume: (() -> Unit)? = null

        fun schedule(timeoutMillis: Long, onTimeout: () -> Unit, onReady: () -> Unit) {
            if (resume != null) return
            resume = onReady
            if (previous.get()?.isAdded != true) {
                dispatch()
                return
            }
            manager.registerFragmentLifecycleCallbacks(this, false)
            pending.schedule(timeoutMillis) {
                cancel()
                onTimeout()
            }
        }

        override fun onFragmentDetached(fm: FragmentManager, f: Fragment) {
            if (f === previous.get()) dispatch()
        }

        private fun dispatch() {
            manager.unregisterFragmentLifecycleCallbacks(this)
            // A new prompt can commit transactions only after this transaction finishes.
            pending.schedule(0L) { resume?.invoke() }
        }

        fun cancel() {
            manager.unregisterFragmentLifecycleCallbacks(this)
            pending.cancel()
            resume = null
        }
    }

    /** AndroidX dismisses its own fragment after a terminal result. */
    @JvmSynthetic
    fun finish() {
        if (closed) return
        closed = true
        if (observing) fragmentManager.unregisterFragmentLifecycleCallbacks(observer)
        observing = false
    }

    fun cancel() {
        if (closed) return
        try {
            finish()
        } finally {
            cancellation.cancel()
        }
    }
}
