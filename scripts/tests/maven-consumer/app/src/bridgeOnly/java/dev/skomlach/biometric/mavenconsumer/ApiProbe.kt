package dev.skomlach.biometric.mavenconsumer

import android.widget.LinearLayout
import android.widget.Button
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.skomlach.biometric.bridge.BiometricBridge

internal fun LinearLayout.addApiProbe(host: MainActivity) {
    val bridge = BiometricBridge()
    host.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = bridge.close()
    })
    addView(Button(host).apply {
        text = "Launch bridge"
        setOnClickListener {
            bridge.call(host, "authenticate", emptyMap<String, Any>()) { result ->
                if (!host.isDestroyed) text = result["status"].toString()
            }
        }
    })
}
