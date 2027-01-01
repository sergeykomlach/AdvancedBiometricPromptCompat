package dev.skomlach.biometric.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import java.util.concurrent.atomic.AtomicInteger

internal val ViewModelStoreOwner.demoRoutes get() = ViewModelProvider(this)[DemoRoutes::class.java]

internal fun BiometricAuthRequest.demoRequest(
    title: String, subtitle: String, description: String, silent: Boolean, credentials: Boolean
) = BiometricAuthRequestData(
    title = title, subtitle = subtitle, description = description, enableSilent = silent,
    biometricAuthRequest = this,
    allowDeviceCredentialsFallback = allowsCredentials(credentials)
)

/** Keep the operation identity across rotation without retaining an Activity or a callback. */
internal class DemoRoutes : ViewModel() {
    private companion object { val sequence = AtomicInteger() }

    var requests = emptyList<BiometricAuthRequest>()
        private set
    var version = sequence.incrementAndGet()
        private set
    private var settings: PromptSettings? = null
    private var prepared: BiometricAuthRequest? = null

    fun replace(next: List<BiometricAuthRequest>) {
        if (requests == next) return
        requests = next
        invalidate()
    }

    fun syncSettings(next: PromptSettings) {
        if (settings != null && settings != next) invalidate()
        settings = next
    }

    fun invalidate() {
        prepared = null
        version = sequence.incrementAndGet()
    }

    fun prepare(request: BiometricAuthRequest, options: PromptSettings) {
        prepared = request.takeIf { it in requests && options == settings && !options.crypto }
    }

    fun consume(request: BiometricAuthRequest, options: PromptSettings): Boolean {
        val expected = prepared
        prepared = null
        return expected == request && settings == options
    }

    fun clearPrepared() { prepared = null }
}
