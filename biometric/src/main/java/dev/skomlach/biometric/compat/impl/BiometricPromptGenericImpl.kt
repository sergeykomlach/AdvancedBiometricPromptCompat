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
import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.EnrollTerminalStatus
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.CryptoSecurityLevel
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.HostMode
import dev.skomlach.biometric.compat.custom.SoftwarePromptStatus
import dev.skomlach.biometric.compat.biometricRequiredCryptoMissingDescription
import dev.skomlach.biometric.compat.resolveEnrollSessionOutcome
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.LegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.StatusLegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.PermissionFailureListener
import dev.skomlach.biometric.compat.engine.TerminalLegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.impl.dialogs.BiometricPromptCompatDialogImpl
import dev.skomlach.biometric.compat.utils.Vibro
import dev.skomlach.biometric.compat.utils.activityView.IconStateHelper
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationManager
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal fun legacyAuthStartDelayMillis(
    hideCompatDialog: Boolean,
    revealsAfterWindowFocus: Boolean = false
): Long {
    return if (hideCompatDialog || revealsAfterWindowFocus) 0L else 500L
}

internal fun resumeCompatPermissionRetry(
    dialogFingerprint: BiometricModule?,
    retryFingerprint: BiometricModule?,
    ownsRetry: () -> Boolean,
    dismiss: () -> Unit,
    requiresNewUi: Boolean = false,
    resume: (rebuildDialog: Boolean) -> Unit
) {
    if (!ownsRetry()) return
    val rebuildDialog = requiresNewUi || dialogFingerprint !== retryFingerprint
    if (rebuildDialog) {
        dismiss()
        if (!ownsRetry()) return
    }
    resume(rebuildDialog)
}

