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

import android.os.SystemClock
import android.annotation.SuppressLint
import android.content.Context
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.annotation.ColorInt
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricPrompt.PromptInfo
import androidx.core.content.ContextCompat
import androidx.core.os.CancellationSignal
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.systemPromptSuccess
import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricSensorAccess
import dev.skomlach.biometric.compat.SensorCheckStage
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.CryptoSecurityLevel
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptRegistry
import dev.skomlach.biometric.compat.custom.supportsBackgroundPreparation
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptDelegate
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptHost
import dev.skomlach.biometric.compat.custom.SoftwarePromptStatus
import dev.skomlach.biometric.compat.planApi28StartAuthStage
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.biometricActivityDestroyedDescription
import dev.skomlach.biometric.compat.biometricErrorWithCodeDescription
import dev.skomlach.biometric.compat.normalizeBiometricErrorDescription
import dev.skomlach.biometric.compat.shouldShowInitialCompatDialog
import dev.skomlach.biometric.compat.shouldShowPostSystemCompatDialog
import dev.skomlach.biometric.compat.biometricRequiredCryptoMissingDescription
import dev.skomlach.biometric.compat.biometricRequiredCryptoRejectedDescription
import dev.skomlach.biometric.compat.biometricStartAuthenticationDescription
import dev.skomlach.biometric.compat.crypto.BiometricCryptoException
import dev.skomlach.biometric.compat.crypto.BiometricCryptoObjectHelper
import dev.skomlach.biometric.compat.crypto.requiresAppFlowDecryption
import dev.skomlach.biometric.compat.matchesPrimitive
import dev.skomlach.biometric.compat.requiresSensorSpecificRoute
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.LegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.StatusLegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.PermissionFailureListener
import dev.skomlach.biometric.compat.engine.TerminalLegacyBiometricAuthenticationListener
import dev.skomlach.biometric.compat.engine.onStatus
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.impl.dialogs.BiometricPromptCompatDialogImpl
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.FingerprintSensorPlacement
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.prepareAuthenticationCrypto
import dev.skomlach.biometric.compat.readOwnedAuthStatusWithDeadline
import dev.skomlach.biometric.compat.utils.Vibro
import dev.skomlach.biometric.compat.utils.activityView.IconStateHelper
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationManager
import dev.skomlach.biometric.compat.utils.themes.DarkLightThemes
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.Utils
import dev.skomlach.common.misc.Utils.isAtLeastR
import dev.skomlach.common.themes.monet.SystemColorScheme
import dev.skomlach.common.themes.monet.toArgb
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference


