package dev.skomlach.biometric.compat.compose

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SupplementalBiometricResult
import dev.skomlach.biometric.compat.auth.CompatAuthenticationLauncher
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import java.util.UUID

/** For AndroidX AuthenticationRequest on a plain ComponentActivity use the exported
 * androidx.biometric.compose.rememberAuthenticationLauncher. This adapter owns compat prompts. */
@Composable
fun rememberAuthenticationLauncher(
    onAttemptFailed: (BiometricType) -> Unit = {},
    onSystemError: (Int, CharSequence) -> Unit = { _, _ -> },
    onSupplementalResult: (SupplementalBiometricResult) -> Unit = {},
    onResult: (CompatAuthenticationResult) -> Unit
): CompatAuthenticationLauncher {
    val activity = checkNotNull(LocalActivity.current)
    val id = rememberSaveable { UUID.randomUUID().toString() }
    val store = viewModel<LauncherStore> { LauncherStore() }
    val slot = androidx.compose.runtime.remember(store, id) { store.obtain(id) }
    val result = rememberUpdatedState(onResult)
    val attempt = rememberUpdatedState(onAttemptFailed)
    val error = rememberUpdatedState(onSystemError)
    val supplemental = rememberUpdatedState(onSupplementalResult)
    DisposableEffect(activity, slot) {
        val listener = Listener(
            { result.value(it) }, { attempt.value(it) }, { code, text -> error.value(code, text) },
            { supplemental.value(it) }
        )
        slot.attach(listener)
        onDispose {
            if (slot.listener === listener) {
                slot.listener = null
                if (!activity.isChangingConfigurations) store.release(id)
            }
        }
    }
    return slot.launcher
}

internal class Listener(
    val result: (CompatAuthenticationResult) -> Unit,
    val attempt: (BiometricType) -> Unit,
    val error: (Int, CharSequence) -> Unit,
    val supplemental: (SupplementalBiometricResult) -> Unit
)

internal class LauncherSlot {
    var listener: Listener? = null
    private var pending: CompatAuthenticationResult? = null
    val launcher = CompatAuthenticationLauncher(
        { listener?.attempt?.invoke(it) },
        { code, text -> listener?.error?.invoke(code, text) },
        { listener?.supplemental?.invoke(it) },
        ::deliver
    )

    fun deliver(result: CompatAuthenticationResult) {
        val target = listener
        if (target == null) pending = result else target.result(result)
    }

    fun attach(target: Listener) {
        listener = target
        val result = pending ?: return
        pending = null
        target.result(result)
    }
}

internal class LauncherStore : ViewModel() {
    private val slots = mutableMapOf<String, LauncherSlot>()
    fun obtain(id: String) = slots.getOrPut(id) { LauncherSlot() }

    fun release(id: String) {
        slots.remove(id)?.launcher?.dispose()
    }

    override fun onCleared() {
        slots.keys.toList().forEach(::release)
    }
}
