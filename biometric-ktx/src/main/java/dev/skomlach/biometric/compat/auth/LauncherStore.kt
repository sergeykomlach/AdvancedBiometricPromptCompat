package dev.skomlach.biometric.compat.auth

import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.annotation.RestrictTo
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SupplementalBiometricResult
import java.lang.ref.WeakReference

internal enum class PendingBinding { WAITING, CANCEL_REQUESTED }

/** Only the operation and one undelivered result survive a configuration change. */
internal class Listener(
    val result: (CompatAuthenticationResult) -> Unit,
    val attempt: (BiometricType) -> Unit,
    val error: (Int, CharSequence) -> Unit,
    val supplemental: (SupplementalBiometricResult) -> Unit
)

internal class LauncherSlot {
    var listener: Listener? = null
    var binding: Any? = null
    private var pending: CompatAuthenticationResult? = null
    val hasResult get() = pending != null
    var resumed = false
    val launcher = CompatAuthenticationLauncher(
        { listener?.attempt?.invoke(it) },
        { code, text -> listener?.error?.invoke(code, text) },
        { listener?.supplemental?.invoke(it) },
        ::deliver
    )

    fun deliver(result: CompatAuthenticationResult) {
        val target = listener
        if (target == null || !resumed) pending = result else target.result(result)
    }

    fun cancel() {
        if (hasResult) pending = CompatAuthenticationResult.Canceled(emptySet()) else launcher.cancel()
    }

    fun dispose() {
        binding = null
        listener = null
        pending = null
        launcher.dispose()
    }

    fun attach(target: Listener) {
        listener = target
        resumed = true
        val result = pending ?: return
        pending = null
        target.result(result)
    }
}

internal class LauncherStore : ViewModel() {
    private val slots = mutableMapOf<String, LauncherSlot>()
    fun obtain(id: String) = slots[id]?.takeIf { it.launcher.isConnected() }
        ?: LauncherSlot().also { slots[id] = it }

    // Just like Activity Result registration, order is stable within this owner only.
    private var registrationOwner = WeakReference<Lifecycle>(null)
    private var next = 0

    fun registrationId(owner: LifecycleOwner): String {
        if (registrationOwner.get() !== owner.lifecycle) {
            registrationOwner = WeakReference(owner.lifecycle)
            next = 0
        }
        return "registered:${next++}"
    }

    fun release(id: String) {
        slots.remove(id)?.dispose()
    }

    fun releaseIfUnbound(id: String) {
        if (slots[id]?.binding == null) release(id)
    }

    override fun onCleared() {
        slots.keys.toList().forEach(::release)
    }
}

/** Shared by Activity, Fragment and Compose registrations. The caller must register consistently. */
@MainThread
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
fun CompatAuthenticationLauncher.bindToOwner(
    owner: LifecycleOwner,
    storeOwner: ViewModelStoreOwner,
    key: String? = null
): AutoCloseable {
    val lifecycle = owner.lifecycle
    check(lifecycle.currentState != Lifecycle.State.DESTROYED)
    pendingBinding = PendingBinding.WAITING
    val binding = object : DefaultLifecycleObserver, AutoCloseable {
        private var store: LauncherStore? = null
        private var id: String? = null
        private val listener = callbacks()
        private val token = registration

        override fun onCreate(owner: LifecycleOwner) {
            // A Fragment can register before onAttach.
            val retained = ViewModelProvider(storeOwner)[LauncherStore::class.java]
            val slotId = key ?: retained.registrationId(owner)
            val canceled = pendingBinding == PendingBinding.CANCEL_REQUESTED
            pendingBinding = null
            if (!isConnected()) {
                // Disposed before creation. A different owner may already have claimed this key.
                retained.releaseIfUnbound(slotId)
                return
            }
            store = retained
            id = slotId
            val target = retained.obtain(slotId)
            slot = target
            target.listener = null
            target.binding = token
            target.resumed = false
            // Revoke the previous operation before onResume can deliver a retained success.
            if (canceled) target.cancel()
        }

        override fun onStart(owner: LifecycleOwner) {
            if (isConnected()) slot?.listener = listener
        }

        // A translucent prompt pauses its caller. Deliver only once that caller can launch again.
        override fun onResume(owner: LifecycleOwner) {
            if (isConnected()) slot?.attach(listener)
        }

        override fun onPause(owner: LifecycleOwner) {
            if (isConnected()) slot?.resumed = false
        }

        override fun onStop(owner: LifecycleOwner) {
            slot?.let { if (it.listener === listener) it.listener = null }
        }

        override fun onDestroy(owner: LifecycleOwner) = close()

        override fun close() {
            lifecycle.removeObserver(this)
            val target = slot
            slot = null
            val replacing = when (owner) {
                is ComponentActivity -> owner.isChangingConfigurations
                is Fragment -> owner.activity?.isChangingConfigurations == true && !owner.isRemoving
                else -> false
            }
            if (target?.binding === token) {
                target.binding = null
                target.listener = null
                if (!replacing) id?.let { store?.release(it) }
            }
            store = null
            disconnect()
        }
    }
    lifecycle.addObserver(binding)
    return binding
}
