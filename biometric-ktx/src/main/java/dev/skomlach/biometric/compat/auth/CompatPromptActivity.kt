package dev.skomlach.biometric.compat.auth

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import java.lang.ref.WeakReference
import java.util.UUID

/** Single-use process-local transfer. Only the random lookup key crosses the Activity boundary. */
internal class CompatPromptHandoff {
    private val key = UUID.randomUUID().toString()
    private var callback: BiometricPromptCompat.AuthenticationCallback? = null
    private var initiator: WeakReference<ComponentActivity>? = null
    private var start: ((FragmentActivity) -> Unit)? = null
    private var activity: CompatPromptActivity? = null
    private var prompt: BiometricPromptCompat? = null
    private val timeout = Runnable { fail() }

    fun open(
        owner: ComponentActivity,
        result: BiometricPromptCompat.AuthenticationCallback,
        launch: (FragmentActivity) -> Unit
    ) {
        callback = result
        if (pending != null) {
            fail(AuthenticationFailureReason.BIOMETRIC_ALREADY_STARTED)
            return
        }
        initiator = WeakReference(owner)
        start = launch
        pending = this
        main.postDelayed(timeout, 10_000L)
        owner.startActivity(Intent(owner, CompatPromptActivity::class.java).putExtra(EXTRA, key))
    }

    fun resume(host: CompatPromptActivity) {
        val launch = start ?: return
        if (activity !== host) return
        val owner = initiator?.get()
        initiator = null
        if (owner == null || owner.isDestroyed || owner.isFinishing || owner.taskId != host.taskId) {
            cancel()
            return
        }
        main.removeCallbacks(timeout)
        start = null
        try {
            launch(host)
        } catch (failure: RuntimeException) {
            if (callback == null) throw failure
            fail()
        }
    }

    fun bind(value: BiometricPromptCompat) {
        prompt = value
    }

    private fun fail(reason: AuthenticationFailureReason = AuthenticationFailureReason.INTERNAL_ERROR) {
        val target = callback ?: return
        val active = prompt
        close()
        active?.cancelAuthentication()
        target.onFailed(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = reason)))
    }

    fun cancel() {
        val target = callback ?: return
        val active = prompt
        if (active == null) {
            // No native flow was started. Retire the intent before the caller can relaunch.
            close()
            target.onCanceled(emptySet())
        } else {
            active.cancelAuthentication()
        }
    }

    fun close() {
        main.removeCallbacks(timeout)
        if (pending === this) pending = null
        start = null
        initiator = null
        callback = null
        prompt = null
        val host = activity
        activity = null
        if (host != null && !host.isFinishing && !host.isDestroyed) host.finish()
    }

    companion object {
        private const val EXTRA = "dev.skomlach.biometric.compat.HANDOFF"
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private var pending: CompatPromptHandoff? = null

        fun claim(host: CompatPromptActivity): CompatPromptHandoff? {
            val request = pending ?: return null
            if (host.intent.getStringExtra(EXTRA) != request.key) return null
            pending = null
            request.activity = host
            return request
        }
    }
}

internal class CompatPromptActivity : FragmentActivity() {
    private var handoff: CompatPromptHandoff? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handoff = CompatPromptHandoff.claim(this)
        if (handoff == null) finish()
    }

    override fun onResumeFragments() {
        super.onResumeFragments()
        if (!isFinishing) handoff?.resume(this)
    }

    override fun onDestroy() {
        handoff?.cancel()
        handoff = null
        super.onDestroy()
    }
}
