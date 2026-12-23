/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project: https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.app.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.skomlach.biometric.app.BuildConfig
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthException
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricAuthSnapshot
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.app.allowsCredentials
import dev.skomlach.biometric.app.demoRoutes
import dev.skomlach.biometric.app.demoSettings
import dev.skomlach.biometric.app.promptSettings
import dev.skomlach.biometric.compat.crypto.CryptographyManager
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.contextprovider.getFixedContext
import dev.skomlach.common.storage.SharedPreferenceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.skomlach.biometric.compat.R as BiometricR

private val testString = "Test data"
private val cryptoTests = HashMap<BiometricAuthRequest, CryptoTest>()

private const val INITIALIZATION_TIMEOUT_MS = 15_000L
private const val REQUEST_READ_TIMEOUT_MS = 5_000L
// A timed-out OEM read can ignore cancellation. Leave room for a retry while
// bounding the number of blocked calls across all demo screens.
private val requestDispatcher = Dispatchers.IO.limitedParallelism(2)

/** Own the asynchronous status read and the native prompt as one operation across
 * the dashboard and its setup dialog. A late callback may only retire its own ticket. */
internal class DemoPromptGate : ViewModel() {
    val pending = MutableLiveData(false)
    private var active: Ticket? = null

    fun begin(owner: LifecycleOwner): Ticket? {
        if (active != null || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val ticket = Ticket(owner)
        active = ticket
        owner.lifecycle.addObserver(ticket)
        pending.value = true
        return ticket
    }

    inner class Ticket(val owner: LifecycleOwner) : DefaultLifecycleObserver {
        val current get() = active === this
        private var cancelPrompt: (() -> Unit)? = null

        fun bindPrompt(cancel: () -> Unit) {
            check(current && cancelPrompt == null)
            cancelPrompt = cancel
        }

        // Success owns the ticket until the asynchronous crypto step finishes.
        fun claimResult(): Boolean {
            if (!current || cancelPrompt == null) return false
            cancelPrompt = null
            return true
        }

        fun finish(): Boolean {
            if (!current) return false
            cancelPrompt = null
            owner.lifecycle.removeObserver(this)
            active = null
            pending.value = false
            return true
        }

        override fun onDestroy(owner: LifecycleOwner) {
            val cancel = cancelPrompt
            if (finish()) cancel?.invoke()
        }
    }
}

private val FragmentActivity.promptGate get() = ViewModelProvider(this)[DemoPromptGate::class.java]

internal fun Collection<AuthenticationResult>.demoFactors(success: Boolean): String = joinToString { factor ->
    listOfNotNull(factor.type, factor.reason, factor.source.takeIf { success }).joinToString(" ")
}


internal fun Fragment.bindBiometricRequests(
    buttons: LinearLayout,
    isRegister: Boolean,
    isInitialized: () -> Boolean = { BiometricPromptCompat.isInitialized },
    readRequests: () -> List<BiometricAuthRequest> = { BiometricPromptCompat.getAvailableAuthRequests() },
    onLoaded: () -> Unit
) {
    requireActivity().promptGate.pending.observe(viewLifecycleOwner) { busy ->
        for (index in 0 until buttons.childCount) {
            val button = buttons.getChildAt(index)
            if (button.tag is BiometricAuthRequest) button.isEnabled = !busy
        }
    }
    viewLifecycleOwner.observeBiometricRequests(buttons, isInitialized, readRequests,
        onLoading = { buttons.showRequestStatus(R.string.initialization_in_progress) },
        onError = { error, retry -> buttons.showRequestStatus(error, retry) },
        onRequests = { updateBiometricButtons(buttons, it, isRegister) },
        onHardwareChanged = requireActivity().demoRoutes::invalidate,
        onLoaded = onLoaded
    )
}

internal fun LifecycleOwner.observeBiometricRequests(
    anchor: View,
    isInitialized: () -> Boolean = { BiometricPromptCompat.isInitialized },
    readRequests: () -> List<BiometricAuthRequest> = { BiometricPromptCompat.getAvailableAuthRequests() },
    onLoading: () -> Unit,
    onError: (Int, () -> Unit) -> Unit,
    onRequests: (List<BiometricAuthRequest>) -> Unit,
    onHardwareChanged: () -> Unit,
    onLoaded: () -> Unit
): () -> Unit {
    val owner = this
    val refresh = Channel<Unit>(Channel.CONFLATED)
    // Activity dashboards retain results through pause. Keep their USB invalidation signal
    // until destroy. Discovery itself and all Fragment view registrations stay resume-only.
    owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        private var registered = false
        private var observer: ViewTreeObserver? = null
        private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            // Quick Settings can take window focus without pausing the activity.
            if (focused) refresh.trySend(Unit)
        }
        private val usbChanges = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Only a refresh signal. The provider verifies device identity and policy.
                if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                    intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED
                ) {
                    // A different reader may expose exactly the same selectors.
                    onHardwareChanged()
                    refresh.trySend(Unit)
                }
            }
        }

        override fun onResume(owner: LifecycleOwner) {
            observer = anchor.viewTreeObserver.also { it.addOnWindowFocusChangeListener(focus) }
            if (!registered) registerUsbChanges()
            refresh.trySend(Unit)
        }

        private fun registerUsbChanges() {
            val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            try {
                ContextCompat.registerReceiver(anchor.context, usbChanges, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            } catch (_: SecurityException) {
                // Window focus and resume still recheck USB on restricted devices.
            }
        }

        override fun onPause(owner: LifecycleOwner) {
            // Android merges a view's pre-attachment observer into the window's observer.
            val current = observer?.takeIf { it.isAlive } ?: anchor.viewTreeObserver
            current.removeOnWindowFocusChangeListener(focus)
            observer = null
            if (owner !is FragmentActivity) unregisterUsbChanges()
        }

        private fun unregisterUsbChanges() {
            if (registered) {
                anchor.context.unregisterReceiver(usbChanges)
                registered = false
            }
        }

        override fun onDestroy(owner: LifecycleOwner) {
            unregisterUsbChanges()
            refresh.close()
        }
    })

    owner.lifecycleScope.launch {
        var displayed: List<BiometricAuthRequest>? = null
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            for (signal in refresh) {
                if (displayed == null) onLoading()
                var error = BiometricR.string.biometriccompat_long_init_error
                val requests = try {
                    owner.loadRequests(refresh, isInitialized, readRequests)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = BiometricR.string.biometriccompat_api_disabled_error
                    null
                }
                if (requests != null && requests == displayed) continue
                if (requests.isNullOrEmpty()) {
                    refresh.tryReceive()
                    if (requests != null) error = BiometricR.string.biometriccompat_api_disabled_error
                    onError(error) {
                        displayed = null
                        refresh.trySend(Unit)
                    }
                } else {
                    onRequests(requests)
                }
                if (requests != null && displayed == null) {
                    onLoaded()
                    if (BuildConfig.VERIFY_DEMO_PROVIDERS) launch(Dispatchers.IO) {
                        // Local QA only. Record registry IDs and enrollment routing, never user/profile data.
                        val software = BiometricProviderType.SOFTWARE
                        val ids = BiometricType.entries.flatMap { type ->
                            LegacyBiometric.getAvailableBiometricModules(type, software).map { it.tag() }
                        }.distinct().sorted()
                        val voice = LegacyBiometric.getSelectedBiometricModule(
                            BiometricType.BIOMETRIC_VOICE, software, enroll = true
                        )
                        android.util.Log.i("DemoProviders", "registered=$ids voiceForSetup=${voice?.tag()}")
                    }
                }
                displayed = requests
            }
        }
    }
    return { refresh.trySend(Unit) }
}

