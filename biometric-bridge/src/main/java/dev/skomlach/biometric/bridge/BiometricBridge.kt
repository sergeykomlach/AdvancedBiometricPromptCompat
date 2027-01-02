package dev.skomlach.biometric.bridge

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.auth.CompatAuthenticationLauncher
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.common.network.TrustedDeadline
import dev.skomlach.common.network.TrustedTimeProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Optional native integration point for provider-specific views and stricter application policy. */
interface BiometricBridgeHost {
    fun configureBiometricPrompt(builder: BiometricPromptCompat.Builder, setup: Boolean)
}

/** Verify the current account and consume a fresh, native enrollment grant on the main thread.
 * Implementations must not block or trust a flag supplied by Dart or JavaScript. */
fun interface BiometricEnrollmentAuthorizer {
    fun authorizeBiometricEnrollment(request: BiometricAuthRequest): Boolean
}

private typealias Payload = Map<String, Any>
private fun status(value: String): Payload = mapOf("status" to value)

internal fun CompatAuthenticationResult.payload(): Payload {
    fun factors(state: String, values: Set<AuthenticationResult>) = mapOf(
        "status" to state,
        "factors" to values.map { factor ->
            buildMap {
                factor.type?.let { put("type", it.name) }
                if (state == "success") put("source", factor.source.name)
                factor.reason?.let { put("reason", it.name) }
            }
        }
    )
    return when (this) {
        is CompatAuthenticationResult.Success -> factors("success", results)
        is CompatAuthenticationResult.Error -> factors("error", results)
        is CompatAuthenticationResult.Canceled -> factors("canceled", results)
        is CompatAuthenticationResult.CustomFallbackSelected -> mapOf("status" to "fallback", "index" to index)
    }
}

/** One active operation per engine. Object identity protects against late callbacks after reuse. */
internal class PendingCall {
    private var active: Ticket? = null

    inner class Ticket(private val reply: (Payload) -> Unit) {
        private var registration: Any? = null
        private var waiting = false
        private var reattachBy: TrustedDeadline? = null
        private var held: Payload? = null

        fun bind(owner: Any) {
            registration = owner
        }

        fun suspendDelivery(): Boolean {
            if (registration == null || !canStart) return false
            waiting = true
            if (reattachBy == null) reattachBy = TrustedTimeProvider.deadline(60_000L)
            return true
        }

        fun remainingWaitMillis(): Long = reattachBy?.remainingMillis() ?: 0L

        fun resumeDelivery(owner: Any?) {
            if (!waiting || active !== this) return
            waiting = false
            if (owner !== registration || remainingWaitMillis() == 0L) return abort()
            held?.let(::finish)
        }

        var stop: (() -> Unit)? = null
        private var cancellation: ((Payload) -> Unit)? = null
        val canStart: Boolean get() = active === this && cancellation == null

        fun requestCancel(acknowledge: (Payload) -> Unit) {
            if (cancellation != null) return acknowledge(status("busy"))
            cancellation = acknowledge
            waiting = false
            if (held != null) finish(status("canceled")) else stop?.invoke()
        }

        fun finish(result: Payload) {
            if (active !== this) return
            if (waiting) {
                if (held == null) held = result
                stop = null
                return
            }
            held = null
            registration = null
            active = null
            stop = null
            val acknowledge = cancellation
            cancellation = null
            try {
                reply(if (acknowledge == null) result else status("canceled"))
            } finally {
                acknowledge?.invoke(status("canceled"))
            }
        }

        fun abort() {
            if (active !== this) return
            try {
                if (cancellation == null) requestCancel {}
            } finally {
                // Detaching a runtime cannot wait for a callback to its previous host.
                finish(status("canceled"))
            }
        }
    }

    fun begin(reply: (Payload) -> Unit): Ticket? =
        if (active != null) null else Ticket(reply).also { active = it }

    fun cancel(reply: (Payload) -> Unit) {
        val ticket = active ?: return reply(status("idle"))
        ticket.requestCancel(reply)
    }

    fun suspendDelivery(): Ticket? = active?.takeIf { it.suspendDelivery() }
    fun resumeDelivery(owner: Any?) = active?.resumeDelivery(owner)

    fun detach() { active?.abort() }
}

// Identity is confined to the Activity's retained store. A new task or runtime cannot claim it.
internal class BridgeRegistration : ViewModel()

