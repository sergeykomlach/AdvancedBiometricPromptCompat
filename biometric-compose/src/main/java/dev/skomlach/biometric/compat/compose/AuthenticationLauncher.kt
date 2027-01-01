package dev.skomlach.biometric.compat.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import dev.skomlach.biometric.compat.auth.bindToOwner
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
    val activity = checkNotNull(LocalActivity.current as? ComponentActivity)
    val id = rememberSaveable { UUID.randomUUID().toString() }
    val storeOwner = checkNotNull(LocalViewModelStoreOwner.current)
    val result = rememberUpdatedState(onResult)
    val attempt = rememberUpdatedState(onAttemptFailed)
    val error = rememberUpdatedState(onSystemError)
    val supplemental = rememberUpdatedState(onSupplementalResult)
    val launcher = androidx.compose.runtime.remember(activity, storeOwner, id) {
        CompatAuthenticationLauncher(
            { attempt.value(it) },
            { code, text -> error.value(code, text) },
            { supplemental.value(it) },
            { result.value(it) }
        )
    }
    DisposableEffect(launcher) {
        val binding = launcher.bindToOwner(activity, storeOwner, id)
        onDispose { binding.close() }
    }
    return launcher
}