private suspend fun LifecycleOwner.loadRequests(
    refresh: Channel<Unit>,
    isInitialized: () -> Boolean,
    readRequests: () -> List<BiometricAuthRequest>
): List<BiometricAuthRequest>? {
    withTimeoutOrNull(INITIALIZATION_TIMEOUT_MS) {
        // Check promptly during normal startup, then back off for slow vendor services.
        var interval = 25L
        while (!isInitialized()) {
            delay(interval)
            if (interval < 100L) interval++
        }
    } ?: return null

    // Slow startup must not consume the read budget. Refreshes share a single read deadline.
    return withTimeoutOrNull(REQUEST_READ_TIMEOUT_MS) {
        refresh.tryReceive()
        var requests: List<BiometricAuthRequest>
        do {
            // A synchronous OEM call may ignore cancellation. Bound the UI wait independently.
            val read = lifecycleScope.async(requestDispatcher) { readRequests() }
            try {
                requests = read.await()
            } finally {
                read.cancel()
            }
        } while (refresh.tryReceive().isSuccess)
        requests
    }
}

private fun LinearLayout.showRequestStatus(message: Int, retry: (() -> Unit)? = null) {
    removeAllViews()
    addView(TextView(context).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setText(message)
    })
    if (retry != null) addView(Button(context).apply {
        setText(R.string.retry_biometric_check)
        setOnClickListener { retry() }
    })
}

