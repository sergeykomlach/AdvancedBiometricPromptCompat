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
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthException
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricAuthSnapshot
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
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
private val requestDispatcher = Dispatchers.IO.limitedParallelism(1)

internal fun Fragment.bindBiometricRequests(
    buttons: LinearLayout,
    isRegister: Boolean,
    isInitialized: () -> Boolean = { BiometricPromptCompat.isInitialized },
    readRequests: () -> List<BiometricAuthRequest> = { BiometricPromptCompat.getAvailableAuthRequests() },
    onLoaded: () -> Unit
) {
    val owner = viewLifecycleOwner
    val refresh = Channel<Unit>(Channel.CONFLATED)
    // Release the Activity's registrations synchronously, even if a vendor call is still running.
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
                ) refresh.trySend(Unit)
            }
        }

        override fun onResume(owner: LifecycleOwner) {
            observer = buttons.viewTreeObserver.also { it.addOnWindowFocusChangeListener(focus) }
            val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            try {
                ContextCompat.registerReceiver(buttons.context, usbChanges, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            } catch (_: SecurityException) {
                // Window focus and resume still recheck USB on restricted devices.
            }
            refresh.trySend(Unit)
        }

        override fun onPause(owner: LifecycleOwner) {
            // Android merges a view's pre-attachment observer into the window's observer.
            val current = observer?.takeIf { it.isAlive } ?: buttons.viewTreeObserver
            current.removeOnWindowFocusChangeListener(focus)
            observer = null
            if (registered) {
                buttons.context.unregisterReceiver(usbChanges)
                registered = false
            }
        }

        override fun onDestroy(owner: LifecycleOwner) {
            refresh.close()
        }
    })

    owner.lifecycleScope.launch {
        var displayed: List<BiometricAuthRequest>? = null
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            for (signal in refresh) {
                if (displayed == null) buttons.showRequestStatus(R.string.initialization_in_progress)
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
                    buttons.showRequestStatus(error) {
                        displayed = null
                        refresh.trySend(Unit)
                    }
                } else {
                    updateBiometricButtons(buttons, requests, isRegister)
                }
                if (requests != null && displayed == null) onLoaded()
                displayed = requests
            }
        }
    }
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
        button.setOnClickListener {
            val preferences = SharedPreferenceProvider.getPreferences("app_settings")
            startBiometric(
                request,
                preferences.getBoolean("silent", false),
                preferences.getBoolean("crypto", false),
                preferences.getBoolean("allowDeviceCredentials", true),
                isRegister
            )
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
    viewLifecycleOwner.lifecycleScope.launch {
        val (snapshot, canUseCredentials) = withContext(Dispatchers.IO) {
            val snapshot = BiometricManagerCompat.getAuthSnapshot(biometricAuthRequest)
            val canUseCredentials = allowCredentials &&
                    biometricAuthRequest.provider != BiometricProviderType.SOFTWARE &&
                    BiometricManagerCompat.isDeviceSecureAvailable()
            snapshot to canUseCredentials
        }
        if (!isResumed) return@launch
        startBiometric(biometricAuthRequest, silentAuth, crypto, canUseCredentials, isRegister, snapshot)
    }
}

private fun Fragment.startBiometric(
    biometricAuthRequest: BiometricAuthRequest,
    silentAuth: Boolean,
    crypto: Boolean,
    allowCredentials: Boolean,
    isRegister: Boolean,
    authSnapshot: BiometricAuthSnapshot
) {
    BiometricLoggerImpl.e("CheckBiometric.start() for $biometricAuthRequest isRegister=$isRegister")
    if (isRegister) {
        val readyForEnroll = authSnapshot.readyForEnroll
        if (!readyForEnroll && !allowCredentials) {
            showAlertDialog(
                requireActivity(),
                biometricUnavailableMessage(
                    authSnapshot,
                    forEnroll = true,
                    context = requireActivity()
                )
            )
            return
        }
    } else {
        val readyForUsage = authSnapshot.readyForUsage
        if (!readyForUsage && !allowCredentials) {
//        if (!BiometricManagerCompat.hasPermissionsGranted(biometricAuthRequest))
//            showAlertDialog(
//                requireActivity(),
//                "No permissions for ${biometricAuthRequest.api}/${biometricAuthRequest.type}",
//
//                )
//        else
            showAlertDialog(
                requireActivity(),
                biometricUnavailableMessage(
                    authSnapshot,
                    forEnroll = false,
                    context = requireActivity()
                )
            )
            return
        }
    }
    val start = System.currentTimeMillis()
    val test = if (crypto) cryptoTests.getOrPut(biometricAuthRequest) {
        CryptoTest(testString.toByteArray(Charsets.UTF_8))
    } else null

    val biometricPromptCompat = BiometricPromptCompat.Builder(
        biometricAuthRequest,
        requireActivity()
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


    val owner = viewLifecycleOwner
    val lifecycle = owner.lifecycle
    val cancelOnDestroy = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            biometricPromptCompat.cancelAuthentication()
        }
    }
    lifecycle.addObserver(cancelOnDestroy)
    val callback = object : BiometricPromptCompat.AuthenticationCallback() {
        private fun canUpdateUi() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        private fun finish(): Boolean {
            lifecycle.removeObserver(cancelOnDestroy)
            return canUpdateUi()
        }

        override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
            if (!finish()) return
            super.onSucceeded(confirmed)
            owner.lifecycleScope.launch {
                val encrypt = test?.type == BiometricCryptographyPurpose.ENCRYPT
                val result = test?.let {
                    withContext(Dispatchers.IO) {
                        if (encrypt) CryptographyManager.encryptData(it.byteArray, confirmed)
                        else CryptographyManager.decryptData(it.byteArray, confirmed)
                    }
                }
                if (!canUpdateUi()) return@launch
                val cryptoText = if (result != null && cryptoTests[biometricAuthRequest] === test) {
                    cryptoTests[biometricAuthRequest] = if (encrypt) {
                        CryptoTest(result.data, result.initializationVector, BiometricCryptographyPurpose.DECRYPT)
                    } else CryptoTest(testString.toByteArray(Charsets.UTF_8))
                    getString(
                        if (encrypt) R.string.crypto_encryption_result else R.string.crypto_decryption_result,
                        String(result.data, Charsets.UTF_8)
                    )
                } else getString(R.string.crypto_disabled)
                Toast.makeText(
                    AndroidContext.appContext.getFixedContext(),
                    getString(R.string.biometric_demo_success, confirmed.toString(), cryptoText),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        override fun onCanceled(canceled: Set<AuthenticationResult>) {
            BiometricLoggerImpl.e("CheckBiometric.onCanceled() $canceled")
            if (!finish()) return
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
            if (!finish()) return
            val reason = canceled.firstOrNull()?.reason
            try {
                when (reason) {
                    AuthenticationFailureReason.NO_HARDWARE -> showAlertDialog(
                        requireActivity(),
                        this@startBiometric.getString(
                            R.string.biometric_demo_no_hardware,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED -> showAlertDialog(
                        requireActivity(),
                        this@startBiometric.getString(
                            R.string.biometric_demo_not_enrolled,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.LOCKED_OUT -> showAlertDialog(
                        requireActivity(),
                        this@startBiometric.getString(
                            R.string.biometric_demo_temp_lockout,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE -> showAlertDialog(
                        requireActivity(),
                        this@startBiometric.getString(
                            R.string.biometric_demo_perm_lockout,
                            "${biometricAuthRequest.api}/${biometricAuthRequest.type}"
                        ),
                    )

                    else -> showAlertDialog(
                        requireActivity(),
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
