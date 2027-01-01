package dev.skomlach.biometric.compat.host

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.MainThread
import androidx.annotation.RestrictTo
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import java.lang.ref.WeakReference
import java.util.UUID

/** Single-use process-local transfer. Only the random lookup key crosses the Activity boundary. */
@MainThread
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
class AuthenticationSession {
    private val key = UUID.randomUUID().toString()
    private var callback: BiometricPromptCompat.AuthenticationCallback? = null
    private var initiator: WeakReference<ComponentActivity>? = null
    private var taskId = -1
    private var start: ((FragmentActivity) -> Unit)? = null
    private var activity: CompatPromptActivity? = null
    private var prompt: BiometricPromptCompat? = null
    private val timeout = Runnable { fail() }

    private var secure = false

    /** A fresh builder is configured once. An input owned by the caller must stay in its window. */
    fun launch(
        owner: ComponentActivity,
        result: BiometricPromptCompat.AuthenticationCallback,
        setup: Boolean,
        prepare: (FragmentActivity) -> BiometricPromptCompat.Builder
    ) {
        callback = result
        val builder = (owner as? FragmentActivity)?.let(prepare)
        if (closed) return
        if (owner.isFinishing || owner.isDestroyed ||
            !owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        ) {
            result.onCanceled(emptySet())
            return
        }
        if (builder != null && (builder.isSilentAuthEnabled() ||
                builder.getBehaviorTypingView() != null || builder.getBehaviorSignatureContainer() != null ||
                owner is CompatPromptActivity)
        ) {
            runPrompt(builder, setup, result)
        } else if (builder != null) {
            open(owner, result) { host ->
                builder.attachPromptHost(host)
                runPrompt(builder, setup, result)
            }
        } else {
            open(owner, result) { host -> runPrompt(prepare(host), setup, result) }
        }
    }

    private fun runPrompt(
        builder: BiometricPromptCompat.Builder,
        setup: Boolean,
        result: BiometricPromptCompat.AuthenticationCallback
    ) {
        if (closed) return
        val current = builder.build()
        prompt = current
        if (setup) current.setupBiometric(result) else current.authenticate(result)
    }

    internal fun open(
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
        taskId = owner.taskId
        secure = owner.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        start = launch
        pending = this
        main.postDelayed(timeout, 10_000L)
        try {
            owner.startActivity(Intent(owner, CompatPromptActivity::class.java).putExtra(EXTRA, key))
        } catch (failure: RuntimeException) {
            close()
            throw failure
        }
    }

    internal fun resume(host: CompatPromptActivity) {
        val launch = start ?: return
        if (activity !== host) return
        val owner = initiator?.get()
        initiator = null
        if (owner == null || owner.isFinishing || taskId != host.taskId ||
            (owner.isDestroyed && !owner.isChangingConfigurations)
        ) {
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

    internal fun hostDestroyed(host: CompatPromptActivity) {
        if (activity === host && start != null) cancel()
    }

    private fun fail(reason: AuthenticationFailureReason = AuthenticationFailureReason.INTERNAL_ERROR) {
        val target = callback ?: return
        val active = prompt
        close()
        active?.cancelAuthentication()
        target.onFailed(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = reason)))
    }

    fun cancel() {
        val active = prompt
        if (active == null) {
            val target = callback
            // No native flow was started. Retire the intent before the caller can relaunch.
            close()
            target?.onCanceled(emptySet())
        } else {
            active.cancelAuthentication()
        }
    }

    private var closed = false

    fun close() {
        closed = true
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
        private var pending: AuthenticationSession? = null

        internal fun claim(host: CompatPromptActivity): AuthenticationSession? {
            val request = pending ?: return null
            if (request.activity != null || host.intent.getStringExtra(EXTRA) != request.key) return null
            request.activity = host
            if (request.secure) host.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            return request
        }
    }
}

internal class CompatPromptActivity : FragmentActivity() {
    private var session: AuthenticationSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = AuthenticationSession.claim(this)
        if (session == null) {
            finish()
            return
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                session?.cancel()
            }
        })
    }

    override fun onResumeFragments() {
        super.onResumeFragments()
        if (!isFinishing) session?.resume(this)
    }

    override fun onDestroy() {
        // The core's lifecycle observer owns cancellation after start. Do not report this as Back.
        session?.hostDestroyed(this)
        session = null
        super.onDestroy()
    }
}