private fun Fragment.updateBiometricButtons(
    buttons: LinearLayout,
    requests: List<BiometricAuthRequest>,
    isRegister: Boolean
) {
    // Requests are sorted. Keep surviving buttons attached to preserve keyboard and accessibility focus.
    for (index in buttons.childCount - 1 downTo 0) {
        val request = buttons.getChildAt(index).tag as? BiometricAuthRequest
        if (request == null || request !in requests) buttons.removeViewAt(index)
    }
    requests.forEachIndexed { index, request ->
        if (buttons.getChildAt(index)?.tag == request) return@forEachIndexed
        val button = layoutInflater.inflate(R.layout.button, buttons, false) as Button
        button.tag = request
        button.text = "${request.api}/${request.type}"
        button.isEnabled = requireActivity().promptGate.pending.value != true
        button.setOnClickListener {
            val options = demoSettings.promptSettings()
            requireActivity().startDemoPrompt(viewLifecycleOwner, request, options.silent, options.crypto,
                options.credentials, isRegister, isCurrent = {
                    button.isAttachedToWindow && button.hasWindowFocus() && options == demoSettings.promptSettings()
                })
        }
        buttons.addView(button, index)
    }
}

internal fun Fragment.bindDeviceCredentials(checkbox: CheckBox) {
    viewLifecycleOwner.lifecycleScope.launch {
        val preferences = SharedPreferenceProvider.getPreferences("app_settings")
        val deviceSecure = withContext(Dispatchers.IO) {
            !preferences.contains("allowDeviceCredentials") &&
                    BiometricManagerCompat.isDeviceSecureAvailable()
        }
        checkbox.setOnCheckedChangeListener(null)
        checkbox.isChecked = preferences.getBoolean("allowDeviceCredentials", deviceSecure)
        checkbox.setOnCheckedChangeListener { _, checked ->
            preferences.edit().putBoolean("allowDeviceCredentials", checked).apply()
        }
    }
}

fun Fragment.startBiometric(
    biometricAuthRequest: BiometricAuthRequest,
    silentAuth: Boolean,
    crypto: Boolean,
    allowCredentials: Boolean,
    isRegister: Boolean
) {
    requireActivity().startDemoPrompt(viewLifecycleOwner, biometricAuthRequest, silentAuth, crypto, allowCredentials, isRegister)
}

internal fun FragmentActivity.startDemoPrompt(
    owner: LifecycleOwner,
    biometricAuthRequest: BiometricAuthRequest,
    silentAuth: Boolean,
    crypto: Boolean,
    allowCredentials: Boolean,
    isRegister: Boolean,
    isCurrent: () -> Boolean = { true },
    onPrepared: ((Boolean) -> Unit)? = null,
    onFinished: (String) -> Unit = {}
) {
    val ticket = promptGate.begin(owner) ?: return onFinished("busy")
    val routes = demoRoutes
    val version = routes.version
    fun sameRoute() = routes.version == version
    fun finish(status: String) {
        if (ticket.finish()) onFinished(status)
    }
    fun canPresent() = ticket.current && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !isFinishing && !isDestroyed && sameRoute() && isCurrent()

    fun failed(status: String) {
        if (!canPresent()) return finish("canceled")
        showAlertDialog(this, getString(if (status == "timeout") BiometricR.string.biometriccompat_long_init_error
            else R.string.unexpected_error_happens))
        finish(status)
    }
    owner.lifecycleScope.launch {
        val query = owner.lifecycleScope.async(requestDispatcher) {
            val snapshot = BiometricManagerCompat.getAuthSnapshot(biometricAuthRequest)
            val credentials = biometricAuthRequest.allowsCredentials(allowCredentials) &&
                    BiometricManagerCompat.isDeviceSecureAvailable()
            snapshot to credentials
        }
        val (snapshot, credentials) = try {
            withTimeoutOrNull(REQUEST_READ_TIMEOUT_MS) { query.await() } ?: return@launch failed("timeout")
        } catch (e: CancellationException) {
            finish("canceled")
            throw e
        } catch (_: Exception) {
            return@launch failed("error")
        } finally {
            query.cancel()
        }
        if (!canPresent()) return@launch finish("canceled")
        val ready = if (isRegister) snapshot.readyForEnroll else snapshot.readyForUsage
        if (!ready && !credentials) {
            showAlertDialog(this@startDemoPrompt, biometricUnavailableMessage(snapshot, isRegister, this@startDemoPrompt))
            return@launch finish("unavailable")
        }
        if (onPrepared != null && !crypto && !isRegister) {
            if (ticket.finish()) onPrepared(credentials)
        } else {
            try {
                startBiometric(biometricAuthRequest, silentAuth, crypto, credentials, isRegister,
                    ticket, ::sameRoute, ::finish)
            } catch (_: RuntimeException) {
                failed("error")
            }
        }
    }
}

