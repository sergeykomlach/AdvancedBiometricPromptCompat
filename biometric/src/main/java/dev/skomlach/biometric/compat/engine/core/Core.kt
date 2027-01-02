/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

package dev.skomlach.biometric.compat.engine.core

import android.os.Bundle
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.crypto.AppFlowDecryption
import dev.skomlach.biometric.compat.crypto.BiometricCryptoObjectHelper
import dev.skomlach.biometric.compat.crypto.requiresAppFlowDecryption
import dev.skomlach.biometric.compat.hasSinglePrimitive
import dev.skomlach.biometric.compat.matchesPrimitive
import dev.skomlach.biometric.compat.prepareAuthenticationCrypto
import dev.skomlach.biometric.compat.CryptoSecurityLevel
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.StatusAuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.onStatus
import dev.skomlach.biometric.compat.engine.core.interfaces.onTerminalFailure
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.misc.ExecutorHelper
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicReference


object Core {

    private class ActiveRequest(
        val signal: CancellationSignal,
        val consumer: AtomicReference<AuthenticationListener?>,
        private val onProviderRetired: ((AuthenticationListener) -> Unit)?
    ) {
        fun cancel() {
            if (consumer.get() != null) {
                // Give asynchronous providers time to report their terminal cleanup result.
                ExecutorHelper.startOnBackground(Runnable { consumer.set(null) }, 3_000L)
            }
            cancelSignal(signal)
        }

        fun takeRetirementCallback(): (() -> Unit)? {
            val listener = consumer.getAndSet(null) ?: return null
            return onProviderRetired?.let { notify -> { notify(listener) } }
        }
    }

    private val cancellationSignals =
        Collections.synchronizedMap(HashMap<BiometricModule, ActiveRequest>())
    // Values deliberately contain no module/signal references, including after local teardown.
    private val requestOwners = WeakHashMap<BiometricModule, ModuleRequestOwner>()
    private val reprintModuleHashMap = Collections.synchronizedMap(HashMap<Int, BiometricModule>())
    fun cleanModules() {
        try {
            synchronized(reprintModuleHashMap) { reprintModuleHashMap.clear() }
            val requests = synchronized(cancellationSignals) {
                requestOwners.values.forEach { it.supersede() }
                requestOwners.clear()
                cancellationSignals.toMap()
            }
            requests.forEach { (module, request) -> cancelAuthentication(module, request.signal) }
        } catch (e: Throwable) {
            BiometricLoggerImpl.e(e)
        }
    }


    fun registerModule(module: BiometricModule?) {
        try {
            if (module == null) return
            val tag = module.tag()
            if (reprintModuleHashMap.containsKey(tag)) {
                return
            }
            if (module.isHardwarePresent) {
                registerSelectedModule(module)
            }
        } catch (e: Throwable) {
            BiometricLoggerImpl.e(e)
        }
    }

    internal fun registerSelectedModule(module: BiometricModule) {
        val tag = module.tag()
        synchronized(reprintModuleHashMap) {
            if (!reprintModuleHashMap.containsKey(tag)) reprintModuleHashMap[tag] = module
        }
    }

