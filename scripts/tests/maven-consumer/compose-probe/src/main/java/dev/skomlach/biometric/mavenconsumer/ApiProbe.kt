package dev.skomlach.biometric.mavenconsumer

import android.widget.LinearLayout
import android.widget.Button
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.biometric.compat.compose.rememberAuthenticationLauncher

fun LinearLayout.addApiProbe(host: FragmentActivity) {
    addView(ComposeView(host).apply {
        setContent {
            var status by remember { mutableStateOf("Launch Compose") }
            val launcher = rememberAuthenticationLauncher { result ->
                status = when (result) {
                    is CompatAuthenticationResult.Success -> "Authenticated"
                    is CompatAuthenticationResult.Canceled -> "Canceled"
                    is CompatAuthenticationResult.CustomFallbackSelected -> "Fallback"
                    is CompatAuthenticationResult.Error -> "Failed"
                }
            }
            AndroidView(factory = { Button(it) }, update = { button ->
                button.text = status
                button.setOnClickListener { launcher.launch(host) }
            })
        }
    })
}
