package dev.skomlach.biometric.compose.demo

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.compose.rememberAuthenticationLauncher as rememberSystemLauncher
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.biometric.BiometricPrompt
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.biometric.compat.auth.biometricRequest
import dev.skomlach.biometric.compat.compose.rememberAuthenticationLauncher

/** Comparison demo. No input from the launching intent and no protected action. */
internal class ComposeDemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val title = stringResource(R.string.compose_demo_title)
                var status by remember { mutableIntStateOf(R.string.compose_demo_title) }
                val compat = rememberAuthenticationLauncher(
                    onAttemptFailed = { status = R.string.compose_demo_retry }
                ) { result ->
                    status = when (result) {
                        is CompatAuthenticationResult.Success -> R.string.compose_demo_success
                        is CompatAuthenticationResult.Canceled -> R.string.compose_demo_cancel
                        else -> R.string.compose_demo_failed
                    }
                }
                val system = rememberSystemLauncher { result ->
                    status = when (result) {
                        is AuthenticationResult.Success -> systemSuccessStatus(result)
                        is AuthenticationResult.Error -> when (result.errorCode) {
                            BiometricPrompt.ERROR_CANCELED, BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON -> R.string.compose_demo_cancel
                            else -> R.string.compose_demo_failed
                        }
                        else -> R.string.compose_demo_failed
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Button(onClick = {
                            status = R.string.compose_demo_waiting
                            if (!compat.launch(this@ComposeDemoActivity, biometricRequest(title = title))) {
                                status = R.string.compose_demo_failed
                            }
                        }) { Text(stringResource(R.string.compose_demo_compat)) }
                        Button(onClick = {
                            status = R.string.compose_demo_waiting
                            system.launch(AuthenticationRequest.Biometric.Builder(title)
                                .setMinStrength(AuthenticationRequest.Biometric.Strength.Class3())
                                .setIsConfirmationRequired(true).build())
                        }) { Text(stringResource(R.string.compose_demo_system)) }
                    }
                }
            }
        }
    }
}

internal fun systemSuccessStatus(result: AuthenticationResult.Success) = when (result.authType) {
    BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC -> R.string.compose_demo_success
    BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL -> R.string.compose_demo_credential
    else -> R.string.compose_demo_unknown
}
