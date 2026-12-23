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

package dev.skomlach.biometric.compat.impl

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.EnrollTerminalStatus
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.CryptoSecurityLevel
import dev.skomlach.biometric.compat.biometricRequiredCryptoMissingDescription
import dev.skomlach.biometric.compat.resolveEnrollSessionOutcome
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.LegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.PermissionFailureListener
import dev.skomlach.biometric.compat.engine.TerminalLegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.utils.DevicesWithKnownBugs
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationManager
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BiometricPromptSilentImpl(override val builder: BiometricPromptCompat.Builder) :
    IBiometricPromptImpl, AuthCallback {

    private val pendingAuthStart = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
    private val pendingAuthFailure = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
    private val pendingAutoCancel = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
    private val authSessionState = AuthSessionState<AuthenticationResult>()
    @Volatile
    private var authSessionToken = -1L
    @Volatile
    private var fmAuthCallback: LegacyBiometricAuthenticationListener? = null
    private var callback: BiometricPromptCompat.AuthenticationCallback? = null
    private var stage: SilentAuthStage? = null
    private val authFinished: MutableMap<BiometricType?, AuthResult> =
        HashMap<BiometricType?, AuthResult>()
    private var requiredEnrollmentTypes: Set<BiometricType>? = null
    private val failureCounter = AtomicInteger(0)
    private val isOpened = AtomicBoolean(false)

    override fun authenticate(callback: BiometricPromptCompat.AuthenticationCallback?) {
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        pendingAutoCancel.cancel()
        authSessionToken = authSessionState.begin()
        fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(authSessionToken)
        failureCounter.set(0)
        d("BiometricPromptSilentImpl.authenticate():")
        this.authFinished.clear()
        stage = null
        requiredEnrollmentTypes = if (builder.enroll &&
            builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL
        ) {
            builder.getCurrentEnrollCompletionTypes()
        } else null
        seedPreSatisfiedEnrollResults()
        this.callback = callback
        val missing = builder.missingAuthenticationTrustResults()
        if (missing.isNotEmpty()) {
            finishWith { it.onFailed(missing) }
            return
        }
        val types = currentExecutionTypes()
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        if (prepareStage(types).types.isEmpty() && fingerprint in types) {
            onPreAuthFailure(AuthenticationResult(fingerprint,
                reason = AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE))
            return
        }
        onUiOpened()
        startAuth()
    }

    override fun cancelAuthentication() {
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        pendingAutoCancel.cancel()
        authSessionState.invalidate()
        authSessionToken = -1L
        fmAuthCallback = null
        stage = null
        val closedCallback = callback
        callback = null
        authFinished.clear()
        requiredEnrollmentTypes = null
        val hadUi = isOpened.getAndSet(false)
        d("BiometricPromptSilentImpl.cancelAuthentication():")
        try {
            stopAuth()
        } finally {
            if (hadUi) closedCallback?.onUIClosed()
        }
    }

    private inline fun finishWith(deliver: (BiometricPromptCompat.AuthenticationCallback) -> Unit) {
        val finishedSession = authSessionToken
        try {
            callback?.let(deliver)
        } finally {
            if (authSessionState.owns(finishedSession)) cancelAuthentication()
        }
    }

    override fun startAuth() {
        pendingAuthFailure.cancel()
        d("BiometricPromptSilentImpl.startAuth():")
        val sessionToken = authSessionToken
        val legacyCallback = fmAuthCallback ?: return
        val currentStage = stage ?: return
        val types = executionTypes()
        if (types.isEmpty()) {
            onPreAuthFailure(AuthenticationResult(builder.getBiometricAuthRequest().type,
                reason = AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED))
            return
        }
        fun ownsAttempt() = authSessionState.owns(sessionToken) &&
            fmAuthCallback === legacyCallback && builder.authFlowActive()
        pendingAuthStart.schedule(500) {
            if (!ownsAttempt()) return@schedule
            types.forEach(builder::trackSoftwareEnrollment)
            LegacyBiometric.authenticateOffMain(
                null,
                builder.getCryptographyPurpose(),
                null,
                types.toList(),
                legacyCallback,
                BundleBuilder.create(builder),
                builder.getBiometricAuthRequest().provider,
                builder.getDisabledModuleTags(),
                builder.isCryptoFallbackAllowed(),
                expectedFingerprintModule = currentStage.fingerprintModule,
                onFingerprintRouteChanged = ::onPreAuthFailure,
                appFlowDecryption = builder.getAppFlowDecryption(),
                preparedModules = builder.preparedLegacyModules(types)
            ) { ownsAttempt() }
        }
    }

    override fun stopAuth() {
        pendingAuthStart.cancel()
        d("BiometricPromptSilentImpl.stopAuth():")
        LegacyBiometric.cancelAuthentication()
    }

    override fun cancelAuth() {
        val canceledSession = authSessionToken
        try {
            if (builder.enroll) {
                val outcome = resolveEnrollSessionOutcome(
                    confirmation = builder.getBiometricAuthRequest().confirmation,
                    scopeTypes = completionTypes(),
                    successResults = successfulResults(),
                    confirmedTypes = builder.getConfirmedEnrollTypes(),
                    failureResults = fatalErrorResults(),
                    canceledResults = canceledResults().ifEmpty {
                        dev.skomlach.biometric.compat.emptyEffectiveBiometricCancellationResults(completionTypes())
                    },
                    rollbackEligibleTypes = builder.getRollbackEligibleEnrollTypes(),
                    terminal = true
                )
                when (outcome.status) {
                    EnrollTerminalStatus.SUCCEEDED -> callback?.onSucceeded(
                        buildSuccessCallbackResults(outcome.results)
                    )

                    EnrollTerminalStatus.FAILED -> callback?.onFailed(outcome.results)
                    EnrollTerminalStatus.CANCELED -> callback?.onCanceled(outcome.results)
                    EnrollTerminalStatus.CONTINUE -> callback?.onFailed(canceledResults())
                }
                return
            }

            val success = authFinished.values.firstOrNull {
                it.authResultState == AuthResult.AuthResultState.SUCCESS
            }
            if (success != null && builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ANY) {
                return
            }
            val canceled = canceledResults()
            callback.dispatchCanceledOrFailed(if (canceled.isEmpty()) withoutSkippedFingerprint(builder.getAllAvailableTypes()).map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.CANCELED_BY_USER
                )
            }.toSet() else canceled)
        } finally {
            if (authSessionState.owns(canceledSession)) cancelAuthentication()
        }
    }

    override fun onUiOpened() {
        if (isOpened.get())
            return
        isOpened.set(true)
        callback?.onUIOpened()
        val sessionToken = authSessionToken
        pendingAutoCancel.schedule(TimeUnit.SECONDS.toMillis(builder.getAuthWindow().toLong())) {
            if (!authSessionState.owns(sessionToken)) return@schedule
            withoutSkippedFingerprint(builder.getAllAvailableTypes()).forEach {
                authSessionState.add(
                    sessionToken,
                    AuthenticationResult(it, reason = AuthenticationFailureReason.CANCELED)
                )
            }
            cancelAuth()
        }
    }

    override fun onUiClosed() {
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        pendingAutoCancel.cancel()
        if (isOpened.compareAndSet(true, false)) callback?.onUIClosed()
    }

    override fun onPreAuthFailure(result: AuthenticationResult) {
        finishWith { it.onFailed(setOf(result)) }
    }

    private fun checkAuthResult(
        module: AuthenticationResult?,
        authResult: AuthResult.AuthResultState,
        providerFinished: Boolean = false
    ) {
        if (!isOpened.get())
            return
        val normalizedModule = normalizeCryptoResult(module, authResult)
        val normalizedAuthResult = if (normalizedModule?.reason == AuthenticationFailureReason.CRYPTO_ERROR) {
            AuthResult.AuthResultState.FATAL_ERROR
        } else {
            authResult
        }
        val failureReason = normalizedModule?.reason
        if (builder.enroll &&
            normalizedAuthResult == AuthResult.AuthResultState.SUCCESS &&
            normalizedModule != null
        ) {
            builder.markEnrollConfirmedResults(setOf(normalizedModule))
        }
        if (normalizedAuthResult == AuthResult.AuthResultState.FATAL_ERROR) {
            failureCounter.incrementAndGet()
        }
        //non fatal
        if (!builder.isBehaviorFirstStage() && isRetryableBiometricFailure(failureReason, providerFinished)) {
            callback?.onAuthAttemptFailed(normalizedModule?.type ?: BiometricType.BIOMETRIC_ANY)
            return
        }
        authFinished[normalizedModule?.type] =
            AuthResult(normalizedAuthResult, result = normalizedModule)
        BiometricNotificationManager.dismiss(normalizedModule?.type)

        val scope = completionTypes()
        val confirmation = builder.getBiometricAuthRequest().confirmation
        d("checkAuthResult.authFinished - ${builder.getBiometricAuthRequest()}: ${scope - authFinished.keys}; ($authFinished / $scope)")
        val error =
            authFinished.values.firstOrNull { it.authResultState == AuthResult.AuthResultState.FATAL_ERROR }
        val success =
            authFinished.values.firstOrNull { it.authResultState == AuthResult.AuthResultState.SUCCESS }
        d("checkAuthResult.authFinished - ${builder.getBiometricAuthRequest()}: $error/$success")
        if (builder.enroll) {
            val outcome = resolveEnrollSessionOutcome(
                confirmation = confirmation,
                scopeTypes = scope,
                successResults = successfulResults(),
                confirmedTypes = builder.getConfirmedEnrollTypes(),
                failureResults = fatalErrorResults(),
                    canceledResults = canceledResults(),
                rollbackEligibleTypes = builder.getRollbackEligibleEnrollTypes(),
                terminal = isEnrollmentTerminal(confirmation, scope, authFinished, ::executionTypes)
            )
            when (outcome.status) {
                EnrollTerminalStatus.CONTINUE -> return
                EnrollTerminalStatus.SUCCEEDED -> finishWith { it.onSucceeded(buildSuccessCallbackResults(outcome.results)) }
                EnrollTerminalStatus.FAILED -> finishWith { it.onFailed(outcome.results) }
                EnrollTerminalStatus.CANCELED -> finishWith { it.onCanceled(outcome.results) }
            }
            return
        }
        val completion = resolveAuthenticationCompletion(
            confirmation,
            scope,
            authFinished
        )
        if (completion != AuthenticationCompletion.PENDING) {
            if (completion == AuthenticationCompletion.SUCCEEDED) {
                finishWith { it.onSucceeded(buildSuccessCallbackResults(successfulResults())) }
            } else if (error != null) {
                if (failureCounter.get() == 1 || error.result?.reason !== AuthenticationFailureReason.LOCKED_OUT || DevicesWithKnownBugs.isHideDialogInstantly) {
                    finishWith { it.onFailed(fatalErrorResults()) }
                } else {
                    val failedSession = authSessionToken
                    val failedResults = fatalErrorResults()
                    pendingAuthFailure.schedule(2000) {
                        if (authSessionState.owns(failedSession)) finishWith { it.onFailed(failedResults) }
                    }
                }
            }


        }
    }

    private fun normalizeCryptoResult(
        module: AuthenticationResult?,
        authResult: AuthResult.AuthResultState
    ): AuthenticationResult? {
        if (authResult != AuthResult.AuthResultState.SUCCESS ||
            builder.getCryptographyPurpose() == null ||
            module.hasAcceptedCrypto(builder.isCryptoFallbackAllowed())
        ) {
            return module
        }
        return AuthenticationResult(
            module?.type ?: BiometricType.BIOMETRIC_ANY,
            reason = AuthenticationFailureReason.CRYPTO_ERROR,
            description = biometricRequiredCryptoMissingDescription()
        )
    }

    private fun currentExecutionTypes(): Set<BiometricType> =
        if (builder.enroll) {
            builder.getPendingEnrollTypes()
        } else {
            builder.getAuthenticationExecutionTypes()
        }

    private fun prepareStage(types: Set<BiometricType>): SilentAuthStage {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val ui = if (fingerprint in types) {
            builder.preparedLegacyModule(fingerprint)?.let { builder.legacyFingerprintUi(it, forSilentAuth = true) }
        } else null
        return planSilentAuthStage(types, builder.getBiometricAuthRequest().confirmation, ui).also { stage = it }
    }

    private fun executionTypes(): Set<BiometricType> =
        stage?.types?.intersect(currentExecutionTypes()).orEmpty()

    private fun completionTypes(): Set<BiometricType> {
        val types = if (builder.enroll) {
            requiredEnrollmentTypes ?: builder.getCurrentEnrollCompletionTypes()
        } else {
            builder.getAuthenticationCompletionTypes()
        }
        return withoutSkippedFingerprint(types)
    }

    private fun withoutSkippedFingerprint(types: Set<BiometricType>): Set<BiometricType> =
        if (stage?.skipsFingerprint == true) types - BiometricType.BIOMETRIC_FINGERPRINT else types

    private fun seedPreSatisfiedEnrollResults() {
        if (!builder.enroll) {
            return
        }
        builder.getPreSatisfiedEnrollResults().forEach { result ->
            authFinished[result.type] = AuthResult(
                AuthResult.AuthResultState.SUCCESS,
                result
            )
        }
    }

    private fun successfulResults(): Set<AuthenticationResult> {
        return authFinished.values
            .filter { it.authResultState == AuthResult.AuthResultState.SUCCESS }
            .mapNotNull { it.result }
            .toSet()
    }

    private fun fatalErrorResults(): Set<AuthenticationResult> {
        return authFinished.values
            .filter { it.authResultState == AuthResult.AuthResultState.FATAL_ERROR }
            .mapNotNull { it.result }
            .toSet()
    }

    private fun buildSuccessCallbackResults(
        results: Collection<AuthenticationResult>
    ): Set<AuthenticationResult> {
        val fixCryptoObjects = builder.getCryptographyPurpose()?.purpose == null
        return results.mapTo(LinkedHashSet()) { result ->
            AuthenticationResult(
                result.type,
                if (fixCryptoObjects) null else result.cryptoObject,
                result.reason,
                result.description,
                if (fixCryptoObjects) CryptoSecurityLevel.NONE else result.cryptoSecurityLevel
            )
        }
    }

    private fun canceledResults(): Set<AuthenticationResult> =
        authSessionState.snapshot(authSessionToken)

    private inner class LegacyBiometricAuthenticationCallbackImpl(
        private val expectedSessionToken: Long
    ) :
        PermissionFailureListener, TerminalLegacyBiometricAuthenticationListener {

        private fun ownsAttempt() = authSessionState.owns(expectedSessionToken) && fmAuthCallback === this

        override fun onSuccess(result: AuthenticationResult) {
            if (!ownsAttempt()) return
            checkAuthResult(result, AuthResult.AuthResultState.SUCCESS)
        }

        override fun onHelp(msg: CharSequence?) {
            if (!ownsAttempt()) return
        }

        override fun onFailure(result: AuthenticationResult) {
            if (!ownsAttempt()) return
            checkAuthResult(
                result,
                AuthResult.AuthResultState.FATAL_ERROR,
            )
        }

        override fun onTerminalFailure(result: AuthenticationResult) {
            if (!ownsAttempt()) return
            checkAuthResult(result, AuthResult.AuthResultState.FATAL_ERROR, providerFinished = true)
        }

        override fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int) {
            if (!ownsAttempt()) return
            BiometricNotificationManager.dismiss(type)
            fmAuthCallback = null
            pendingAuthFailure.cancel()
            stopAuth()
            builder.preparePermissionRetry(type, moduleTag, {
                authSessionState.owns(expectedSessionToken) && fmAuthCallback == null
            }) {
                val confirmation = builder.getBiometricAuthRequest().confirmation
                val retryTypes = prepareStage(currentExecutionTypes()).types
                if (!canRetryAfterPermissionFailure(confirmation, type, retryTypes, ::completionTypes)) {
                    checkAuthResult(result, AuthResult.AuthResultState.FATAL_ERROR)
                } else {
                    fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(expectedSessionToken)
                    startAuth()
                }
            }
        }

        override fun onCanceled(result: AuthenticationResult) {
            if (!ownsAttempt()) return
            if (!authSessionState.add(expectedSessionToken, result)) return
            cancelAuth()
        }
    }
}
