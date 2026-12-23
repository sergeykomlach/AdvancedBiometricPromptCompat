package dev.skomlach.biometric.app

import android.content.Intent
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.skomlach.biometric.app.utils.observeBiometricRequests
import dev.skomlach.biometric.app.utils.startDemoPrompt
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import dev.skomlach.common.device.DeviceInfo
import dev.skomlach.common.device.DeviceInfoManager
import dev.skomlach.common.network.Connection
import dev.skomlach.common.network.NetworkApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DemoSetting(val key: String, val label: String, val checked: Boolean)

internal data class DemoState(
    val device: String,
    val message: String,
    val result: String,
    val pending: Boolean,
    val settings: List<DemoSetting>,
    val actions: Map<String, String>,
    val requests: List<BiometricAuthRequest>,
    val version: Int
)

internal val BiometricAuthRequest.key get() = "$api/$type/$provider/$confirmation"

internal fun BiometricAuthRequest.demoRequest(
    title: String, subtitle: String, description: String, silent: Boolean, credentials: Boolean
) = BiometricAuthRequestData(
    title = title, subtitle = subtitle, description = description, enableSilent = silent,
    biometricAuthRequest = this,
    allowDeviceCredentialsFallback = allowsCredentials(credentials)
)

/** Sample-only controls shared by Compose, Flutter and React Native. */
internal class MobileDemo(
    private val host: FragmentActivity,
    private val render: (DemoState) -> Unit
) : DefaultLifecycleObserver, Connection.NetworkListener {
    private val settings = demoSettings
    private val labels = mapOf(
        "checkboxFullscreen" to R.string.fullscreen,
        "checkboxWindowSecure" to R.string.window_secured,
        "silent" to R.string.silent_auth_no_ui,
        "crypto" to R.string.crypto_data_encryption,
        "allowDeviceCredentials" to R.string.allow_device_credentials
    )
    private val reports = DemoReports(host)
    private var device = host.getString(R.string.no_data)
    private var secure = false
    private var credentialCheck: Job? = null
    private val routes = host.demoRoutes.also { it.syncSettings(settings.promptSettings()) }
    private var message = host.getString(R.string.initialization_in_progress)
    private var active: ((BiometricAuthRequestData?) -> Unit)? = null
    private var result = ""
    private val refresh = host.observeBiometricRequests(
        host.window.decorView,
        onLoading = { message = host.getString(R.string.initialization_in_progress); update() },
        onError = { error, _ -> showRoutes(emptyList(), host.getString(error)) },
        onHardwareChanged = {
            routes.invalidate()
            result = ""
            if (host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) update()
        },
        onRequests = { showRoutes(it, "") },
        onLoaded = ::loadDevice
    )

    init {
        host.lifecycle.addObserver(this)
        host.observeDemoSettings { key ->
            if (key == null || key in labels) {
                routes.syncSettings(settings.promptSettings())
                result = ""
                updateWindow()
                update()
            }
        }
        Connection.addNetworkListener(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        updateWindow()
        update()
        credentialCheck?.cancel()
        credentialCheck = host.lifecycleScope.launch {
            secure = withContext(Dispatchers.IO) {
                try {
                    BiometricManagerCompat.isDeviceSecureAvailable()
                } catch (_: SecurityException) {
                    false
                }
            }
            update()
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        routes.clearPrepared()
        credentialCheck?.cancel()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        Connection.removeNetworkListener(this)
        active?.invoke(null)
        active = null
    }

    override fun networkChanged(isConnected: Boolean) {
        host.lifecycleScope.launch { loadDevice() }
    }

    private fun loadDevice() {
        DeviceInfoManager.getDeviceInfo(object : DeviceInfoManager.OnDeviceInfoListener {
            override fun onReady(deviceInfo: DeviceInfo?) {
                if (host.isDestroyed) return
                device = host.getString(R.string.network_status, NetworkApi.hasInternet().toString(), deviceInfo.toString())
                update()
            }
        })
    }

    private fun enabled(key: String) = settings.getBoolean(key, key == "allowDeviceCredentials" && secure)

    private fun updateWindow() {
        val window = host.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled("checkboxFullscreen")) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else controller.show(WindowInsetsCompat.Type.systemBars())
        if (enabled("checkboxWindowSecure")) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun showRoutes(requests: List<BiometricAuthRequest>, status: String) {
        routes.replace(requests)
        result = ""
        message = status
        update()
    }


    private fun update() {
        if (host.isDestroyed || host.isFinishing) return
        render(DemoState(
            device, message, result, active != null,
            settings = labels.map { (key, label) -> DemoSetting(key, host.getString(label), enabled(key)) },
            actions = mapOf(
                "signature" to host.getString(R.string.signature_system_title),
                "setup" to host.getString(R.string.dialog),
                "cancel" to host.getString(R.string.signature_system_cancel),
                "pending" to host.getString(R.string.please_wait),
                "logs" to host.getString(R.string.send_logs),
                "scan" to host.getString(R.string.looking_for_apis),
                "refresh" to host.getString(R.string.retry_biometric_check)
            ),
            requests = if (message.isEmpty()) routes.requests else emptyList(), version = routes.version
        ))
    }

    private fun canAct() = !host.isDestroyed && !host.isFinishing && active == null &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !host.supportFragmentManager.isStateSaved

    /** Read options on Android at the point of use, never from a previous JS/Dart render. */
    fun prepare(key: String, reply: (BiometricAuthRequestData?) -> Unit) {
        val version = routes.version
        val request = routes.requests.singleOrNull { it.key == key }
        if (request == null || message.isNotEmpty() || !canAct()) return reply(null)
        routes.clearPrepared()
        val options = settings.promptSettings()
        active = reply
        result = ""
        update()
        fun complete(status: String, data: BiometricAuthRequestData? = null) {
            if (active !== reply) return
            active = null
            val current = version == routes.version
            if (current && data != null) routes.prepare(request, options)
            result = if (current) status else ""
            update()
            reply(data.takeIf { current })
        }
        host.startDemoPrompt(host, request, options.silent, options.crypto, options.credentials, false,
            isCurrent = { settings.promptSettings() == options && active === reply },
            onPrepared = { credentials ->
                complete("", request.demoRequest(
                    host.getString(R.string.biometric_demo_title),
                    host.getString(R.string.biometric_demo_subtitle),
                    host.getString(R.string.biometric_demo_description),
                    options.silent, credentials
                ))
            },
            onFinished = { complete(it) }
        )
    }

    fun perform(action: String, value: String = ""): Boolean {
        if (host.isDestroyed || host.isFinishing) return false
        if (action == "state") {
            update()
            return true
        }
        if (!canAct()) return false
        result = ""
        when (action) {
            "refresh" -> { refresh(); loadDevice() }
            "signature" -> host.startActivity(Intent(host, SignatureActivity::class.java))
            "setup" -> {
                if (host.supportFragmentManager.findFragmentByTag("setup") != null) return false
                AppCompactBaseDialogFragment().showNow(host.supportFragmentManager, "setup")
            }
            "logs" -> reports.sendLogs()
            "scan" -> reports.scan()
            "toggle" -> {
                if (value !in labels) return false
                settings.edit().putBoolean(value, !enabled(value)).apply()
            }
            else -> return false
        }
        update()
        return true
    }
}