private fun FragmentActivity.startBiometric(
    biometricAuthRequest: BiometricAuthRequest,
    silentAuth: Boolean,
    crypto: Boolean,
    allowCredentials: Boolean,
    isRegister: Boolean,
    ticket: DemoPromptGate.Ticket,
    sameRoute: () -> Boolean,
    onFinished: (String) -> Unit
) {
    BiometricLoggerImpl.e("CheckBiometric.start() for $biometricAuthRequest isRegister=$isRegister")
    val test = if (crypto) cryptoTests.getOrPut(biometricAuthRequest) {
        CryptoTest(testString.toByteArray(Charsets.UTF_8))
    } else null

    val biometricPromptCompat = BiometricPromptCompat.Builder(
        biometricAuthRequest,
        this@startBiometric
    )
        .setTitle(getString(R.string.biometric_demo_title))
        .setSubtitle(getString(R.string.biometric_demo_subtitle))
        .setDescription(getString(R.string.biometric_demo_description))
        .apply {
            setNegativeButtonText(getString(R.string.biometric_demo_cancel))
            setDeviceCredentialFallbackAllowed(allowCredentials)
        }
        .also {
            if (test != null) {
                it.setCryptographyPurpose(
                    BiometricCryptographyPurpose(
                        test.type,
                        test.vector
                    )
                )
            }
            if (silentAuth) {
                it.enableSilentAuth()
            }
        }
        .build()


    val owner = ticket.owner
    ticket.bindPrompt(biometricPromptCompat::cancelAuthentication)
    val callback = object : BiometricPromptCompat.AuthenticationCallback() {
        private fun canUpdateUi() = sameRoute() &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        private fun acceptResult(status: String?): Boolean {
            if (!ticket.claimResult()) return false
            if (status != null) onFinished(status)
            else if (!canUpdateUi()) onFinished("canceled")
            return canUpdateUi()
        }

        override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
            if (!acceptResult(null)) return
            super.onSucceeded(confirmed)
            owner.lifecycleScope.launch {
                val encrypt = test?.type == BiometricCryptographyPurpose.ENCRYPT
                val result = if (test == null) null else try {
                    withContext(Dispatchers.IO) {
                        if (encrypt) CryptographyManager.encryptData(test.byteArray, confirmed)
                        else CryptographyManager.decryptData(test.byteArray, confirmed)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!canUpdateUi()) return@launch onFinished("canceled")
                val cryptoText = if (test != null && result != null && cryptoTests[biometricAuthRequest] === test) {
                    cryptoTests[biometricAuthRequest] = if (encrypt) {
                        CryptoTest(result.data, result.initializationVector, BiometricCryptographyPurpose.DECRYPT)
                    } else CryptoTest(testString.toByteArray(Charsets.UTF_8))
                    getString(
                        if (encrypt) R.string.crypto_encryption_result else R.string.crypto_decryption_result,
                        String(result.data, Charsets.UTF_8)
                    )
                } else if (test == null) getString(R.string.crypto_disabled) else {
                    onFinished("cryptoError")
                    showAlertDialog(this@startBiometric, getString(R.string.unexpected_error_happens))
                    return@launch
                }
                val detail = confirmed.demoFactors(success = true)
                onFinished("success · $detail")
                Toast.makeText(
                    AndroidContext.appContext.getFixedContext(),
                    getString(R.string.biometric_demo_success, detail, cryptoText),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        override fun onCanceled(canceled: Set<AuthenticationResult>) {
            BiometricLoggerImpl.e("CheckBiometric.onCanceled() $canceled")
            if (!acceptResult("canceled")) return
            Toast.makeText(
                AndroidContext.appContext.getFixedContext(),
                this@startBiometric.getString(
                    R.string.biometric_demo_canceled,
                    canceled.toString()
                ),
                Toast.LENGTH_SHORT
            ).show()
        }

        override fun onFailed(canceled: Set<AuthenticationResult>) {
            BiometricLoggerImpl.e(
                BiometricAuthException(canceled.toString()),
                "CheckBiometric.onFailed()"
            )
            if (!acceptResult("error")) return
            val reason = canceled.firstOrNull()?.reason
            try {
                when (reason) {
                    AuthenticationFailureReason.NO_HARDWARE -> showAlertDialog(
                        this@startBiometric,
                        this@startBiometric.getString(
                            R.string.biometric_demo_no_hardware,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED -> showAlertDialog(
                        this@startBiometric,
                        this@startBiometric.getString(
                            R.string.biometric_demo_not_enrolled,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.LOCKED_OUT -> showAlertDialog(
                        this@startBiometric,
                        this@startBiometric.getString(
                            R.string.biometric_demo_temp_lockout,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE -> showAlertDialog(
                        this@startBiometric,
                        this@startBiometric.getString(
                            R.string.biometric_demo_perm_lockout,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    else -> showAlertDialog(
                        this@startBiometric,
                        this@startBiometric.getString(
                            R.string.biometric_demo_failure,
                            canceled.toString()
                        )
                    )
                }
            } catch (ignore: Throwable) {
                Toast.makeText(
                    AndroidContext.appContext.getFixedContext(),
                    this@startBiometric.getString(
                        R.string.biometric_demo_failure,
                        canceled.toString()
                    ),
                    Toast.LENGTH_LONG
                )
                    .show()
            }
        }

        override fun onUIOpened() {
            BiometricLoggerImpl.e("CheckBiometric.onUIOpened()")
            if (!canUpdateUi()) return
            Toast.makeText(
                AndroidContext.appContext.getFixedContext(),
                this@startBiometric.getString(R.string.biometric_demo_ui_opened),
                Toast.LENGTH_SHORT
            ).show()
        }

        override fun onUIClosed() {
            acceptResult("canceled")
            BiometricLoggerImpl.e("CheckBiometric.onUIClosed()")
            if (!canUpdateUi()) return
            Toast.makeText(
                AndroidContext.appContext.getFixedContext(),
                this@startBiometric.getString(R.string.biometric_demo_ui_closed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    if (isRegister) {
        biometricPromptCompat.setupBiometric(callback)


        Toast.makeText(
            AndroidContext.appContext.getFixedContext(),
            this@startBiometric.getString(
                R.string.biometric_demo_start_setup,
                biometricAuthRequest.api.toString(),
                biometricAuthRequest.type.toString()
            ),
            Toast.LENGTH_SHORT
        ).show()
    } else {
        biometricPromptCompat.authenticate(callback)


        Toast.makeText(
            AndroidContext.appContext.getFixedContext(),
            this@startBiometric.getString(
                R.string.biometric_demo_start_authenticate,
                biometricAuthRequest.api.toString(),
                biometricAuthRequest.type.toString()
            ),
            Toast.LENGTH_SHORT
        ).show()
    }
}

private fun biometricUnavailableMessage(
    authSnapshot: BiometricAuthSnapshot,
    forEnroll: Boolean,
    context: Context
): String {
    val biometricAuthRequest = authSnapshot.request
    val state = authSnapshot.state
    val route = "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
    return when {
        !state.hardwareDetected ->
            context.getString(R.string.biometric_demo_no_hardware, route)

        !forEnroll && !state.enrolled ->
            context.getString(R.string.biometric_demo_not_enrolled, route)

        state.lockedOut ->
            context.getString(R.string.biometric_demo_temp_lockout, route)

        state.permanentlyLocked ->
            context.getString(R.string.biometric_demo_perm_lockout, route)

        else -> context.getString(R.string.biometric_demo_unexpected_error_state, route)
    }
}

private fun showAlertDialog(context: Context, msg: String) {
    AlertDialog.Builder(context, androidx.appcompat.R.style.ThemeOverlay_AppCompat_Dialog_Alert)
        .setTitle(context.getString(R.string.biometric_demo_error_title))
        .setMessage(msg)
        .setNegativeButton(android.R.string.cancel, null).show()
}

data class CryptoTest(
    val byteArray: ByteArray,
    val vector: ByteArray? = null,
    val type: Int = BiometricCryptographyPurpose.ENCRYPT,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as CryptoTest

        if (!byteArray.contentEquals(other.byteArray)) return false
        if (vector != null) {
            if (other.vector == null) return false
            if (!vector.contentEquals(other.vector)) return false
        } else if (other.vector != null) return false
        return type == other.type
    }

    override fun hashCode(): Int {
        var result = byteArray.contentHashCode()
        result = 31 * result + (vector?.contentHashCode() ?: 0)
        result = 31 * result + type
        return result
    }
}