/** Android entry point shared by Flutter and React Native. Create one instance per runtime. */
class BiometricBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = PendingCall()
    private var closed = false
    private var reattachTimeout: kotlinx.coroutines.Job? = null

    @MainThread
    fun call(host: Activity?, method: String, options: Map<*, *>, reply: (Map<String, Any>) -> Unit) {
        if (closed) return reply(status("detached"))
        if (method == "cancel") return pending.cancel(reply)
        if (method == "takeChallengeEvidence" || method == "takeContinuousEvidence") {
            if (options.isNotEmpty()) return reply(status("invalidRequest"))
            if (host !is ComponentActivity || host !is BehaviorEvidenceHost) return reply(status("unsupportedHost"))
            val ticket = pending.begin(reply) ?: return reply(status("busy"))
            val launcher = CompatAuthenticationLauncher {}
            val result = try {
                if (!launcher.canLaunch(host)) status("hostUnavailable") else {
                    val continuous = method == "takeContinuousEvidence"
                    val evidence = behaviorPayload(host.takeBehaviorEvidence(continuous), continuous)
                    if (launcher.canLaunch(host)) evidence else status("hostUnavailable")
                }
            } catch (_: RuntimeException) {
                status("error")
            } finally {
                launcher.dispose()
            }
            return ticket.finish(result)
        }
        val setup = method == "setup" || method == "setupAuthorized"
        if (!setup && method != "authenticate" && method != "capabilities") {
            return reply(status("invalidRequest"))
        }
        val request = try {
            BridgeRequest.parse(options)
        } catch (_: IllegalArgumentException) {
            return reply(status("invalidRequest"))
        }
        val ticket = pending.begin(reply) ?: return reply(status("busy"))
        if (method == "capabilities") {
            if (BiometricPromptCompat.API_ENABLED && !BiometricPromptCompat.isInitialized) {
                return ticket.finish(status("initializing"))
            }
            // A blocking OEM query may outlive the deadline. It cannot own the reply.
            val query = scope.async(Dispatchers.IO) {
                val snapshot = BiometricManagerCompat.getAuthSnapshot(request.data.biometricAuthRequest)
                mapOf("status" to "capabilities", "available" to snapshot.available,
                    "readyForUsage" to snapshot.readyForUsage, "readyForEnroll" to snapshot.readyForEnroll,
                    "routes" to snapshot.routes.map { it.source.name }.distinct())
            }
            val job = scope.launch {
                val result = try {
                    withTimeoutOrNull(10_000L) { query.await() } ?: status("timeout")
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    if (closed) throw cancel
                    status("canceled")
                } catch (_: Exception) {
                    status("error")
                } finally {
                    query.cancel()
                }
                ticket.finish(result)
            }
            ticket.stop = { query.cancel(); job.cancel() }
            return
        }
        if (host !is ComponentActivity) return ticket.finish(status("unsupportedHost"))
        val launcher = CompatAuthenticationLauncher { ticket.finish(it.payload()) }
        if (!launcher.canLaunch(host)) return ticket.finish(status("hostUnavailable"))
        ticket.bind(ViewModelProvider(host)[BridgeRegistration::class.java])
        ticket.stop = launcher::cancel
        try {
            val authorizer = host as? BiometricEnrollmentAuthorizer
            if (setup && (method == "setupAuthorized" || authorizer != null) &&
                authorizer?.authorizeBiometricEnrollment(request.data.biometricAuthRequest) != true) {
                return ticket.finish(status("authorizationRequired"))
            }
            // The host can sign out, detach or cancel while consuming its grant.
            if (!ticket.canStart) return ticket.finish(status("canceled"))
            val accepted = launcher.launch(host, request.data, setup) {
                request.applyTo(this)
                (host as? BiometricBridgeHost)?.configureBiometricPrompt(this, setup)
            }
            if (!accepted) ticket.finish(status("hostUnavailable"))
        } catch (_: RuntimeException) {
            launcher.dispose()
            ticket.finish(status("error"))
        }
    }

    /** Only for an engine that survives an Android configuration change. */
    @MainThread
    fun detachForConfigurationChange() {
        reattachTimeout?.cancel()
        val ticket = pending.suspendDelivery() ?: return detach()
        val remaining = ticket.remainingWaitMillis()
        if (remaining == 0L) return detach()
        reattachTimeout = scope.launch {
            delay(remaining)
            ticket.abort()
        }
    }

    @MainThread
    fun reattach(host: Activity?) {
        if (reattachTimeout == null) return
        reattachTimeout?.cancel()
        reattachTimeout = null
        val owner = host as? ComponentActivity
        val registration = if (owner == null || owner.isFinishing || owner.isDestroyed) null
            else ViewModelProvider(owner)[BridgeRegistration::class.java]
        pending.resumeDelivery(registration)
    }

    @MainThread
    fun detach() {
        reattachTimeout?.cancel()
        reattachTimeout = null
        pending.detach()
    }

    @MainThread
    fun close() {
        closed = true
        scope.cancel()
        detach()
    }
}