    val isLockOut: Boolean
        get() {
            try {

                val modules = synchronized(reprintModuleHashMap) { reprintModuleHashMap.values.toList() }
                for (module in modules) {
                    if (module.getModuleState().lockedOut) {
                        return true
                    }
                }
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
            return false
        }
    val isHardwareDetected: Boolean
        get() {
            try {

                val modules = synchronized(reprintModuleHashMap) { reprintModuleHashMap.values.toList() }
                for (module in modules) {
                    if (module.getModuleState().hardwarePresent) return true
                }
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
            return false
        }


    val hasEnrolled: Boolean
        get() {
            try {

                val modules = synchronized(reprintModuleHashMap) { reprintModuleHashMap.values.toList() }
                for (module in modules) {
                    if (module.getModuleState().enrolled) return true
                }
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
            return false
        }
    /**
     * Start an authentication request.
     *
     * @param listener         The listener to be notified.
     * @param restartPredicate The predicate that determines whether to restart or not.
     */
    /**
     * Start a fingerprint authentication request.
     *
     *
     * Equivalent to calling [.authenticate] with
     * [RestartPredicatesImpl.defaultPredicate]
     *
     * @param listener The listener that will be notified of authentication events.
     */

    @JvmOverloads
    fun authenticate(
        purpose: BiometricCryptographyPurpose?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate? = RestartPredicatesImpl.defaultPredicate(),
        allowCryptoFallback: Boolean = false
    ) = authenticateSelected(purpose, listener, restartPredicate, allowCryptoFallback)

    internal fun authenticateSelected(
        purpose: BiometricCryptographyPurpose?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate? = RestartPredicatesImpl.defaultPredicate(),
        allowCryptoFallback: Boolean = false,
        selectedModules: List<BiometricModule>? = null,
        softwareExtras: Bundle? = null,
        appFlowDecryption: AppFlowDecryption? = null,
        dispatchCryptoPreparation: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
        isActive: () -> Boolean = { true },
        canStart: () -> Boolean = { true }
    ) {
        val ownedPurpose = purpose?.copy(initVector = purpose.initVector?.copyOf())
        // Legacy has already reserved these exact routes. Keep them until startRequest
        // can report retirement instead of dropping an entry through a second registry lookup.
        val modules = selectedModules ?: synchronized(reprintModuleHashMap) { reprintModuleHashMap.values.toList() }
        for (module in modules) {
            if (!isActive() || !canStart()) return
            if (ownedPurpose == null) {
                startRequest(null, module, listener, restartPredicate, isActive = isActive, canStart = canStart,
                    selectedRoute = selectedModules != null, softwareExtras = softwareExtras)
            } else {
                val keyName = "BiometricModule${module.tag()}"
                startRequest(null, module, listener, restartPredicate, isActive, keyName,
                    canStart = canStart, dispatchCryptoPreparation = dispatchCryptoPreparation, softwareExtras = softwareExtras,
                    selectedRoute = selectedModules != null) {
                    val appFlow = !module.isUserAuthCanByUsedWithCrypto ||
                        ownedPurpose.requiresAppFlowDecryption(appFlowDecryption)
                    if (appFlow) {
                        check(allowCryptoFallback) { "This operation requires biometric-bound cryptography" }
                        BiometricCryptoObjectHelper.prepareAppFlowCryptoObject(
                            keyName, ownedPurpose, appFlowDecryption?.legacyRecord
                        )
                    } else {
                        BiometricCryptoObjectHelper.prepareBiometricCryptoObject(keyName, ownedPurpose)
                    }
                }
            }
        }
    }

    fun authenticate(
        biometricCryptoObject: BiometricCryptoObject?,
        module: BiometricModule,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?
    ) {
        startRequest(biometricCryptoObject, module, listener, restartPredicate)
    }

    private fun startRequest(
        crypto: BiometricCryptoObject?,
        module: BiometricModule,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?,
        isActive: () -> Boolean = { true },
        cryptoKeyName: String? = null,
        selectedRoute: Boolean = false,
        softwareExtras: Bundle? = null,
        canStart: () -> Boolean = { true },
        dispatchCryptoPreparation: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
        prepare: (() -> BiometricCryptoObject)? = null
    ) {
        val signal = CancellationSignal()
        val owner = ModuleRequestOwner()
        val consumer = AtomicReference(listener)
        val runtime = (module as? SoftwareBiometricModule)?.runtime
        fun ownsRequest() = owner.isCurrent() && !signal.isCanceled && runtime?.isRetired != true && isActive()
        val onProviderRetired: ((AuthenticationListener) -> Unit)? = if (runtime != null) {
            { retiredConsumer ->
                if (isActive()) retiredConsumer.onCanceled(module.tag(), AuthenticationFailureReason.CANCELED, null)
            }
        } else null
        val request = ActiveRequest(signal, consumer, onProviderRetired)
        val (admitted, previous) = synchronized(cancellationSignals) {
            if (runtime?.isRetired == true) return@synchronized false to null
            requestOwners.put(module, owner)?.supersede()
            true to cancellationSignals.put(module, request)
        }
        previous?.cancel()
        if (!admitted) {
            if (selectedRoute) {
                if (isActive()) listener?.onFailure(module.tag(), AuthenticationFailureReason.HARDWARE_UNAVAILABLE, null)
            } else {
                request.takeRetirementCallback()?.invoke()
            }
            return
        }
        if (!ownsRequest()) return

        // The prompt can revoke its stage before Legacy processes cancellation on Main.
        // Keep this check separate from ownership of already-running provider callbacks.
        fun canLaunch(): Boolean {
            if (!ownsRequest()) return false
            if (canStart()) return true
            consumer.set(null)
            cancelAuthentication(module, signal)
            return false
        }

        fun launch(prepared: BiometricCryptoObject?) {
            if (!canLaunch()) return
            val appFlow = prepare != null &&
                prepared?.cryptoSecurityLevel == CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND
            // Only the operation owned by this request can establish crypto binding.
            consumer.compareAndSet(listener, listener.withPreparedCryptoObject(prepared, appFlow))
            val requestListener = ModuleFeedbackListener(
                null, module.tag(), owner, cancelRequest = { cancelAuthentication(module, signal) },
                consumer = consumer,
                retainTerminalFeedback = selectedRoute,
                isActive = { !signal.isCanceled && runtime?.isRetired != true && isActive() }
            )
            try {
                if (selectedRoute && module is API23FingerprintModule) {
                    requestListener.usesFingerprintPrompt = BundleBuilder.usesFingerprintPrompt(softwareExtras)
                }
                val providerCrypto = if (appFlow) null else prepared
                if (selectedRoute && module is SoftwareBiometricModule) {
                    module.authenticateWithExtras(providerCrypto, signal, requestListener, restartPredicate, softwareExtras)
                } else {
                    module.authenticate(providerCrypto, signal, requestListener, restartPredicate)
                }
            } catch (error: Exception) {
                BiometricLoggerImpl.e(error)
                try {
                    if (isActive()) {
                        requestListener.onFailure(module.tag(), AuthenticationFailureReason.INTERNAL_ERROR, error.message)
                    }
                } finally {
                    requestListener.supersede()
                    cancelAuthentication(module, signal)
                }
            }
        }

        fun failPreparation(reason: AuthenticationFailureReason, description: String? = null) {
            val target = consumer.getAndSet(null)
            cancelAuthentication(module, signal)
            target?.onTerminalFailure(module.tag(), reason, description)
        }

        if (prepare == null) {
            // Direct callers supply their own primitive. A module that only echoes it cannot authorize it.
            val supported = try {
                crypto == null || (crypto.hasSinglePrimitive() && module.isUserAuthCanByUsedWithCrypto)
            } catch (_: Exception) {
                false
            }
            if (!supported) {
                if (canLaunch()) failPreparation(AuthenticationFailureReason.CRYPTO_ERROR)
                return
            }
            launch(crypto)
        } else {
            prepareAuthenticationCrypto(
                registryKey = cryptoKeyName,
                ownsRequest = ::ownsRequest,
                prepare = prepare,
                dispatchBackground = dispatchCryptoPreparation,
                acceptOnMain = ::canLaunch,
                onTimeout = { if (canLaunch()) failPreparation(AuthenticationFailureReason.TIMEOUT) }
            ) { result ->
                result.onSuccess(::launch).onFailure { error ->
                    BiometricLoggerImpl.e("Crypto preparation failed", error.javaClass.simpleName)
                    failPreparation(AuthenticationFailureReason.CRYPTO_ERROR)
                }
            }
        }
    }

    fun cancelAuthentication() {
        val requests = synchronized(cancellationSignals) { cancellationSignals.toMap() }
        // Keep later origins discoverable until their own teardown. A reentrant start
        // must finish its predecessor's SDK cancellation before starting new capture.
        requests.forEach { (module, request) -> cancelAuthentication(module, request.signal) }
    }

    internal fun retireSoftwareModules(modules: List<BiometricModule>, close: () -> Unit) {
        synchronized(reprintModuleHashMap) {
            modules.forEach { module ->
                if (reprintModuleHashMap[module.tag()] === module) reprintModuleHashMap.remove(module.tag())
            }
        }
        val retired = synchronized(cancellationSignals) {
            modules.mapNotNull { module ->
                requestOwners.remove(module)?.supersede()
                cancellationSignals.remove(module)
            }
        }
        val callbacks = retired.mapNotNull(ActiveRequest::takeRetirementCallback)
        // Retired modules already reject callbacks. Physical teardown can call provider code.
        ExecutorHelper.startOnBackground {
            retired.forEach(ActiveRequest::cancel)
            ExecutorHelper.post {
                callbacks.forEach { notify -> runCatching(notify).onFailure { BiometricLoggerImpl.e(it) } }
                ExecutorHelper.startOnBackground { close() }
            }
        }
    }

    fun cancelAuthentication(module: BiometricModule) {
        val request = synchronized(cancellationSignals) { cancellationSignals.remove(module) }
        request?.cancel()
    }

    private fun cancelAuthentication(module: BiometricModule, expected: CancellationSignal) {
        val request = synchronized(cancellationSignals) {
            if (cancellationSignals[module]?.signal !== expected) null else cancellationSignals.remove(module)
        }
        request?.cancel()
    }

    private fun cancelSignal(signal: CancellationSignal) {
        try {
            if (!signal.isCanceled) signal.cancel()
        } catch (e: Throwable) {
            BiometricLoggerImpl.e(e)
        }
    }

    /**
     * Start a fingerprint authentication request.
     *
     *
     * This variant will not restart the fingerprint reader after any failure, including non-fatal
     * failures.
     *
     * @param listener The listener that will be notified of authentication events.
     */

    fun authenticateWithoutRestart(
        biometricCryptoObject: BiometricCryptographyPurpose?,
        listener: AuthenticationListener?
    ) {
        authenticate(biometricCryptoObject, listener, RestartPredicatesImpl.neverRestart())
    }

    @JvmSynthetic
    internal fun AuthenticationListener?.withPreparedCryptoObject(
        biometricCryptoObject: BiometricCryptoObject?,
        appFlow: Boolean
    ): AuthenticationListener? {
        val delegate = this ?: return null
        return object : StatusAuthenticationListener, TerminalAuthenticationListener {
            override fun onHelp(msg: CharSequence?) {
                delegate.onHelp(msg)
            }

            override fun onStatus(moduleTag: Int, status: dev.skomlach.biometric.compat.custom.SoftwarePromptStatus) {
                delegate.onStatus(moduleTag, status)
            }

            override fun onSuccess(
                moduleTag: Int,
                resultCryptoObject: BiometricCryptoObject?
            ) {
                if (biometricCryptoObject == null) {
                    delegate.onSuccess(moduleTag, null)
                } else if ((appFlow && biometricCryptoObject.hasSinglePrimitive()) ||
                    biometricCryptoObject.matchesPrimitive(resultCryptoObject)
                ) {
                    delegate.onSuccess(moduleTag, biometricCryptoObject)
                } else {
                    delegate.onFailure(moduleTag, AuthenticationFailureReason.CRYPTO_ERROR, null)
                }
            }

            override fun onFailure(
                moduleTag: Int,
                reason: AuthenticationFailureReason?,
                description: CharSequence?
            ) {
                delegate.onFailure(moduleTag, reason, description)
            }

            override fun onTerminalFailure(
                moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?
            ) {
                delegate.onTerminalFailure(moduleTag, reason, description)
            }

            override fun onCanceled(
                moduleTag: Int,
                reason: AuthenticationFailureReason?,
                description: CharSequence?
            ) {
                delegate.onCanceled(moduleTag, reason, description)
            }
        }
    }
}