fun CharSequence.toColoredText(context: Context, colorRes: Int): CharSequence {
    return SpannableString(this).apply {
        setSpan(
            ForegroundColorSpan(ContextCompat.getColor(context, colorRes)),
            0,
            length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }
}

class BiometricPromptApi28Impl(override val builder: BiometricPromptCompat.Builder) :
    IBiometricPromptImpl, AuthCallback {
    companion object {
        private const val PROMPT_CRYPTO_KEY = "BiometricPromptCompat"
        private const val PROMPT_VERIFICATION_KEY = "BiometricPromptCompatCallbackVerification"
        private const val DEFERRED_PREPARATION_TIMEOUT_MS = 5_000L
    }

    @Volatile private var legacySessionOwner = Any()
    private val authSessionState = AuthSessionState<AuthenticationResult>()
    @Volatile
    private var authSessionToken = -1L
    @Volatile private var promptCryptoPreparation: Any? = null
    private val callbackDispatchSessionToken = AtomicLong(-1L)
    private val isOpened = AtomicBoolean(false)
    private val systemPromptStarted = AtomicBoolean(false)
    private var hardwareConfirmation: AuthResult.AuthResultState? = null
    private var availableTypesAtStart: Set<BiometricType> = emptySet()
    private var nativePrimaryTypes: Set<BiometricType> = emptySet()
    private var deferredPreparation: DeferredSoftwarePreparation? = null
    private var preparationTimeout: Runnable? = null
    private var admittedSoftwareRoutes: Map<BiometricType, SelectedBiometricRoute> = emptyMap()
    private var deferredCandidatesAtStart: Set<BiometricType> = emptySet()
    private var deferredSkippedTags: Set<Int> = emptySet()
    private var deferredUserActionTypes: Set<BiometricType> = emptySet()
    @Volatile private var userActionPreparation: CancellationSignal? = null
    private var softwareEnrollTargetsAtStart: Set<BiometricType> = emptySet()
    private val pendingPromptCryptoObject = AtomicReference<BiometricCryptoObject?>(null)
    private val biometricPromptInfo: PromptInfo
        get() {
            val promptInfoBuilder = PromptInfo.Builder()
            builder.getTitle()?.let {
                promptInfoBuilder.setTitle(it)
            }

            builder.getDescription()?.let {
                promptInfoBuilder.setDescription(it)
            }

            builder.getSubtitle()?.let { promptInfoBuilder.setSubtitle(it) }
            var buttonTextColor: Int = ContextCompat.getColor(
                builder.getContext(),
                if (Utils.isAtLeastS) R.color.material_blue_500 else R.color.material_deep_teal_500
            )

            if (Utils.isAtLeastS) {
                val monetColors = SystemColorScheme()
                val color = if (DarkLightThemes.isNightModeCompatWithInscreen(builder.getContext())) {
                    monetColors.accent2[100]
                } else monetColors.neutral2[500]
                buttonTextColor = color?.toArgb() ?: buttonTextColor
            }
            val negativeButtonText = builder.getNegativeButtonText()
                ?: (builder.getActivity() ?: builder.getContext()).getString(android.R.string.cancel)
            promptInfoBuilder.setNegativeButtonText(
                if (isAtLeastR) negativeButtonText else getFixedString(negativeButtonText, color = buttonTextColor)
            )

            if (isAtLeastR)
                promptInfoBuilder.setAllowedAuthenticators(
                    builder.systemPolicy.authenticators(builder.getAuthenticationCryptographyPurpose() != null)
                )

            promptInfoBuilder.setConfirmationRequired(builder.systemPolicy.confirmationRequired)
            return promptInfoBuilder.build()
        }
    private var biometricPrompt: BiometricPrompt? = null
    private var promptScope: SystemPromptScope? = null

    /** Android restores fragments by public no-arg constructor. Restored attempts have no owner. */
    internal class SystemPromptScope : Fragment() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            super.onCreate(savedInstanceState)
            if (savedInstanceState != null) release()
        }

        fun release() {
            if (isAdded && !isRemoving && !parentFragmentManager.isDestroyed) {
                parentFragmentManager.beginTransaction().remove(this).commitAllowingStateLoss()
            }
        }
    }
    private var biometricPromptHost: FragmentActivity? = null
    private var systemAuthCallback: GuardedSystemAuthCallback? = null
    private var dialog: BiometricPromptCompatDialogImpl? = null
    private val fingerprintUiStage = LegacyFingerprintUiStage()
    private var legacySystemFingerprintActive = false
    private var callback: BiometricPromptCompat.AuthenticationCallback? = null
    @Volatile private var parallelCapture: ParallelSoftwareCapture? = null
    private val parallelDelegates = java.util.concurrent.CopyOnWriteArrayList<SoftwareBiometricPromptDelegate>()
    private var foregroundFeedback: dev.skomlach.biometric.compat.utils.activityView.ForegroundFeedbackSession? = null
    private val authFinished: MutableMap<BiometricType?, AuthResult> =
        HashMap<BiometricType?, AuthResult>()

    private var systemPromptCancellation: AndroidXPromptCancellation? = null
    private var deferredResume: AndroidXPromptCancellation.PendingDismissal? = null
    private var sessionLegacyAuthCallback: LegacyBiometricAuthenticationListener? = null

    private val authCallback: BiometricPrompt.AuthenticationCallback =
        object : BiometricPrompt.AuthenticationCallback() {

            override fun onAuthenticationFailed() {
                d("BiometricPromptApi28Impl.onAuthenticationFailed")
                if (callback != null) {
                    dialog?.onFailure(false)
                    callback?.onAuthAttemptFailed(BiometricType.BIOMETRIC_ANY)
                    for (module in nativePrimaryTypes) {
                        IconStateHelper.errorType(module)
                    }
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val receivedAt = SystemClock.elapsedRealtime()
                val eventSessionToken = callbackDispatchSessionToken.get()
                val promptCallback = systemAuthCallback ?: return
                fun ownsAttempt() = ownsActiveSession(eventSessionToken) && systemAuthCallback === promptCallback
                if (!ownsAttempt()) return
                d("BiometricPromptApi28Impl.onAuthenticationError: $errorCode $errString")
                //...present normal failed screen...

                ExecutorHelper.post(Runnable {
                    if (!ownsAttempt()) return@Runnable
                    callback?.onSystemPromptError(errorCode, errString)
                    if (!ownsAttempt()) return@Runnable
                    val failureReason = nativePromptFailureReason(errorCode)
                    if (failureReason == AuthenticationFailureReason.CANCELED ||
                        failureReason == AuthenticationFailureReason.CANCELED_BY_USER) {
                        nativePrimaryTypes.forEach {
                            authSessionState.add(eventSessionToken, AuthenticationResult(
                                it, reason = failureReason,
                                description = normalizeBiometricErrorDescription(errString)))
                        }
                        cancelAuth()
                        return@Runnable
                    }
                    // Native errors are terminal. Retrying only UI leaves a dead prompt pending;
                    // vendor errors must still allow the independent legacy ANY branch to finish.
                    val report = {
                        if (deferredPreparation?.isPending == true || deferredUserActionTypes.isNotEmpty()) {
                            builder.waitingForAuthWithoutPromptFragment = true
                        }
                        builder.nativeErrorReceivedAt = receivedAt
                        try {
                            checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, AuthenticationResult(
                                BiometricType.BIOMETRIC_ANY,
                                reason = failureReason,
                                description = errString.ifEmpty { biometricErrorWithCodeDescription(errorCode) }
                            ))
                        } finally {
                            builder.nativeErrorReceivedAt = null
                        }
                    }
                    val lockedTypes = nativePromptLockoutTypes(errorCode, nativePrimaryTypes)
                    if (lockedTypes.isNotEmpty()) {
                        awaitNativePromptLockout(
                            keepHandoffOpen = { builder.waitingForAuthWithoutPromptFragment = true },
                            ownsAttempt = ::ownsAttempt,
                            record = { canRecord ->
                                for (type in lockedTypes) {
                                    if (!canRecord()) break
                                    if (errorCode == BiometricPrompt.ERROR_LOCKOUT) {
                                        if (!BiometricLockoutFix.isLockOut(type)) {
                                            BiometricLockoutFix.lockout(type, canRecord)
                                        }
                                    } else {
                                        BiometricErrorLockoutPermanentFix.setBiometricSensorPermanentlyLocked(type, canRecord)
                                    }
                                }
                            }
                        ) { updated ->
                            updated.onFailure { e(it) }
                            report()
                        }
                    } else report()
                })
            }

            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val eventSessionToken = callbackDispatchSessionToken.get()
                if (!authSessionState.owns(eventSessionToken)) return
                if (result.authenticationType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL) {
                    checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, AuthenticationResult(
                        BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.INSUFFICIENT_TRUST,
                        description = builder.getContext().getString(R.string.biometriccompat_authentication_trust_required)
                    ))
                    return
                }
                d("BiometricPromptApi28Impl.onAuthenticationSucceeded: ${result.authenticationType}")
                val resultCryptoObject = BiometricCryptoObject(
                    result.cryptoObject?.signature,
                    result.cryptoObject?.cipher,
                    result.cryptoObject?.mac
                )
                val expected = pendingPromptCryptoObject.getAndSet(null)
                checkAuthResult(
                    AuthResult.AuthResultState.SUCCESS,
                    systemPromptSuccess(
                        result.authenticationType,
                        expected?.takeIf {
                            it.cryptoSecurityLevel == CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND ||
                                it.matchesPrimitive(resultCryptoObject)
                        }
                    )
                )
            }
        }

    // AndroidX retains this callback in the prompt owner's ViewModel.
    private class GuardedSystemAuthCallback(
        owner: BiometricPromptApi28Impl,
        private val expectedSessionToken: Long
    ) : BiometricPrompt.AuthenticationCallback(), DefaultLifecycleObserver {
        private var owner: BiometricPromptApi28Impl? = owner

        fun detach() {
            owner = null
        }

        override fun onDestroy(owner: LifecycleOwner) {
            detach()
            owner.lifecycle.removeObserver(this)
        }

        private fun activeCallback(terminal: Boolean = false): BiometricPrompt.AuthenticationCallback? {
            val activeOwner = owner?.takeIf {
                it.systemAuthCallback === this && it.ownsActiveSession(expectedSessionToken)
            } ?: return null
            val cancellation = activeOwner.systemPromptCancellation ?: return null
            if (terminal) {
                // Retire the native attempt before dispatch, even if other factors are still pending.
                activeOwner.systemPromptCancellation = null
                cancellation.finish()
            }
            activeOwner.callbackDispatchSessionToken.set(expectedSessionToken)
            return activeOwner.authCallback
        }

        override fun onAuthenticationFailed() {
            activeCallback()?.onAuthenticationFailed()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            activeCallback(terminal = true)?.onAuthenticationError(errorCode, errString)
        }

        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            activeCallback(terminal = true)?.onAuthenticationSucceeded(result)
        }
    }

    private fun createSystemPrompt(host: FragmentActivity, sessionToken: Long): BiometricPrompt? {
        val manager = host.supportFragmentManager
        if (manager.isStateSaved || manager.isDestroyed || host.isFinishing) return null
        releasePromptScope()
        // AndroidX can route an old framework event to the newest callback on the same
        // ViewModel. Give each sensor attempt a separate owner, including after pause.
        val scope = SystemPromptScope()
        try {
            manager.beginTransaction().add(scope, null).commitNow()
        } catch (failure: IllegalStateException) {
            scope.release()
            e(failure)
            return null
        }
        promptScope = scope
        val systemCallback = GuardedSystemAuthCallback(this, sessionToken)
        systemAuthCallback = systemCallback
        host.lifecycle.addObserver(systemCallback)
        return BiometricPrompt(scope, { command ->
            ExecutorHelper.post {
                if (systemAuthCallback === systemCallback && ownsActiveSession(sessionToken)) command.run()
            }
        }, systemCallback)
    }

    private fun releasePromptScope() {
        promptScope?.release()
        promptScope = null
        biometricPrompt = null
    }

    private fun detachSystemAuthCallback() {
        val detached = systemAuthCallback ?: return
        systemAuthCallback = null
        detached.detach()
        biometricPromptHost?.lifecycle?.removeObserver(detached)
    }

    private fun guardedLegacyAuthCallback(
        expectedSessionToken: Long
    ): LegacyBiometricAuthenticationListener {
        return object : StatusLegacyBiometricAuthenticationListener, PermissionFailureListener,
            TerminalLegacyBiometricAuthenticationListener {
            private fun isActive() = sessionLegacyAuthCallback === this && ownsActiveSession(expectedSessionToken)

            override fun onSuccess(result: AuthenticationResult) {
                if (!isActive()) return
                IconStateHelper.successType(result.type)
                checkAuthResult(AuthResult.AuthResultState.SUCCESS, result, fromSystemPrompt = false)
            }

            override fun onHelp(msg: CharSequence?) {
                if (!msg.isNullOrEmpty()) onStatus(null, SoftwarePromptStatus(msg))
            }

            override fun onStatus(source: BiometricType?, status: SoftwarePromptStatus) {
                ExecutorHelper.post {
                    if (isActive()) showSoftwareFeedback(status, source)
                }
            }

            override fun onFailure(result: AuthenticationResult) {
                if (!isRetryableBiometricFailure(result.reason)) {
                    onTerminalFailure(result)
                } else if (ExecutorHelper.handler.looper.isCurrentThread) {
                    showRetry(result)
                } else {
                    ExecutorHelper.post { showRetry(result) }
                }
            }

            private fun showRetry(result: AuthenticationResult) {
                if (!isActive()) return
                callback?.onAuthAttemptFailed(result.type ?: BiometricType.BIOMETRIC_ANY)
                // The client may have closed or restarted the prompt from the callback.
                if (!isActive()) return
                IconStateHelper.errorType(result.type)
                dialog?.onFailure(false)
                result.description?.takeIf { it.isNotEmpty() }?.let {
                    showSoftwareFeedback(SoftwarePromptStatus(it), result.type)
                }
                if (dialog == null) Vibro.start()
            }

            override fun onTerminalFailure(result: AuthenticationResult) {
                if (isActive()) {
                    checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, result, fromSystemPrompt = false)
                }
            }

            override fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int) {
                if (!isActive()) return
                builder.recordPermissionFailure(type, moduleTag)
                BiometricNotificationManager.dismiss(type)
                checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, result, fromSystemPrompt = false)
            }

            override fun onCanceled(result: AuthenticationResult) {
                if (!isActive() || !authSessionState.add(expectedSessionToken, result)) return
                if (!isOpened.get()) return
                if ((legacySystemFingerprintActive && result.type == BiometricType.BIOMETRIC_FINGERPRINT) ||
                    builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL
                ) cancelAuth() else onTerminalFailure(result)
            }
        }
    }

    override fun onPreAuthFailure(result: AuthenticationResult) {
        callback?.onFailed(setOf(result))
        cancelAuthentication()
    }
    private fun getFixedString(str: CharSequence?, @ColorInt color: Int): CharSequence {
        val wordtoSpan: Spannable = SpannableString(str)
        wordtoSpan.setSpan(
            ForegroundColorSpan(color),
            0,
            wordtoSpan.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return wordtoSpan
    }

    override fun authenticate(cbk: BiometricPromptCompat.AuthenticationCallback?) {
        cancelDeferredResume()
        builder.prepareAutomaticCryptoVerification(systemPrompt = true)
        d("BiometricPromptApi28Impl.authenticate():")
        detachSystemAuthCallback()
        val previousCancellation = systemPromptCancellation
        systemPromptCancellation = null
        legacySessionOwner = Any()
        authSessionToken = authSessionState.begin()
        previousCancellation?.cancel()
        releasePromptScope()
        foregroundFeedback = builder.foregroundFeedback
        callbackDispatchSessionToken.set(-1L)
        pendingPromptCryptoObject.set(null)
        sessionLegacyAuthCallback = guardedLegacyAuthCallback(authSessionToken)
        this.authFinished.clear()
        fingerprintUiStage.finish()
        legacySystemFingerprintActive = false
        updateSystemPromptStarted(false)
        this.hardwareConfirmation = null
        nativePrimaryTypes = builder.getPrimaryAvailableTypes().intersect(builder.getAuthenticationExecutionTypes())
        admittedSoftwareRoutes = emptyMap()
        deferredSkippedTags = emptySet()
        cancelDeferredPreparation()
        val sessionToken = authSessionToken
        deferredPreparation = if (builder.deferSoftwarePreparation) DeferredSoftwarePreparation(
            { ownsActiveSession(sessionToken) },
            { preparationTimeout?.let { ExecutorHelper.removeCallbacks(it) }; preparationTimeout = null }
        ) else null
        deferredCandidatesAtStart = if (deferredPreparation == null) emptySet() else
            builder.getAuthenticationExecutionTypes().filterTo(LinkedHashSet()) {
                builder.selectedRoute(it)?.provider == BiometricProviderType.SOFTWARE
            }
        // Withheld software is not a requirement until its one preparation batch is admitted.
        availableTypesAtStart = (if (builder.enroll) builder.getAuthenticationExecutionTypes()
            else builder.getAuthenticationCompletionTypes()).filterTo(LinkedHashSet()) {
            deferredPreparation == null || builder.selectedRoute(it)?.provider != BiometricProviderType.SOFTWARE
        }
        softwareEnrollTargetsAtStart = if (builder.hasSoftwareEnrollTargets()) builder.getPendingEnrollTypes().toSet() else emptySet()
        callback = cbk
        val missing = builder.missingAuthenticationTrustResults()
        if (missing.isNotEmpty()) {
            callback?.onFailed(missing)
            cancelAuthentication()
            return
        }
        if (requiresSensorSpecificRoute(
            builder.getBiometricAuthRequest().type,
            builder.getPrimaryAvailableTypes().any { builder.selectedRoute(it)?.usesBiometricPromptHardware == true }
        ) || softwareEnrollTargetsAtStart.isEmpty() && !canConfirmSystemModalities(
            builder.getBiometricAuthRequest().confirmation, nativePrimaryTypes
        )) {
            callback?.onFailed(setOf(AuthenticationResult(
                builder.getBiometricAuthRequest().type,
                reason = AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE,
                description = builder.getContext().getString(R.string.biometriccompat_modality_unverifiable)
            )))
            return
        }
        val activity = builder.getActivity()
        biometricPromptHost = activity
        // Only a known OEM bug or a disabled provider proves missing UI. Unreadable XML does not.
        val confirmedMissingSystemUi = builder.systemPromptUiOwner() == AuthenticationUiOwner.COMPAT
        val hasSelectedSystemPromptRoute = builder.getPrimaryAvailableTypes().any { type ->
            builder.selectedRoute(type)?.usesBiometricPromptHardware == true
        }
        if (shouldShowInitialCompatDialog(
                explicitSystemUiBug = confirmedMissingSystemUi,
                heuristicReportsMissingUi = false,
                hasSelectedSystemPromptRoute = hasSelectedSystemPromptRoute
            )
        ) {
            //1) LG G8 do not have BiometricPrompt UI
            //2) One Plus 6T with InScreen fingerprint sensor
            dialog = createCompatDialog(builder.getPrimaryAvailableTypes())
            dialog?.showDialog()
        } else {
            startAuth()
        }

    }

    override fun cancelAuthentication() {
        cancelDeferredPreparation()
        legacySessionOwner = Any()
        authSessionState.invalidate()
        authSessionToken = -1L
        callbackDispatchSessionToken.set(-1L)
        sessionLegacyAuthCallback = null
        detachSystemAuthCallback()
        try {
            onUiClosed()
        } finally {
            callback = null
            val closingDialog = dialog
            dialog = null
            fingerprintUiStage.finish()
            e("BiometricPromptApi28Impl.cancelAuthentication():")
            try {
                stopAuth()
            } finally {
                releasePromptScope()
                biometricPromptHost = null
                closingDialog?.dismissDialog()
            }
        }
    }

    override fun startAuth() {
        val sessionToken = authSessionToken
        if (!ownsActiveSession(sessionToken)) return
        deferredResume?.let { resume ->
            resume.schedule(DEFERRED_PREPARATION_TIMEOUT_MS, onTimeout = {
                if (deferredResume === resume && ownsActiveSession(sessionToken)) {
                    finishCancellation(AuthenticationFailureReason.CANCELED)
                }
            }) {
                if (deferredResume !== resume || !ownsActiveSession(sessionToken)) return@schedule
                deferredResume = null
                startAuth()
            }
            return
        }
        if (sessionLegacyAuthCallback == null) sessionLegacyAuthCallback = guardedLegacyAuthCallback(sessionToken)
        val remainingPrimaryTypes = remainingPrimaryTypes()
        val remainingSecondaryTypes = unclaimedLegacyTypes(remainingSecondaryTypes())
        val stagePlan = planApi28StartAuthStage(
            remainingPrimaryTypes = remainingPrimaryTypes,
            remainingSecondaryTypes = remainingSecondaryTypes,
            routeForType = builder::selectedRoute,
            requiresReadyExtrasBeforeAuthentication = { type ->
                softwareEnrollTargetsAtStart.isNotEmpty() || requiresReadyExtrasBeforeAuthentication(type)
            },
            canPrepareInBackground = { type ->
                dialog == null && preparedSoftwareRuntime(type)
                    ?.supportsBackgroundPreparation(builder.enroll) == true
            }
        )
        d(
            "BiometricPromptApi28Impl.startAuth(): primary=$remainingPrimaryTypes " +
                    "secondary=$remainingSecondaryTypes plan=$stagePlan"
        )
        val prompt = if (stagePlan.shouldShowSystemPrompt) {
            biometricPrompt ?: biometricPromptHost?.let { host ->
                createSystemPrompt(host, sessionToken).also { biometricPrompt = it }
            } ?: run {
                callback?.onFailed(builder.getAllAvailableTypes().map {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.INTERNAL_ERROR,
                        description = biometricStartAuthenticationDescription()
                    )
                }.toSet())
                return
            }
        } else {
            null
        }
        onUiOpened()
        val deferred = deferredPreparation
        if (deferred?.isPending == true) {
            deferred.start(
                startNative = { prompt?.let(::showSystemUi) },
                scheduleTimeout = { expire ->
                    Runnable { expire() }.also {
                        preparationTimeout = it
                        ExecutorHelper.postDelayed(it, DEFERRED_PREPARATION_TIMEOUT_MS)
                    }
                },
                prepare = { ready -> prepareDeferredSoftware(deferred, ready) },
                onFinished = { ready ->
                    if (!ready) {
                        admittedSoftwareRoutes = emptyMap()
                        deferredUserActionTypes = emptySet()
                    }
                    publishPreparedSoftware()
                    // No new native authenticate: join the secondary branch only.
                    if (systemPromptStarted.get()) startPreparedSoftware()
                    else if (hardwareConfirmation == AuthResult.AuthResultState.FATAL_ERROR &&
                        deferredUserActionTypes.isNotEmpty()
                    ) {
                        startParallelCapture(remainingSecondaryTypes().filter(::canPrepareInBackground))
                    }
                    checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, null, fromSystemPrompt = false)
                }
            )
        } else if (!systemPromptStarted.get()) {
            prompt?.let(::showSystemUi)
        }
        if (stagePlan.backgroundPreparationTypes.isNotEmpty()) {
            startParallelCapture(stagePlan.backgroundPreparationTypes)
        }
        val fingerprint = legacyFingerprintUiFor(stagePlan.legacyAuthTypes)
        val systemUiBusy = stagePlan.shouldShowSystemPrompt || systemPromptStarted.get() ||
            promptCryptoPreparation != null || legacySystemFingerprintActive
        if (!systemUiBusy && startLegacySystemFingerprint(fingerprint)) return
        val legacyTypes = if (systemUiBusy) {
            legacyTypesDuringSystemPrompt(stagePlan.legacyAuthTypes, fingerprint?.owner)
        } else stagePlan.legacyAuthTypes
        startLegacyAuth(legacyTypes, dialog?.preparedExtras, fingerprintUi = fingerprint)
    }

    private fun prepareDeferredSoftware(gate: DeferredSoftwarePreparation, ready: () -> Unit) {
        val input = builder.extras
        val timeout = preparationTimeout ?: return
        ExecutorHelper.startOnBackground {
            if (!gate.canContinue) return@startOnBackground
            try {
                SoftwareBiometricPromptRegistry.prepareInitial(
                    builder.getBiometricAuthRequest().type, builder.getContext(), { gate.canContinue },
                    enroll = false, input = input, timeout = timeout, includeBehavior = builder.includesBehavior()
                ) {
                    ExecutorHelper.post {
                        if (!gate.canContinue) return@post
                        prepareDeferredRoutes({ gate.canContinue }, gate.preparationCancellation) { prepared ->
                            admittedSoftwareRoutes = prepared.routes
                            deferredSkippedTags = prepared.skippedTags
                            deferredUserActionTypes = prepared.userActionTypes
                            ready()
                        }
                    }
                }
            } catch (error: Exception) {
                e(error)
                ExecutorHelper.post { if (gate.canContinue) ready() }
            } catch (error: LinkageError) {
                e(error)
                ExecutorHelper.post { if (gate.canContinue) ready() }
            }
        }
    }

    private data class PreparedDeferredRoutes(
        val routes: Map<BiometricType, SelectedBiometricRoute>,
        val skippedTags: Set<Int>,
        val userActionTypes: Set<BiometricType>
    )

    private fun prepareDeferredRoutes(
        isActive: () -> Boolean,
        cancellation: CancellationSignal,
        userActionTypes: Set<BiometricType>? = null,
        onFinished: (PreparedDeferredRoutes) -> Unit
    ) {
        val nativeTypes = nativePrimaryTypes
        val skipped = deferredSkippedTags.toMutableSet()
        val waiting = LinkedHashSet<BiometricType>()
        fun finish(routes: Map<BiometricType, SelectedBiometricRoute> = emptyMap()) {
            if (isActive()) onFinished(PreparedDeferredRoutes(routes, skipped.toSet(), waiting.toSet()))
        }
        fun <T> readStatus(read: () -> T, deliver: (Result<T>) -> Unit) = readOwnedAuthStatusWithDeadline(
            ExecutorHelper::startOnBackground, ExecutorHelper::post,
            { ExecutorHelper.postDelayed(it, DEFERRED_PREPARATION_TIMEOUT_MS) }, ExecutorHelper::removeCallbacks,
            isActive, read, deliver
        )
        val excluded = skipped.toSet()
        readStatus({
            eligibleDeferredSoftwareRoutes(nativeTypes, excluded).keys
                .filter { userActionTypes == null || it in userActionTypes }
        }) { selected ->
            val types = selected.getOrElse { error ->
                e(error)
                finish()
                return@readStatus
            }
            if (types.isEmpty() || userActionTypes != null && builder.getActivity() == null) {
                finish()
                return@readStatus
            }
            LegacyBiometric.prepareSoftwareModulesForAuthentication(
                builder.getBiometricAuthRequest(), types, false,
                builder.getDisabledModuleTags() + excluded,
                onModuleSkipped = { skipped.add(it.tag()) },
                callback = object : AbstractSoftwareBiometricManager.PreparationCallback() {
                    override fun onPrepared() {
                        val rejected = skipped.toSet()
                        val needsInteraction = waiting.toSet()
                        readStatus({
                            eligibleDeferredSoftwareRoutes(nativeTypes, rejected)
                                .filterKeys { it in types && it !in needsInteraction }
                        }) { routes ->
                            finish(routes.onFailure { e(it) }.getOrDefault(emptyMap()))
                        }
                    }

                    override fun onPreparationError(errMsgId: Int, errString: CharSequence?) = finish()
                    override fun onPreparationCanceled() = finish()
                },
                isActive = isActive,
                cancellationSignal = cancellation,
                onUserActionDeferred = if (userActionTypes == null) {
                    { module -> waiting.add(module.biometricMethod.biometricType) }
                } else null
            )
        }
    }

    private fun publishPreparedSoftware() {
        val excluded = LinkedHashSet<BiometricType>()
        applyDeferredSoftwareAdmission(
            deferredCandidatesAtStart, nativePrimaryTypes, admittedSoftwareRoutes.keys,
            { true }, { excluded.add(it) }
        )
        builder.publishDeferredRoutes(admittedSoftwareRoutes, excluded)
        availableTypesAtStart = availableTypesAtStart + admittedSoftwareRoutes.keys
    }

    private fun startDeferredUserAction() {
        detachSystemAuthCallback()
        val types = deferredUserActionTypes
        deferredUserActionTypes = emptySet()
        val token = authSessionToken
        val cancellation = CancellationSignal()
        userActionPreparation = cancellation
        builder.waitingForAuthWithoutPromptFragment = true
        prepareDeferredRoutes(
            { ownsActiveSession(token) && userActionPreparation === cancellation },
            cancellation, types
        ) { prepared ->
            userActionPreparation = null
            admittedSoftwareRoutes = admittedSoftwareRoutes + prepared.routes
            deferredSkippedTags = prepared.skippedTags
            publishPreparedSoftware()
            // Ready background routes can join a batch already capturing, without restarting it.
            if (parallelCapture?.types.orEmpty().any { it in remainingSecondaryTypes() }) {
                startParallelCapture(prepared.routes.keys.filter(::canPrepareInBackground))
            }
            checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, null, fromSystemPrompt = false)
        }
    }

    private fun cancelDeferredPreparation() {
        deferredPreparation?.cancel()
        val cancellation = userActionPreparation
        userActionPreparation = null
        deferredUserActionTypes = emptySet()
        builder.waitingForAuthWithoutPromptFragment = false
        cancellation?.cancel()
    }

    private fun eligibleDeferredSoftwareRoutes(
        nativeTypes: Set<BiometricType>,
        skipped: Set<Int>
    ): Map<BiometricType, SelectedBiometricRoute> {
        val sensors = BiometricSensorAccess(SensorCheckStage.CAPTURE)
        val input = builder.extras
        return builder.readDeferredSoftwareRoutes(nativeTypes, skipped.toSet()).filterValues { route ->
            sensors.canPrepareDeferred(route, input) &&
                route.module?.getModuleState()?.let {
                    it.managerAccessible && it.hardwarePresent && it.enrolled && !it.lockedOut && !it.permanentlyLocked
                } == true
        }
    }

    private fun startPreparedSoftware() {
        val types = unclaimedLegacyTypes(remainingSecondaryTypes()).filter { it in admittedSoftwareRoutes }
        val plan = planApi28StartAuthStage(
            remainingPrimaryTypes(), types, builder::selectedRoute,
            ::requiresReadyExtrasBeforeAuthentication,
            ::canPrepareInBackground
        )
        if (plan.backgroundPreparationTypes.isNotEmpty()) startParallelCapture(plan.backgroundPreparationTypes)
        startLegacyAuth(plan.legacyAuthTypes)
    }

    private fun canPrepareInBackground(type: BiometricType): Boolean =
        preparedSoftwareRuntime(type)?.supportsBackgroundPreparation(false) == true

    private fun startLegacySystemFingerprint(fingerprint: LegacyFingerprintUi?): Boolean {
        if (fingerprint?.owner != AuthenticationUiOwner.SYSTEM || !ownsActiveSession(authSessionToken)) return false
        if (legacySystemFingerprintActive) return true
        legacySystemFingerprintActive = true
        builder.systemPromptOwnsUi = true
        // FingerprintManager can own a system window without an AndroidX prompt fragment.
        builder.waitingForAuthWithoutPromptFragment = true
        detachSystemAuthCallback()
        foregroundFeedback?.setSystemPromptActive(true)
        val closingDialog = dialog
        dialog = null
        closingDialog?.dismissForStageHandoff()
        startLegacyAuth(listOf(BiometricType.BIOMETRIC_FINGERPRINT), fingerprintUi = fingerprint)
        return true
    }

    private fun startLegacyAuth(
        types: List<BiometricType>,
        extras: android.os.Bundle? = null,
        fingerprintUi: LegacyFingerprintUi? = legacyFingerprintUiFor(types)
    ) {
        if (types.isNotEmpty()) {
            val sessionToken = authSessionToken
            val legacyCallback = sessionLegacyAuthCallback ?: return
            val owner = legacySessionOwner
            val fingerprint = fingerprintUi?.takeIf { BiometricType.BIOMETRIC_FINGERPRINT in types }
            fingerprint?.let(fingerprintUiStage::start)
            val bundle = BundleBuilder.forLegacyPrompt(builder, extras, fingerprint)
            ExecutorHelper.postDelayed({
                if (!authSessionState.owns(sessionToken) || legacySessionOwner !== owner) return@postDelayed
                types.forEach(builder::trackSoftwareEnrollment)
                LegacyBiometric.authenticateOffMain(
                    owner,
                    builder.getCryptographyPurpose(),
                    dialog?.authPreview,
                    types,
                    legacyCallback,
                    bundle,
                    builder.getBiometricAuthRequest().provider,
                    builder.getDisabledModuleTags() + deferredSkippedTags,
                    builder.isCryptoFallbackAllowed(),
                    expectedFingerprintModule = fingerprint?.module,
                    onFingerprintRouteChanged = { result ->
                        if (legacySystemFingerprintActive) {
                            checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, result, fromSystemPrompt = false)
                        } else {
                            onPreAuthFailure(result)
                        }
                    },
                    appFlowDecryption = builder.getAppFlowDecryption(),
                    preparedModules = builder.preparedLegacyModules(types)
                ) { ownsActiveSession(sessionToken) && legacySessionOwner === owner }
            }, 0)
        }

    }

    private fun startParallelCapture(types: List<BiometricType>) {
        if (types.isEmpty() || !ownsActiveSession(authSessionToken)) return
        val sessionToken = authSessionToken
        val capture = parallelCapture ?: ParallelSoftwareCapture(emptySet()).also { parallelCapture = it }
        val added = capture.add(types)
        if (added.isEmpty()) return
        d("BiometricPromptApi28Impl.startParallelCapture(): $added")
        fun active() = authSessionState.owns(sessionToken) && parallelCapture === capture
        for (type in added) {
            if (!active()) break
            val delegate = preparedSoftwareRuntime(type)
                ?.createPrompt(
                SoftwareBiometricPromptHost(
                    context = builder.getContext().applicationContext,
                    builder = builder,
                    enroll = builder.enroll,
                    rootView = null,
                    callbacks = object : SoftwareBiometricPromptHost.Callbacks {
                        override fun isPromptActive() = active()
                        override fun onHelp(message: CharSequence) {
                            onStatus(SoftwarePromptStatus(message))
                        }
                        override fun onStatus(status: SoftwarePromptStatus) {
                            ExecutorHelper.post(Runnable {
                                if (!active()) return@Runnable
                                showSoftwareFeedback(status, type)
                            })
                        }
                        override fun onReady(extras: android.os.Bundle?) {
                            ExecutorHelper.post(Runnable {
                                if (!active()) return@Runnable
                                if (capture.complete(type) && type in remainingSecondaryTypes()) {
                                    startLegacyAuth(listOf(type), extras)
                                }
                            })
                        }
                        override fun onFailure(result: AuthenticationResult) {
                            ExecutorHelper.post(Runnable {
                                if (!active() || !capture.complete(type)) return@Runnable
                                checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, result, fromSystemPrompt = false)
                            })
                        }
                    }
                )
            )
            if (delegate == null) {
                checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR,
                    AuthenticationResult(type, reason = AuthenticationFailureReason.INTERNAL_ERROR), false)
                capture.complete(type)
            } else {
                parallelDelegates.add(delegate)
                delegate.start()
            }
        }
    }

    private fun showSoftwareFeedback(status: SoftwarePromptStatus, source: BiometricType? = null) {
        if (builder.getBiometricFeedbackOptions().enabled) foregroundFeedback?.show(source, status)
        else dialog?.onSoftwareStatus(status)
    }

    private fun updateSystemPromptStarted(started: Boolean) {
        systemPromptStarted.set(started)
        foregroundFeedback?.setSystemPromptActive(started || legacySystemFingerprintActive)
    }

    private fun remainingPrimaryTypes(): Set<BiometricType> {
        return nativePrimaryTypes
            .filterNotTo(LinkedHashSet()) { type -> authFinished.containsKey(type) }
    }

    private fun remainingSecondaryTypes(): Set<BiometricType> {
        val executable = builder.getAuthenticationExecutionTypes()
        return builder.getSecondaryAvailableTypes()
            .filterTo(LinkedHashSet()) { type ->
                type in executable && type !in nativePrimaryTypes && !authFinished.containsKey(type) &&
                        (deferredPreparation == null ||
                            builder.selectedRoute(type)?.provider != BiometricProviderType.SOFTWARE ||
                            type in admittedSoftwareRoutes) &&
                        builder.selectedRoute(type)?.usesBiometricPromptHardware == false
            }
    }

    private fun unclaimedLegacyTypes(types: Set<BiometricType>): Set<BiometricType> =
        parallelCapture?.unclaimed(types) ?: types

    private fun requiresReadyExtrasBeforeAuthentication(type: BiometricType): Boolean =
        preparedSoftwareRuntime(type)?.requiresReadyExtrasBeforeAuthentication == true

    // This route was checked by the background preflight or admitted deferred preparation.
    private fun preparedSoftwareRuntime(type: BiometricType) =
        (builder.selectedRoute(type)?.module as? SoftwareBiometricModule)?.runtime
            ?.takeIf { !it.isRetired && it.promptFactory?.biometricType == type }

    @SuppressLint("RestrictedApi")
    private fun showSystemUi(biometricPrompt: BiometricPrompt) {
        val sessionToken = authSessionToken
        if (!ownsActiveSession(sessionToken) || promptCryptoPreparation != null) return
        try {
            d("BiometricPromptApi28Impl.showSystemUi() $biometricPrompt")
            // Use the host that owns this AndroidX prompt, never a newly resumed Activity.
            val activity = biometricPromptHost
            if (activity == null || activity.isDestroyed || activity.isFinishing ||
                activity.supportFragmentManager.isStateSaved
            ) {
                callback?.onFailed(builder.getAllAvailableTypes().map {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.INTERNAL_ERROR,
                        description = if (activity?.supportFragmentManager?.isStateSaved == true) {
                            biometricStartAuthenticationDescription()
                        } else {
                            biometricActivityDestroyedDescription()
                        }
                    )
                }.toSet())
                return
            }
            val requestedPurpose = builder.getAuthenticationCryptographyPurpose()
            if (requestedPurpose?.requiresAppFlowDecryption(builder.getAppFlowDecryption()) == true) {
                if (builder.allowsAuthenticationCryptoFallback()) {
                    prepareAppFlowCrypto(biometricPrompt, activity, sessionToken, requestedPurpose)
                } else {
                    checkAuthResult(AuthResult.AuthResultState.FATAL_ERROR, AuthenticationResult(
                        BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.CRYPTO_ERROR,
                        description = biometricRequiredCryptoRejectedDescription()
                    ))
                }
                return
            }
            if (requestedPurpose == null) {
                pendingPromptCryptoObject.set(null)
                launchSystemPrompt(biometricPrompt, activity, sessionToken)
                return
            }

            val purpose = requestedPurpose.copy(initVector = requestedPurpose.initVector?.copyOf())
            val automaticVerification = builder.shouldVerifyAutomaticCrypto()
            preparePromptCrypto(activity, sessionToken, automaticVerification, {
                val key = if (automaticVerification) PROMPT_VERIFICATION_KEY else PROMPT_CRYPTO_KEY
                BiometricCryptoObjectHelper.prepareBiometricCryptoObject(key, purpose).takeIf { it.cipher != null }
                    ?: throw BiometricCryptoException("Missing biometric cipher")
            }) { prepared ->
                val cryptoObject = prepared.getOrElse { error ->
                    e("Crypto preparation failed", error.javaClass.simpleName)
                    callback?.onFailed(builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
                        AuthenticationResult(it, reason = AuthenticationFailureReason.CRYPTO_ERROR,
                            description = biometricRequiredCryptoRejectedDescription())
                    })
                    return@preparePromptCrypto
                }
                try {
                    pendingPromptCryptoObject.set(cryptoObject)
                    launchSystemPrompt(biometricPrompt, activity, sessionToken,
                        BiometricPrompt.CryptoObject(requireNotNull(cryptoObject.cipher)))
                    if (deferredPreparation?.isPending == false) startPreparedSoftware()
                } catch (error: Throwable) {
                    e("BiometricPromptApi28Impl.authenticate with CryptoObject failed", error.javaClass.simpleName)
                    pendingPromptCryptoObject.set(null)
                    if (builder.allowsAuthenticationCryptoFallback()) {
                        prepareAppFlowCrypto(biometricPrompt, activity, sessionToken, purpose)
                    } else {
                        checkAuthResult(
                            AuthResult.AuthResultState.FATAL_ERROR,
                            AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.CRYPTO_ERROR,
                                description = biometricRequiredCryptoRejectedDescription())
                        )
                    }
                }
            }
        } catch (error: BiometricCryptoException) {
            e("Crypto initialization failed", error.javaClass.simpleName)
            callback?.onFailed(builder.getAllAvailableTypes().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.CRYPTO_ERROR,
                    description = biometricRequiredCryptoRejectedDescription()
                )
            }.toSet())
        }
    }

    private fun launchSystemPrompt(
        prompt: BiometricPrompt,
        host: FragmentActivity,
        sessionToken: Long,
        crypto: BiometricPrompt.CryptoObject? = null
    ) {
        val info = biometricPromptInfo
        // Preparing crypto or constructing the prompt alone does not start a cancelable request.
        if (systemPromptCancellation == null) {
            systemPromptCancellation = AndroidXPromptCancellation(
                checkNotNull(promptScope).childFragmentManager, prompt
            ) { authSessionState.owns(sessionToken) }
        }
        systemPromptCancellation?.observe()
        if (crypto == null) prompt.authenticate(info) else prompt.authenticate(info, crypto)
        updateSystemPromptStarted(true)
    }

    private fun prepareAppFlowCrypto(
        prompt: BiometricPrompt,
        host: FragmentActivity,
        sessionToken: Long,
        purpose: BiometricCryptographyPurpose
    ) {
        val ownedPurpose = purpose.copy(initVector = purpose.initVector?.copyOf())
        val legacyRecord = builder.getAppFlowDecryption()?.legacyRecord
        preparePromptCrypto(host, sessionToken, automaticVerification = false, prepare = {
            BiometricCryptoObjectHelper.prepareAppFlowCryptoObject(PROMPT_CRYPTO_KEY, ownedPurpose, legacyRecord)
        }) { prepared ->
            runCatching {
                pendingPromptCryptoObject.set(prepared.getOrThrow())
                launchSystemPrompt(prompt, host, sessionToken)
                if (deferredPreparation?.isPending == false) startPreparedSoftware()
            }.onFailure { error ->
                pendingPromptCryptoObject.set(null)
                e("BiometricPromptApi28Impl app-flow crypto preparation failed", error.javaClass.simpleName)
                checkAuthResult(
                    AuthResult.AuthResultState.FATAL_ERROR,
                    AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.CRYPTO_ERROR,
                        description = biometricRequiredCryptoRejectedDescription())
                )
            }
        }
    }

    private fun preparePromptCrypto(
        host: FragmentActivity,
        sessionToken: Long,
        automaticVerification: Boolean,
        prepare: () -> BiometricCryptoObject,
        launch: (Result<BiometricCryptoObject>) -> Unit
    ) {
        val preparation = Any()
        promptCryptoPreparation = preparation
        prepareAuthenticationCrypto(
            registryKey = if (automaticVerification) null else PROMPT_CRYPTO_KEY,
            ownsRequest = { ownsActiveSession(sessionToken) && promptCryptoPreparation === preparation },
            prepare = prepare,
            onTimeout = {
                promptCryptoPreparation = null
                callback?.onFailed(builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
                    AuthenticationResult(it, reason = AuthenticationFailureReason.TIMEOUT)
                })
            },
            acceptOnMain = {
                // A stopped host must not publish the prepared key route, even if its session is current.
                promptCryptoPreparation = null
                val ready = host === biometricPromptHost && !host.isDestroyed && !host.isFinishing &&
                    !host.supportFragmentManager.isStateSaved
                if (!ready) callback?.onCanceled(emptySet())
                ready
            },
            onPrepared = launch
        )
    }

    private fun ownsActiveSession(token: Long): Boolean =
        authSessionState.owns(token) && builder.authFlowActive()

    private fun cancelDeferredResume() {
        deferredResume?.cancel()
        deferredResume = null
    }

    override fun stopAuth() {
        cancelDeferredResume()
        promptCryptoPreparation = null
        cancelDeferredPreparation()
        legacySystemFingerprintActive = false
        updateSystemPromptStarted(false)
        parallelCapture = null
        parallelDelegates.forEach { it.dispose() }
        parallelDelegates.clear()
        foregroundFeedback?.clear()
        legacySessionOwner = Any()
        e("BiometricPromptApi28Impl.stopAuth():")
        LegacyBiometric.cancelAuthentication()
        val cancellation = systemPromptCancellation
        systemPromptCancellation = null
        cancellation?.cancel()
    }

    override fun pauseAuth() {
        val dismissal = systemPromptCancellation?.pendingDismissal() ?: deferredResume
        detachSystemAuthCallback()
        callbackDispatchSessionToken.set(-1L)
        sessionLegacyAuthCallback = null
        stopAuth()
        deferredResume = dismissal
        pendingPromptCryptoObject.set(null)
        biometricPrompt = null
    }

    override fun cancelAuth() = finishCancellation(AuthenticationFailureReason.CANCELED_BY_USER)

    private fun finishCancellation(defaultReason: AuthenticationFailureReason) {
        try {
            e("BiometricPromptApi28Impl.cancelAuth()")
            val canceled = authSessionState.snapshot(authSessionToken)
            callback.dispatchCanceledOrFailed(canceled.ifEmpty {
                builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
                    AuthenticationResult(it, reason = defaultReason)
                }
            })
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
        if (!isOpened.get())
            return
        d("BiometricPromptApi28Impl.onUIClosed():")
        callback?.onUIClosed()
        isOpened.set(false)
    }

    private fun checkAuthResult(
        authResult: AuthResult.AuthResultState,
        module: AuthenticationResult?,
        fromSystemPrompt: Boolean = true
    ) {
        if (!isOpened.get()) return
        if (builder.systemPolicy.systemOnly && !fromSystemPrompt && authResult == AuthResult.AuthResultState.SUCCESS) {
            callback?.onFailed(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY,
                reason = AuthenticationFailureReason.INSUFFICIENT_TRUST)))
            return
        }
        d("BiometricPromptApi28Impl.checkAuthResult(): stage 1")
        if (fromSystemPrompt) updateSystemPromptStarted(false)
        val normalizedModule = normalizeCryptoResult(module, authResult)
        if (!fromSystemPrompt && normalizedModule?.type == BiometricType.BIOMETRIC_FINGERPRINT) {
            fingerprintUiStage.finish()
            if (legacySystemFingerprintActive) {
                legacySystemFingerprintActive = false
                builder.systemPromptOwnsUi = false
                foregroundFeedback?.setSystemPromptActive(systemPromptStarted.get())
            }
        }
        val normalizedAuthResult = if (normalizedModule?.reason == AuthenticationFailureReason.CRYPTO_ERROR) {
            AuthResult.AuthResultState.FATAL_ERROR
        } else {
            authResult
        }
        if (!fromSystemPrompt && normalizedModule != null) {
            val terminalStatus = if (normalizedAuthResult == AuthResult.AuthResultState.FATAL_ERROR) {
                normalizedModule.description?.takeIf { it.isNotBlank() }
                    ?.let { SoftwarePromptStatus(it, terminal = true) }
            } else null
            foregroundFeedback?.finishSource(normalizedModule.type,
                terminalStatus.takeIf { builder.getBiometricFeedbackOptions().enabled })
            if (!builder.getBiometricFeedbackOptions().enabled) {
                terminalStatus?.let { dialog?.onSoftwareStatus(it) }
            }
        }
        if (fromSystemPrompt) hardwareConfirmation = normalizedAuthResult
        val completedTypes = if (fromSystemPrompt) nativePrimaryTypes
            else setOfNotNull(normalizedModule?.type)
        val nativePromptOwnsFeedback = fromSystemPrompt && isAtLeastR &&
            builder.getAuthenticationCryptographyPurpose() == null
        for (m in completedTypes) {
            authFinished[m] = AuthResult(
                normalizedAuthResult,
                normalizedModule ?: AuthenticationResult(if (fromSystemPrompt) BiometricType.BIOMETRIC_ANY else m)
            )
            // SystemUI owns its icon animation, but only we can retire our notification.
            if (!nativePromptOwnsFeedback || builder.isNotificationEnabled()) BiometricNotificationManager.dismiss(m)
            if (!nativePromptOwnsFeedback) {
                if (AuthResult.AuthResultState.SUCCESS == normalizedAuthResult) {
                    IconStateHelper.successType(m)
                } else {
                    IconStateHelper.errorType(m)
                }
            }
        }
        dialog?.authFinishedCopy = authFinished
        d("BiometricPromptApi28Impl.checkAuthResult(): stage 2")
        if (completedTypes.isNotEmpty() && builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL && AuthResult.AuthResultState.SUCCESS == normalizedAuthResult) {
            Vibro.start()
        }

        d {
            "BiometricPromptApi28Impl.checkAuthResult.authFinished >> " +
                    "${builder.getBiometricAuthRequest()}: ${availableTypesAtStart - authFinished.keys}; " +
                    "($authFinished / $availableTypesAtStart)"
        }
        val error =
            authFinished.values.firstOrNull { it.authResultState == AuthResult.AuthResultState.FATAL_ERROR }
        val success =
            authFinished.values.firstOrNull { it.authResultState == AuthResult.AuthResultState.SUCCESS }
        d("BiometricPromptApi28Impl.checkAuthResult.authFinished << ${builder.getBiometricAuthRequest()}: $error/$success")
        // A failed/disabled route remains a requirement of this operation. Recomputing the
        // scope here could turn a failed voice enrollment into hardware-only success.
        val completionTypes = softwareEnrollTargetsAtStart.ifEmpty { availableTypesAtStart }
        if (builder.enroll && !fromSystemPrompt && normalizedAuthResult == AuthResult.AuthResultState.SUCCESS) {
            normalizedModule?.let { builder.markEnrollConfirmedResults(setOf(it)) }
        }
        val initialPreparationPending = deferredPreparation?.isPending == true
        val canStartUserAction = !initialPreparationPending &&
            hardwareConfirmation == AuthResult.AuthResultState.FATAL_ERROR && deferredUserActionTypes.isNotEmpty()
        val preparationPending = initialPreparationPending || userActionPreparation != null || canStartUserAction
        val completion = resolveApi28Completion(
            builder.getBiometricAuthRequest().confirmation,
            availableTypesAtStart,
            softwareEnrollTargetsAtStart,
            hardwareConfirmation,
            authFinished,
            softwarePreparationPending = preparationPending
        )
        if (completion != AuthenticationCompletion.PENDING) {
            if (completion == AuthenticationCompletion.SUCCEEDED) {
                val onlySuccess = authFinished.filter {
                    completionTypes.contains(it.key) && it.value.authResultState == AuthResult.AuthResultState.SUCCESS
                }
                val fixCryptoObjects = builder.getAuthenticationCryptographyPurpose()?.purpose == null
                d("BiometricPromptApi28Impl.checkAuthResult() -> onSucceeded")

                callback?.onSucceeded(onlySuccess.values.mapNotNullTo(LinkedHashSet()) { success ->
                    success.result?.let { if (fixCryptoObjects) it.withoutCrypto() else it }
                })
                cancelAuthentication()
            } else if (error != null) {
                e("BiometricPromptApi28Impl.checkAuthResult() -> onFailed ${authFinished.values.filter { it.authResultState == AuthResult.AuthResultState.FATAL_ERROR }}")
                callback?.onFailed(authFinished.values.filter { it.authResultState == AuthResult.AuthResultState.FATAL_ERROR }
                    .mapNotNull {
                        it.result
                    }.toSet())
                cancelAuthentication()
            }


        } else {
            continueLegacyUi(canStartUserAction, preparationPending)
        }
    }

    private fun continueLegacyUi(canStartUserAction: Boolean, preparationPending: Boolean) {
        if (legacySystemFingerprintActive) return
        val pending = remainingSecondaryTypes()
        val compatTypes = unclaimedLegacyTypes(pending)
        val fingerprint by lazy(LazyThreadSafetyMode.NONE) { legacyFingerprintUiFor(compatTypes) }
        if (!systemPromptStarted.get() && remainingPrimaryTypes().isEmpty() &&
            promptCryptoPreparation == null && userActionPreparation == null && startLegacySystemFingerprint(fingerprint)
        ) return
        if (canStartUserAction) {
            if (builder.getActivity() == null) cancelAuth() else startDeferredUserAction()
        } else if (promptCryptoPreparation == null && !preparationPending && shouldShowPostSystemCompatDialog(
                systemPromptStarted = systemPromptStarted.get(),
                hasPendingLegacyRoute = compatTypes.isNotEmpty()
            )
        ) {
            builder.waitingForAuthWithoutPromptFragment = false
            if (dialog == null) {
                dialog = createCompatDialog(compatTypes, fingerprint).apply {
                    legacyUiTypes = compatTypes
                    authFinishedCopy = authFinished
                }
            }
            dialog?.showDialog()
        } else if (!systemPromptStarted.get() && pending.isNotEmpty()) {
            // A background capture can outlive the native fragment without opening another window.
            builder.waitingForAuthWithoutPromptFragment = true
        }
    }

    private fun normalizeCryptoResult(
        module: AuthenticationResult?,
        authResult: AuthResult.AuthResultState
    ): AuthenticationResult? {
        if (authResult != AuthResult.AuthResultState.SUCCESS ||
            builder.getAuthenticationCryptographyPurpose() == null ||
            module.hasAcceptedCrypto(builder.allowsAuthenticationCryptoFallback())
        ) {
            return module
        }
        return AuthenticationResult(
            module?.type ?: BiometricType.BIOMETRIC_ANY,
            reason = AuthenticationFailureReason.CRYPTO_ERROR,
            description = biometricRequiredCryptoMissingDescription()
        )
    }

    private fun createCompatDialog(
        types: Collection<BiometricType>,
        legacyFingerprint: LegacyFingerprintUi? = legacyFingerprintUiFor(types)
    ): BiometricPromptCompatDialogImpl {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val route = if (fingerprint in types) builder.selectedRoute(fingerprint) else null
        val nativeFingerprint = route?.usesBiometricPromptHardware == true
        legacyFingerprint?.let(fingerprintUiStage::start)
        val useUnderDisplayLayout = if (nativeFingerprint) {
            builder.preparedFingerprintSensor?.placement == FingerprintSensorPlacement.UNDER_DISPLAY
        } else legacyFingerprint?.usesUnderDisplayLayout == true
        return BiometricPromptCompatDialogImpl(
            builder, this, useUnderDisplayLayout
        ).apply {
            hideWhenWindowUnfocused = legacyFingerprint?.decision?.hideCompatWhenUnfocused == true
        }
    }

    private fun legacyFingerprintUiFor(types: Collection<BiometricType>): LegacyFingerprintUi? {
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        if (fingerprint !in types || builder.selectedRoute(fingerprint)?.usesBiometricPromptHardware == true) return null
        val module = builder.preparedLegacyModule(fingerprint) ?: return null
        return fingerprintUiStage.resolve(module) { builder.legacyFingerprintUi(module) }
    }
}