class BiometricPromptGenericImpl(override val builder: BiometricPromptCompat.Builder) :
    IBiometricPromptImpl, AuthCallback {
    private var dialog: BiometricPromptCompatDialogImpl? = null
    private val pendingAuthStart = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
    private val pendingAuthFailure = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)
    private val authSessionState = AuthSessionState<AuthenticationResult>()
    @Volatile
    private var authSessionToken = -1L
    private var foregroundFeedback: dev.skomlach.biometric.compat.utils.activityView.ForegroundFeedbackSession? = null
    private var fmAuthCallback: LegacyBiometricAuthenticationListener? = null
    private var callback: BiometricPromptCompat.AuthenticationCallback? = null
    private var systemPermissionRetry: BiometricPromptApi28Impl? = null
    private val authFinished: MutableMap<BiometricType?, AuthResult> =
        HashMap<BiometricType?, AuthResult>()
    private var requiredEnrollmentTypes: Set<BiometricType>? = null
    private val isOpened = AtomicBoolean(false)
    private val failureCounter = AtomicInteger(0)
    private var windowMode = HostMode.UNKNOWN
    private var uiSessionPrepared = false
    private var fingerprintUi: LegacyFingerprintUi? = null
    private var stageTypes: Set<BiometricType> = emptySet()
    private var remainingStageTypes: Set<BiometricType> = emptySet()
    internal var afterAuthenticationStopped: (() -> Unit)? = null
    @Volatile
    private var stageGeneration = 0L
    internal val systemPromptOwnsUi: Boolean
        get() = fingerprintUi?.owner == AuthenticationUiOwner.SYSTEM

    /** Prepare the first stage before the host installs UI observers. */
    internal fun prepareUiSession() {
        remainingStageTypes = emptySet()
        prepareStage(executionTypes())
        uiSessionPrepared = true
    }

    private fun prepareStage(types: Set<BiometricType>, mode: HostMode = builder.frameworkFingerprintWindowMode()) {
        windowMode = mode
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        fingerprintUi = if (fingerprint in types) {
            builder.preparedLegacyModule(fingerprint)?.let { builder.legacyFingerprintUi(it, mode) }
        } else null
        stageTypes = if (systemPromptOwnsUi) setOf(fingerprint) else types
        remainingStageTypes = (remainingStageTypes + types) - stageTypes
    }

    override fun authenticate(callback: BiometricPromptCompat.AuthenticationCallback?) {
        if (!uiSessionPrepared) prepareUiSession()
        foregroundFeedback = builder.foregroundFeedback
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        authSessionToken = authSessionState.begin()
        stageGeneration++
        fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(authSessionToken, stageGeneration)
        failureCounter.set(0)
        this.authFinished.clear()
        requiredEnrollmentTypes = if (builder.enroll &&
            builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL
        ) {
            builder.getCurrentEnrollCompletionTypes()
        } else null
        seedPreSatisfiedEnrollResults()
        this.callback = callback
        val missing = builder.missingAuthenticationTrustResults()
        if (missing.isNotEmpty()) {
            callback?.onFailed(missing)
            cancelAuthentication()
            return
        }
        showStageUi()
    }

    private fun showStageUi() {
        builder.systemPromptOwnsUi = systemPromptOwnsUi
        val doNotShowDialog = systemPromptOwnsUi
        d("BiometricPromptGenericImpl.authenticate(): doNotShowDialog=$doNotShowDialog")
        onUiOpened()
        if (!doNotShowDialog) {
            dialog = BiometricPromptCompatDialogImpl(
                builder,
                this@BiometricPromptGenericImpl,

                fingerprintUi?.usesUnderDisplayLayout == true
            ).apply {
                hideWhenWindowUnfocused = fingerprintUi?.decision?.hideCompatWhenUnfocused == true
            }
            dialog?.authFinishedCopy = authFinished
            dialog?.showDialog()
        } else {
            startAuth()
        }
    }

    override fun cancelAuthentication() {
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        stageGeneration++
        remainingStageTypes = emptySet()
        uiSessionPrepared = false
        authSessionState.invalidate()
        authSessionToken = -1L
        fmAuthCallback = null
        requiredEnrollmentTypes = null
        val closingSystemRetry = systemPermissionRetry
        systemPermissionRetry = null
        d("BiometricPromptGenericImpl.cancelAuthentication():")
        try {
            onUiClosed()
        } finally {
            // Engine callbacks can outlive cancellation. Do not retain the completed UI session.
            callback = null
            try {
                if (closingSystemRetry == null) stopAuth() else closingSystemRetry.cancelAuthentication()
            } finally {
                val closingDialog = dialog
                dialog = null
                val stopped = afterAuthenticationStopped
                afterAuthenticationStopped = null
                if (stopped != null) closingDialog?.dismissForStageHandoff()
                else closingDialog?.dismissDialog()
                stopped?.invoke()
            }
        }
    }

    override fun startAuth() {
        pendingAuthFailure.cancel()
        d("BiometricPromptGenericImpl.startAuth():")
        val sessionToken = authSessionToken
        val legacyCallback = fmAuthCallback ?: return
        val fingerprint = fingerprintUi
        fun ownsStage() = authSessionState.owns(sessionToken) &&
            fmAuthCallback === legacyCallback && builder.authFlowActive()
        val types: List<BiometricType?> = ArrayList(
            stageTypes.intersect(executionTypes())
        )
        val revealsAfterWindowFocus = dialog?.hideWhenWindowUnfocused == true
        pendingAuthStart.schedule(legacyAuthStartDelayMillis(systemPromptOwnsUi, revealsAfterWindowFocus)) {
            if (!ownsStage()) return@schedule
            foregroundFeedback?.setSystemPromptActive(systemPromptOwnsUi)
            types.filterNotNull().forEach(builder::trackSoftwareEnrollment)
            LegacyBiometric.authenticateOffMain(
                null,
                builder.getCryptographyPurpose(),
                dialog?.authPreview,
                types,
                legacyCallback,
                BundleBuilder.forLegacyPrompt(builder, dialog?.preparedExtras, fingerprint),
                builder.getBiometricAuthRequest().provider,
                builder.getDisabledModuleTags(),
                builder.isCryptoFallbackAllowed(),
                expectedFingerprintModule = fingerprint?.module,
                onFingerprintRouteChanged = ::onPreAuthFailure,
                appFlowDecryption = builder.getAppFlowDecryption(),
                preparedModules = builder.preparedLegacyModules(types),
                isActive = ::ownsStage
            )
        }

    }

    override fun stopAuth() {
        foregroundFeedback?.clear()
        pendingAuthStart.cancel()
        d("BiometricPromptGenericImpl.stopAuth():")
        LegacyBiometric.cancelAuthentication()
    }

    override fun pauseAuth() {
        val generation = ++stageGeneration
        fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(authSessionToken, generation)
        pendingAuthFailure.cancel()
        stopAuth()
    }

    override fun cancelAuth() {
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
            callback.dispatchCanceledOrFailed(if (canceled.isEmpty()) builder.getEffectiveAvailableTypes().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.CANCELED_BY_USER
                )
            }.toSet() else canceled)
        } finally {
            cancelAuthentication()
        }
    }

    override fun onUiOpened() {
        if (isOpened.get())
            return
        isOpened.set(true)
        callback?.onUIOpened()
    }

    override fun onUiClosed() {
        pendingAuthStart.cancel()
        pendingAuthFailure.cancel()
        if (!isOpened.get())
            return
        callback?.onUIClosed()
        isOpened.set(false)
    }

    override fun onPreAuthFailure(result: AuthenticationResult) {
        callback?.onFailed(setOf(result))
        cancelAuthentication()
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
        val retryable = isRetryableBiometricFailure(failureReason, providerFinished)
        if (normalizedAuthResult == AuthResult.AuthResultState.SUCCESS) {
            foregroundFeedback?.finishSource(normalizedModule?.type)
            if (builder.enroll && normalizedModule != null) {
                builder.markEnrollConfirmedResults(setOf(normalizedModule))
            }
            if (builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL) {
                Vibro.start()
            }
            IconStateHelper.successType(normalizedModule?.type)
        } else if (normalizedAuthResult == AuthResult.AuthResultState.FATAL_ERROR) {
            if (retryable) callback?.onAuthAttemptFailed(normalizedModule?.type ?: BiometricType.BIOMETRIC_ANY)
            val status = normalizedModule?.description?.takeIf { it.isNotBlank() }
                ?.let { SoftwarePromptStatus(it, terminal = !retryable) }
            if (!retryable) {
                foregroundFeedback?.finishSource(normalizedModule?.type, status)
            } else if (status != null) {
                foregroundFeedback?.show(normalizedModule.type, status)
            }
            failureCounter.incrementAndGet()
            dialog?.onFailure(failureReason == AuthenticationFailureReason.LOCKED_OUT)
            IconStateHelper.errorType(normalizedModule?.type)
            if (!retryable) {
                IconStateHelper.refreshAvailability()
            }
        }

        //non fatal
        if (retryable && normalizedModule?.type != BiometricType.BIOMETRIC_BEHAVIOR && !builder.isBehaviorFirstStage()
        ) {
            return
        }
        authFinished[normalizedModule?.type] =
            AuthResult(normalizedAuthResult, result = normalizedModule)
        dialog?.authFinishedCopy = authFinished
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
                EnrollTerminalStatus.CONTINUE -> {
                    advanceStageIfPending()
                    return
                }
                EnrollTerminalStatus.SUCCEEDED -> {
                    callback?.onSucceeded(buildSuccessCallbackResults(outcome.results))
                    cancelAuthentication()
                }

                EnrollTerminalStatus.FAILED -> {
                    callback?.onFailed(outcome.results)
                    cancelAuthentication()
                }
                EnrollTerminalStatus.CANCELED -> {
                    callback?.onCanceled(outcome.results)
                    cancelAuthentication()
                }
            }
            return
        }
        val completion = resolveAuthenticationCompletion(
            confirmation,
            scope,
            authFinished
        )
        if (completion == AuthenticationCompletion.PENDING) {
            advanceStageIfPending()
        } else {
            if (completion == AuthenticationCompletion.SUCCEEDED) {
                callback?.onSucceeded(buildSuccessCallbackResults(successfulResults()))
                cancelAuthentication()
            } else if (error != null) {
                if (failureCounter.get() == 1 || error.result?.reason !== AuthenticationFailureReason.LOCKED_OUT || systemPromptOwnsUi) {
                    callback?.onFailed(fatalErrorResults())
                    cancelAuthentication()
                } else {
                    val failedCallback = callback
                    val failedResults = fatalErrorResults()
                    pendingAuthFailure.schedule(2000) {
                        try {
                            failedCallback?.onFailed(failedResults)
                        } finally {
                            cancelAuthentication()
                        }
                    }
                }
            }


        }
    }

    private fun advanceStageIfPending() {
        if (!systemPromptOwnsUi || remainingStageTypes.isEmpty()) return
        // Reject old backend callbacks before cancellation can synchronously report CANCELED.
        stageGeneration++
        fmAuthCallback = null
        stopAuth()
        val next = remainingCompatStage(remainingStageTypes, executionTypes(), authFinished.keys)
        remainingStageTypes = emptySet()
        if (next.isEmpty()) {
            // Eligibility can change between the completion decision and this handoff.
            // Do not leave an open session with no backend capable of completing it.
            onPreAuthFailure(AuthenticationResult(
                completionTypes().firstOrNull { !authFinished.containsKey(it) }
                    ?: BiometricType.BIOMETRIC_ANY,
                reason = AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
            ))
            return
        }
        val token = authSessionToken
        val generation = stageGeneration
        // Leave the platform callback stack before creating the next UI. This is not a UI probe.
        pendingAuthStart.schedule(0L) {
            if (!authSessionState.owns(token) || stageGeneration != generation) return@schedule
            prepareStage(next)
            fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(token, generation)
            showStageUi()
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

    private fun executionTypes(): Set<BiometricType> {
        return if (builder.enroll) {
            builder.getPendingEnrollTypes()
        } else {
            builder.getAuthenticationExecutionTypes()
        }
    }

    private fun completionTypes(): Set<BiometricType> {
        return if (builder.enroll) {
            requiredEnrollmentTypes ?: builder.getCurrentEnrollCompletionTypes()
        } else {
            builder.getAuthenticationCompletionTypes()
        }
    }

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

    private fun startSystemPermissionRetry(result: AuthenticationResult, ownsRetry: () -> Boolean) {
        val prompt = BiometricPromptApi28Impl(builder)
        systemPermissionRetry = prompt
        fun ownsPrompt() = systemPermissionRetry === prompt && ownsRetry()
        try {
            builder.systemPromptOwnsUi = builder.systemPromptUiOwner() == AuthenticationUiOwner.SYSTEM
            prompt.authenticate(object : StageAuthenticationCallback(callback, ::ownsPrompt) {
                override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
                    if (!ownsPrompt()) return
                    super.onSucceeded(confirmed)
                    callback?.onSucceeded(confirmed)
                }

                override fun onFailed(canceled: Set<AuthenticationResult>) {
                    if (ownsPrompt()) callback?.onFailed(canceled)
                }

                override fun onCanceled(canceled: Set<AuthenticationResult>) {
                    if (ownsPrompt()) callback?.onCanceled(canceled)
                }

                // The compat stage already opened this public UI session.
                override fun onUIClosed() {
                    if (ownsPrompt()) onUiClosed()
                }
            })
        } catch (error: Exception) {
            e(error)
            if (ownsPrompt()) onPreAuthFailure(result)
        }
    }

    private inner class LegacyBiometricAuthenticationCallbackImpl(
        private val expectedSessionToken: Long,
        private val expectedStageGeneration: Long
    ) :
        StatusLegacyBiometricAuthenticationListener, PermissionFailureListener, TerminalLegacyBiometricAuthenticationListener {

        override fun onSuccess(result: AuthenticationResult) {
            if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return
            checkAuthResult(result, AuthResult.AuthResultState.SUCCESS)
        }

        override fun onHelp(msg: CharSequence?) {
            if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return
            if (!msg.isNullOrEmpty()) {
                onStatus(null, SoftwarePromptStatus(primaryText = msg))
            }
        }

        override fun onStatus(source: BiometricType?, status: SoftwarePromptStatus) {
            ExecutorHelper.post {
                if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return@post
                if (builder.getBiometricFeedbackOptions().enabled) foregroundFeedback?.show(source, status)
                else dialog?.onSoftwareStatus(status)
            }
        }

        override fun onFailure(
            result: AuthenticationResult
        ) {
            if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return
            checkAuthResult(
                result,
                AuthResult.AuthResultState.FATAL_ERROR
            )
        }

        override fun onTerminalFailure(result: AuthenticationResult) {
            if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return
            checkAuthResult(result, AuthResult.AuthResultState.FATAL_ERROR, providerFinished = true)
        }

        override fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int) {
            if (!authSessionState.owns(expectedSessionToken) || stageGeneration != expectedStageGeneration) return
            BiometricNotificationManager.dismiss(type)
            if (systemPromptOwnsUi) {
                builder.recordPermissionFailure(type, moduleTag)
                checkAuthResult(result, AuthResult.AuthResultState.FATAL_ERROR)
                return
            }
            // Invalidate this attempt before its backend can deliver a derived cancellation.
            val retryGeneration = ++stageGeneration
            fmAuthCallback = null
            pendingAuthFailure.cancel()
            stopAuth()
            fun ownsRetry() = authSessionState.owns(expectedSessionToken) &&
                stageGeneration == retryGeneration && fmAuthCallback == null && builder.authFlowActive()
            builder.preparePermissionRetry(type, moduleTag, ::ownsRetry) { nativeRetry ->
                val executable = stageTypes.intersect(executionTypes())
                val confirmation = builder.getBiometricAuthRequest().confirmation
                if (!nativeRetry && !canRetryAfterPermissionFailure(confirmation, type, executable, ::completionTypes)) {
                    checkAuthResult(result, AuthResult.AuthResultState.FATAL_ERROR)
                    return@preparePermissionRetry
                }
                val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
                val retryFingerprint = if (fingerprint in executable) builder.preparedLegacyModule(fingerprint) else null
                val retryMode = if (retryFingerprint == null) windowMode else builder.frameworkFingerprintWindowMode()
                resumeCompatPermissionRetry(fingerprintUi?.module, retryFingerprint, ::ownsRetry, dismiss = {
                    val closingDialog = dialog
                    dialog = null
                    closingDialog?.dismissForStageHandoff()
                }, requiresNewUi = nativeRetry || retryMode != windowMode) { rebuildDialog ->
                    if (rebuildDialog) {
                        if (builder.getActivity() == null) {
                            onPreAuthFailure(result)
                            return@resumeCompatPermissionRetry
                        }
                        if (nativeRetry) {
                            startSystemPermissionRetry(result, ::ownsRetry)
                            return@resumeCompatPermissionRetry
                        }
                        prepareStage(executable, retryMode)
                    }
                    fmAuthCallback = LegacyBiometricAuthenticationCallbackImpl(expectedSessionToken, retryGeneration)
                    if (rebuildDialog) showStageUi() else startAuth()
                }
            }
        }

        override fun onCanceled(result: AuthenticationResult) {
            if (stageGeneration != expectedStageGeneration) return
            if (!authSessionState.add(expectedSessionToken, result)) return
            cancelAuth()
        }
    }
}
