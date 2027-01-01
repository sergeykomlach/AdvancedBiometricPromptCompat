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

package dev.skomlach.biometric.compat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.CallSuper
import androidx.annotation.ColorInt
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import androidx.core.os.CancellationSignal
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import dev.skomlach.biometric.compat.crypto.AppFlowDecryption
import dev.skomlach.biometric.compat.crypto.CryptographyManager
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptRegistry
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.EnrollmentRollbackSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.impl.AuthenticationUiBackend
import dev.skomlach.biometric.compat.impl.canConfirmSystemModalities
import dev.skomlach.biometric.compat.impl.BiometricPromptApi28Impl
import dev.skomlach.biometric.compat.impl.BiometricPromptGenericImpl
import dev.skomlach.biometric.compat.impl.BehaviorFirstBiometricPromptImpl
import dev.skomlach.biometric.compat.impl.BiometricPromptSilentImpl
import dev.skomlach.biometric.compat.impl.IBiometricPromptImpl
import dev.skomlach.biometric.compat.impl.InitialSoftwarePreparationWait
import dev.skomlach.biometric.compat.impl.LegacyFingerprintUi
import dev.skomlach.biometric.compat.impl.NATIVE_LOCKOUT_STATUS_TIMEOUT_MS
import dev.skomlach.biometric.compat.impl.canPrepareSoftwareAlongsideNative
import dev.skomlach.biometric.compat.impl.resolveAuthenticationUiOwner
import dev.skomlach.biometric.compat.impl.resolveLegacyFingerprintUi
import dev.skomlach.biometric.compat.impl.credentials.CredentialsRequestFragment
import dev.skomlach.biometric.compat.impl.dialogs.CREDENTIAL_STATUS_TIMEOUT_MS
import dev.skomlach.biometric.compat.impl.dialogs.UntrustedAccessibilityFragment
import dev.skomlach.biometric.compat.impl.dialogs.trustedCredentialAccessibilityGeneration
import dev.skomlach.biometric.compat.impl.permissions.InitiateSystemBiometricEnrollFragment
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.BiometricTitle
import dev.skomlach.biometric.compat.utils.CheckBiometricUI
import dev.skomlach.biometric.compat.utils.DeviceUnlockedReceiver
import dev.skomlach.biometric.compat.utils.DevicesWithKnownBugs
import dev.skomlach.biometric.compat.utils.DialogMainColor
import dev.skomlach.biometric.compat.utils.FingerprintSensorEvidence
import dev.skomlach.biometric.compat.utils.HardwareAccessImpl
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.compat.utils.SystemBiometricUiStatus
import dev.skomlach.biometric.compat.utils.TruncatedTextFix
import dev.skomlach.biometric.compat.impl.dialogs.SystemBiometricDialogResources
import dev.skomlach.biometric.compat.utils.WideGamutBug
import dev.skomlach.biometric.compat.utils.activityView.ActivityViewWatcher
import dev.skomlach.biometric.compat.utils.activityView.ForegroundFeedbackSession
import dev.skomlach.biometric.compat.custom.BiometricFeedbackOptions
import dev.skomlach.biometric.compat.custom.VoicePcmInput
import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy
import dev.skomlach.biometric.compat.custom.captureTrust
import dev.skomlach.biometric.compat.utils.activityView.IconStateHelper
import dev.skomlach.biometric.compat.utils.appstate.AppBackgroundDetector
import dev.skomlach.biometric.compat.utils.hardware.PlatformFaceSupport
import dev.skomlach.biometric.compat.utils.hardware.withBiometricDiscovery
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationManager
import dev.skomlach.biometric.compat.utils.themes.DarkLightThemes
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.device.DeviceInfo
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.Utils
import dev.skomlach.common.multiwindow.MultiWindowSupport
import dev.skomlach.common.permissions.PermissionUtils
import dev.skomlach.common.permissionui.PermissionsFragment
import dev.skomlach.common.permissionui.notification.NotificationPermissionsHelper
import dev.skomlach.common.protection.A11yDetection
import dev.skomlach.common.protection.HookDetection
import dev.skomlach.common.statusbar.StatusBarTools
import dev.skomlach.common.translate.LocalizationHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.nio.charset.Charset
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BiometricPromptCompat private constructor(private val builder: Builder) {
    companion object {
        private const val PREFLIGHT_STATUS_TIMEOUT_MS = 5_000L
        private const val TERMINAL_STATUS_TIMEOUT_MS = 5_000L
        private const val EXTRA_VOICE_EMBEDDING = "voice.embedding"
        private const val EXTRA_VOICE_PHRASE = "voice.phrase"
        private val reference = AtomicBoolean(false)

        /** Best-effort local signal, not attestation. A positive detection lasts for this process. */
        @JvmStatic
        fun hasDetectedRuntimeHooks(): Boolean = reference.get()

        private fun scanRuntimeHooks(onComplete: () -> Unit = {}) {
            HookDetection.detect(object : HookDetection.HookDetectionListener {
                override fun onDetected(flag: Boolean) {
                    if (flag) reference.set(true)
                    onComplete()
                }
            })
        }
        var API_ENABLED = true
            private set

        init {
            if (API_ENABLED) {
                if (!AppCompatDelegate.isCompatVectorFromResourcesEnabled())
                    AppCompatDelegate.setCompatVectorFromResourcesEnabled(true)
            }
        }

        @JvmStatic
        fun apiEnabled(enabled: Boolean) {
            API_ENABLED = enabled
        }

        private val availableAuthRequestsLock = Any()
        private var availableAuthRequests: List<BiometricAuthRequest>? = null

        internal fun invalidateAvailableAuthRequests() {
            synchronized(availableAuthRequestsLock) {
                availableAuthRequests = null
            }
        }

        /**
         * Returns supported requests, excluding software capture blocked by current sensor policy.
         * Query again after returning from settings. Pass the returned request, including its provider,
         * to authenticate or enroll.
         */
        @JvmStatic
        fun getAvailableAuthRequests(): List<BiometricAuthRequest> = withBiometricDiscovery {
            if (!API_ENABLED) return@withBiometricDiscovery emptyList()
            val cached = synchronized(availableAuthRequestsLock) {
                val initialized = isInitialized
                availableAuthRequests ?: BiometricManagerCompat.discoverAvailableAuthRequests().also {
                    // An early caller can see cached hardware state before software is registered.
                    // Keep that provisional result out of the process-wide candidate cache.
                    if (initialized && it.isNotEmpty()) availableAuthRequests = it
                }
            }
            // An external reader can first appear after discovery, including when USB data is re-enabled.
            val any = BiometricAuthRequest.default()
            val fingerprint = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
            val legacyFingerprint = fingerprint.withApi(BiometricApi.LEGACY_API)
            val candidates = if (legacyFingerprint !in cached &&
                LegacyBiometric.getAvailableBiometricModules(fingerprint.type, BiometricProviderType.SOFTWARE).isNotEmpty() &&
                BiometricManagerCompat.isHardwareDetected(legacyFingerprint.withProvider(BiometricProviderType.SOFTWARE))
            ) {
                (cached + listOf(any, fingerprint, legacyFingerprint)).distinct()
            } else cached

            val sensors = BiometricSensorAccess()
            val available = filterSupportedAuthRequests(
                candidates,
                preferSystemFace = { LegacyBiometric.platformFaceSupport() == PlatformFaceSupport.SUPPORTED },
                hasLegacyHardware = { type ->
                    val hardware = LegacyBiometric.getSelectedBiometricModule(
                        type, BiometricProviderType.HARDWARE, enroll = true
                    )
                    hardware != null && !sensors.blocks(hardware)
                },
                fallbackPriority = { type, provider ->
                    LegacyBiometric.getSelectedBiometricModule(type, provider, enroll = true)
                        ?.takeUnless { sensors.blocks(it) }?.priority
                },
                hasSystemHardware = { type ->
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        BiometricManagerCompat.getAuthSnapshot(
                            any.withType(type).withApi(BiometricApi.BIOMETRIC_API)
                                .withProvider(BiometricProviderType.HARDWARE)
                        ).state.hardwareDetected
                }
            )
            // A system prompt may be available even when no typed request can be advertised.
            if (available.singleOrNull() == any &&
                !BiometricManagerCompat.isHardwareDetected(any.withProvider(BiometricProviderType.HARDWARE))
            ) return@withBiometricDiscovery emptyList()
            available.sortedBy { it.toString() }
        }

        private val automaticSystemEnrollment = ThreadLocal<Boolean>()

        private fun deferSystemEnrollmentDecision(): Boolean {
            // Kotlin evaluates the Boolean default before calling setupBiometric on this thread.
            automaticSystemEnrollment.set(true)
            return true
        }

        @JvmStatic
        fun logging(
            enabled: Boolean
        ) {
            if (!API_ENABLED)
                return
//            AbstractBiometricModule.DEBUG_MANAGERS = enabled
            LogCat.DEBUG = enabled
            BiometricLoggerImpl.DEBUG = enabled
        }

        private val pendingTasks: MutableList<Runnable?> =
            Collections.synchronizedList(ArrayList<Runnable?>())
        private var isBiometricInit = AtomicBoolean(false)
        var isInitialized = false
            get() = isBiometricInit.get()
            private set
        private var initInProgress = AtomicBoolean(false)
        @Volatile var deviceInfo: DeviceInfo? = null
        private var authFlowInProgress = AtomicBoolean(false)
        private val authFlowGeneration = AtomicLong(0)
        var initStart = SystemClock.elapsedRealtime()
        private val configurationObserverRegistered = AtomicBoolean(false)
        private val prefetchLock = Any()
        private var prefetchJob: Job? = null

        internal fun init(execute: Runnable? = null) {
            if (!API_ENABLED)
                return
            if (Looper.getMainLooper().thread !== Thread.currentThread())
                throw IllegalThreadStateException("Main Thread required")

            SystemBiometricDialogResources.warmUp(AndroidContext.appContext)

            if (isInitialized) {
                BiometricLoggerImpl.d("BiometricPromptCompat.init() - ready")
                execute?.let { ExecutorHelper.post(it) }
            } else {
                if (initInProgress.get()) {
                    BiometricLoggerImpl.d("BiometricPromptCompat.init() - pending")
                    pendingTasks.add(execute)
                } else {
                    initStart = SystemClock.elapsedRealtime()
                    isBiometricInit.set(false)
                    initInProgress.set(true)
                    pendingTasks.add(execute)
                    BiometricLoggerImpl.d("BiometricPromptCompat.init() for ${AndroidContext.appContext.packageName}")
                    scanRuntimeHooks()
                    startBiometricInit()
                    ExecutorHelper.startOnBackground {
                        DeviceUnlockedReceiver.registerDeviceUnlockListener()
                    }
                    prefetchLocalizationStrings()
                }
            }
        }

        private fun prefetchLocalizationStrings() {
            try {
                val stringIds: Array<Int> =
                    R.string::class.java
                        .fields
                        .asSequence()
                        .filter { it.type == Int::class.javaPrimitiveType }
                        .filter { it.name.startsWith("biometriccompat_") }
                        .mapNotNull { field ->
                            try {
                                field.getInt(null)
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        .toList()
                        .toTypedArray()
                LogCat.log("BiometricPromptCompat", "LocalizationHelper.prefetch")
                scheduleLocalizationPrefetch(stringIds)
                if (configurationObserverRegistered.compareAndSet(false, true)) {
                    ExecutorHelper.post {
                        AndroidContext.configurationLiveData.observeForever {
                            SystemBiometricDialogResources.warmUp(AndroidContext.appContext)
                            LogCat.log(
                                "BiometricPromptCompat",
                                "observeForever -> LocalizationHelper.prefetch"
                            )
                            scheduleLocalizationPrefetch(stringIds)
                        }
                    }
                }
            } catch (e: Throwable) {
                LogCat.logException(e)
            }
        }

        private fun scheduleLocalizationPrefetch(stringIds: Array<Int>) {
            synchronized(prefetchLock) {
                prefetchJob?.cancel()
                prefetchJob = ExecutorHelper.scope.launch {
                    try {
                        LocalizationHelper.prefetch(
                            AndroidContext.appContext,
                            *stringIds
                        )
                    } catch (e: Throwable) {
                        LogCat.logException(e, "BiometricPromptCompat.prefetch")
                    }
                }
            }
        }

        @MainThread
        @JvmStatic
        private fun startBiometricInit() {
            LegacyBiometric.init(object : LegacyBiometricInitListener {
                override fun initFinished(
                    method: BiometricMethod,
                    module: BiometricModule?
                ) {
                }

                override fun onBiometricReady() {
                    completeBiometricInitialization(
                        dispatchBackground = ExecutorHelper::startOnBackground,
                        dispatchMain = ExecutorHelper::post,
                        loadSoftware = {
                            BiometricManagerCompat.loadNonHardwareBiometrics()
                            runCatching { BiometricErrorLockoutPermanentFix.retryPendingCredentialReset() }
                                .onFailure { BiometricLoggerImpl.e(it) }
                        }
                    ) {
                        BiometricLoggerImpl.e("BiometricPromptCompat initialized in ${SystemClock.elapsedRealtime() - initStart} ms")
                        isBiometricInit.set(true)
                        initInProgress.set(false)

                        val tasks = synchronized(pendingTasks) {
                            pendingTasks.toList().also { pendingTasks.clear() }
                        }
                        for (task in tasks) {
                            task?.let { ExecutorHelper.post(it) }
                        }
                    }
                }
            })
        }
    }


    private val implementationCache = AuthFlowRouteCache<Unit, IBiometricPromptImpl>()
    private val backgroundDetectorCache = AuthFlowRouteCache<Unit, AppBackgroundDetector>()
    private val impl: IBiometricPromptImpl get() = implementationCache.getOrPut(Unit) {
        if (!builder.enroll && BiometricType.BIOMETRIC_BEHAVIOR in builder.getAuthenticationExecutionTypes()) {
            BehaviorFirstBiometricPromptImpl(builder, ::createBackend)
        } else createBackend()
    }

    private fun createBackend(): IBiometricPromptImpl {
        val isBiometricPrompt = shouldUseBiometricPromptImpl()
        BiometricLoggerImpl.d(
            "BiometricPromptCompat.IBiometricPromptImpl - " +
                    "$isBiometricPrompt"
        )
        if (builder.systemPolicy.systemOnly) return BiometricPromptApi28Impl(builder)
        val iBiometricPromptImpl = if (builder.isSilentAuthEnabled())
            BiometricPromptSilentImpl(builder)
        else if (isBiometricPrompt) {
            BiometricPromptApi28Impl(builder)
        } else {
            BiometricPromptGenericImpl(builder)
        }
        return iBiometricPromptImpl
    }
    private val appBackgroundDetector: AppBackgroundDetector get() = backgroundDetectorCache.getOrPut(Unit) {
        AppBackgroundDetector(impl) {
            if (!builder.forceDeviceCredential()) {
                BiometricLoggerImpl.e("BiometricPromptCompat.AppBackgroundDetector()")
                cancelCurrentFlow()
            }
        }
    }
    private var startTs = 0L
    private var startTsImpl = 0L
    private var credentialStageStarted = false
    private var confirmedCredentialGeneration: Long? = null
    private val canceledAuthFlowGeneration = AtomicLong(-1L)
    private val ownedAuthFlowGeneration = AtomicLong(-1L)
    @Volatile private var activeCompletion: AuthFlowCompletion? = null
    private var activeAuthCallback: AuthenticationCallback? = null
    private var implementationStarted = false
    private var awaitingSystemEnrollment = false
    private var cancelOwnedUi: (() -> Unit)? = null
    private var initialSoftwarePreparation: InitialSoftwarePreparationWait? = null
    private var modulePreparationCancellation: CancellationSignal? = null

    private val authStartup = AuthStartup { start ->
        if (Looper.myLooper() == Looper.getMainLooper()) start()
        else ExecutorHelper.post { start() }
    }

    private fun startOnMain(
        callbackOuter: AuthenticationCallback,
        start: (AuthenticationCallback, isCanceled: () -> Boolean) -> Unit
    ) {
        val callback = callbackOuter.withMainThreadDelivery()
        authStartup.submit(
            onCanceled = {
                callback.onCanceled(emptyEffectiveBiometricCancellationResults(builder.availableTypesForCancellation()))
            },
            start = { isCanceled -> start(callback, isCanceled) }
        )
    }

    fun setupBiometric(
        callbackOuter: AuthenticationCallback,
        enrollNewHardwareBiometric: Boolean = deferSystemEnrollmentDecision()
    ) {
        val decideSystemEnrollment = automaticSystemEnrollment.get() == true
        automaticSystemEnrollment.remove()
        startOnMain(callbackOuter) { callback, isCanceled ->
            setupBiometricOnMain(callback, enrollNewHardwareBiometric, decideSystemEnrollment, isCanceled)
        }
    }

    private fun setupBiometricOnMain(
        callback: AuthenticationCallback,
        enrollNewHardwareBiometric: Boolean,
        decideSystemEnrollment: Boolean,
        isCanceled: () -> Boolean
    ) {
        if (!authFlowInProgress.tryStartAuthFlow()) {
            callback.onCanceled(builder.availableTypesForCancellation().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.BIOMETRIC_ALREADY_STARTED
                )
            }.toSet())
            return
        }
        val authFlowId = authFlowGeneration.incrementAndGet()
        ownedAuthFlowGeneration.set(authFlowId)
        implementationCache.beginFlow(authFlowId)
        backgroundDetectorCache.beginFlow(authFlowId)
        // Configure mutable builder state only after this call owns the shared flow gate.
        builder.enroll = true
        awaitingSystemEnrollment = false
        builder.resetEnrollSessionState()
        builder.beginAuthFlow(authFlowId) { if (isCurrentAuthFlow(authFlowId)) cancelCurrentFlow() }
        builder.authFlowActive = { isCurrentAuthFlow(authFlowId) }
        activeAuthCallback = callback
        activeCompletion = null
        implementationStarted = false
        if (isCanceled()) {
            cancelByUser()
            return
        }
        if (rejectsSystemPolicy(callback, authFlowId)) return
        if (!API_ENABLED) {
            val failureResults = builder.availableTypesForCancellation().map {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.NO_HARDWARE,
                        description = biometricApiDisabledDescription()
                    )
                }.toSet()
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callback.onFailed(failureResults) }
            )
            return
        }
        readFlowStatus(authFlowId, read = {
            val request = builder.getBiometricAuthRequest()
            val openSettings = if (decideSystemEnrollment) {
                needsAutomaticSystemEnrollment(request) { BiometricManagerCompat.getAuthSnapshot(it).state }
            } else {
                enrollNewHardwareBiometric &&
                        BiometricManagerCompat.getAuthSnapshot(
                            request.withProvider(BiometricProviderType.HARDWARE)
                        ).state.hardwareDetected
            }
            val enrolled = if (openSettings) builder.getEnrolledHardwareScopeTypes() else emptySet()
            openSettings to enrolled
        }) { (openSettings, enrolled) ->
            awaitingSystemEnrollment = openSettings
            continueSetupWhenReady(callback, authFlowId, openSettings, enrolled)
        }
    }

    private fun continueSetupWhenReady(
        callback: AuthenticationCallback,
        authFlowId: Long,
        requestSystemEnrollment: Boolean,
        enrolledHardwareBeforeSystemSetup: Set<BiometricType>
    ) {
        val continueSetup: () -> Unit = {
            builder.invalidateSelectedRoutes()
            awaitingSystemEnrollment = false
            readFlowStatus(authFlowId, read = {
                val enrolled = if (requestSystemEnrollment) builder.getEnrolledHardwareScopeTypes() else emptySet()
                enrolled to builder.hasSoftwareEnrollTargets()
            }) { (enrolledHardware, hasSoftwareTargets) ->
                val newlyEnrolledHardware = if (requestSystemEnrollment) {
                    enrolledHardware - enrolledHardwareBeforeSystemSetup
                } else emptySet()
                val continuation = resolveBiometricSetupContinuation(
                    hardwareEnrollmentStillRequired = requestSystemEnrollment && enrolledHardware.isEmpty(),
                    hasSoftwareEnrollmentTargets = hasSoftwareTargets,
                    hardwareEnrolledThisRun = newlyEnrolledHardware.isNotEmpty(),
                    requiresCrypto = builder.getCryptographyPurpose() != null
                )
                BiometricLoggerImpl.d("BiometricPromptCompat.setup continuation=$continuation")
                when (continuation) {
                    BiometricSetupContinuation.CANCELED -> {
                        val results = emptyEffectiveBiometricCancellationResults(builder.getEnrollScopeTypes())
                        dispatchAfterFlowFinished(
                            finishFlow = { finishAuthFlow(authFlowId) },
                            dispatch = { callback.onCanceled(results) }
                        )
                    }
                    BiometricSetupContinuation.COMPLETE_SYSTEM_ENROLLMENT -> {
                        builder.markEnrollConfirmedTypes(newlyEnrolledHardware)
                        finishAndDispatchEnrollTerminalOutcome(
                            authFlowId = authFlowId,
                            callback = callback,
                            successResults = enrolledHardware.mapTo(LinkedHashSet()) { AuthenticationResult(it) }
                        )
                    }
                    BiometricSetupContinuation.ENROLL_SOFTWARE,
                    BiometricSetupContinuation.CONFIRM_HARDWARE -> {
                        // Hardware setup confirms existing templates using the ordinary auth route.
                        // Only software providers receive the flag that creates a new enrollment.
                        builder.enroll = continuation == BiometricSetupContinuation.ENROLL_SOFTWARE
                        builder.invalidateSelectedRoutes()
                        runAuthPreflight(
                            callback = callback,
                            authFlowId = authFlowId,
                            authTask = {
                                // A denied software permission may leave only hardware confirmation.
                                if (builder.enroll && !builder.hasSoftwareEnrollTargets()) {
                                    builder.enroll = false
                                    builder.invalidateSelectedRoutes()
                                    readFlowStatus(authFlowId, builder::prepareRoutes) {
                                        startAuth(callback, authFlowId, preflightCompleted = true)
                                    }
                                } else if (builder.enroll) {
                                    confirmRequiredEnrollmentCredential(callback, authFlowId)
                                } else {
                                    startAuth(callback, authFlowId, preflightCompleted = true)
                                }
                            },
                            requestNotificationPermission = true
                        )
                    }
                }
            }
        }
        waitUntilReadyForAuth(callback, SystemClock.elapsedRealtime(), authFlowId) { _, _ ->
            if (requestSystemEnrollment) {
                val activity = builder.getActivity()
                if (activity == null) {
                    cancelCurrentFlow()
                } else {
                    cancelOwnedUi = InitiateSystemBiometricEnrollFragment.launchOwned(
                        activity, builder.getBiometricAuthRequest()
                    ) { returned ->
                        if (isCurrentAuthFlow(authFlowId)) {
                            cancelOwnedUi = null
                            if (returned) continueSetup() else cancelCurrentFlow(AuthenticationFailureReason.CANCELED_BY_USER)
                        }
                    }
                }
            } else {
                continueSetup.invoke()
            }
        }
    }

    private fun confirmRequiredEnrollmentCredential(callback: AuthenticationCallback, authFlowId: Long) {
        val context = builder.getContext()
        val ownsFlow = authFlowOwner(authFlowId)

        fun launchCredential(host: FragmentActivity, settingsGeneration: Long) {
            val canConfirm = { ownsFlow() && settingsGeneration == A11yDetection.settingsGeneration }
            val requestedAt = SystemClock.elapsedRealtime()
            cancelOwnedUi = CredentialsRequestFragment.launchOwned(
                host,
                LocalizationHelper.getLocalizedString(host, R.string.biometriccompat_reenrollment_credentials_title),
                LocalizationHelper.getLocalizedString(host, R.string.biometriccompat_reenrollment_credentials_message),
                useSystemBiometricPrompt = true,
                canLaunch = canConfirm
            ) { verified ->
                if (!ownsFlow()) return@launchOwned
                cancelOwnedUi = null
                val proof = EnrollmentCredentialProof.confirmed(verified, canConfirm, requestedAt)
                if (proof == null) {
                    val canceled = if (!canConfirm()) untrustedAccessibilityResults() else {
                        emptyEffectiveBiometricCancellationResults(builder.getEnrollScopeTypes())
                    }
                    dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, { callback.onCanceled(canceled) })
                    return@launchOwned
                }
                builder.enrollmentCredentialProof = proof
                startAuth(callback, authFlowId, preflightCompleted = true)
            }
        }

        readFlowStatus(authFlowId, read = {
            val requiresConfirmation = builder.requiresEnrollmentCredential()
            val generation = if (requiresConfirmation) trustedCredentialAccessibilityGeneration(context) else null
            requiresConfirmation to generation
        }, timeoutMillis = CREDENTIAL_STATUS_TIMEOUT_MS) { (requiresConfirmation, generation) ->
            val host = builder.getActivity()
            if (!requiresConfirmation) {
                startAuth(callback, authFlowId, preflightCompleted = true)
            } else if (host == null) {
                cancelCurrentFlow()
            } else if (generation != null && generation == A11yDetection.settingsGeneration) {
                launchCredential(host, generation)
            } else {
                cancelOwnedUi = UntrustedAccessibilityFragment.launchOwned(host, null, canLaunchSettings = ownsFlow) {
                    if (!ownsFlow()) return@launchOwned
                    cancelOwnedUi = null
                    val currentHost = builder.getActivity()
                    if (it != null && currentHost != null) {
                        launchCredential(currentHost, it)
                    } else {
                        dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, {
                            callback.onCanceled(untrustedAccessibilityResults())
                        })
                    }
                }
            }
        }
    }


    private fun finishAndDispatchEnrollTerminalOutcome(
        authFlowId: Long,
        callback: AuthenticationCallback,
        failureResults: Set<AuthenticationResult> = emptySet(),
        canceledResults: Set<AuthenticationResult> = emptySet(),
        successResults: Set<AuthenticationResult>? = null
    ) {
        val confirmedTypes = builder.getConfirmedEnrollTypes()
        val rollbackEligibleTypes = builder.getRollbackEligibleEnrollTypes()
        readFlowStatus(authFlowId, read = {
            resolveEnrollSessionOutcome(
                confirmation = builder.getBiometricAuthRequest().confirmation,
                scopeTypes = builder.getCurrentEnrollCompletionTypes().ifEmpty { builder.getEnrollScopeTypes() },
                successResults = successResults ?: builder.getPreSatisfiedEnrollResults(),
                confirmedTypes = confirmedTypes,
                failureResults = failureResults,
                canceledResults = canceledResults,
                rollbackEligibleTypes = rollbackEligibleTypes,
                terminal = true
            )
        }) { outcome ->
            val dispatchOutcome = {
                if (isCurrentAuthFlow(authFlowId)) {
                    if (builder.getActivity() == null) {
                        cancelCurrentFlow()
                    } else {
                        val hookFailure = if (outcome.status == EnrollTerminalStatus.SUCCEEDED) {
                            callback.hookFailureOrNull(outcome.results)
                        } else null
                        dispatchAfterFlowFinished(
                            finishFlow = { finishAuthFlow(authFlowId) },
                            dispatch = {
                                when (outcome.status) {
                                    EnrollTerminalStatus.SUCCEEDED -> {
                                        if (hookFailure != null) callback.onFailed(hookFailure)
                                        else callback.onSucceeded(outcome.results)
                                    }
                                    EnrollTerminalStatus.FAILED -> callback.onFailed(outcome.results)
                                    EnrollTerminalStatus.CANCELED -> callback.onCanceled(outcome.results)
                                    EnrollTerminalStatus.CONTINUE -> callback.onFailed(canceledResults)
                                }
                            }
                        )
                    }
                }
            }
            if (outcome.status == EnrollTerminalStatus.SUCCEEDED) scanRuntimeHooks(dispatchOutcome)
            else dispatchOutcome()
        }
    }

    fun authenticate(callbackOuter: AuthenticationCallback) = startOnMain(callbackOuter, ::authenticateOnMain)

    private fun authenticateOnMain(callback: AuthenticationCallback, isCanceled: () -> Boolean) {
        val authStartedAt = SystemClock.uptimeMillis()
        BiometricLoggerImpl.d("BiometricPromptCompat.authenticate() stage1")
        startTs = SystemClock.elapsedRealtime()
        if (!authFlowInProgress.tryStartAuthFlow()) {
            callback.onCanceled(builder.availableTypesForCancellation().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.BIOMETRIC_ALREADY_STARTED
                )
            }.toSet())
            return
        }
        val authFlowId = authFlowGeneration.incrementAndGet()
        BiometricLoggerImpl.d {
            "BiometricDialogTiming: auth_start uptimeMs=$authStartedAt flow=$authFlowId"
        }
        ownedAuthFlowGeneration.set(authFlowId)
        implementationCache.beginFlow(authFlowId)
        backgroundDetectorCache.beginFlow(authFlowId)
        builder.enroll = false
        awaitingSystemEnrollment = false
        builder.beginAuthFlow(authFlowId) { if (isCurrentAuthFlow(authFlowId)) cancelCurrentFlow() }
        builder.authFlowActive = { isCurrentAuthFlow(authFlowId) }
        activeAuthCallback = callback
        activeCompletion = null
        implementationStarted = false
        if (isCanceled()) {
            cancelByUser()
            return
        }

        if (rejectsSystemPolicy(callback, authFlowId)) return
        if (!API_ENABLED) {
            val failureResults = builder.availableTypesForCancellation().map {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.NO_HARDWARE,
                        description = biometricApiDisabledDescription()
                    )
                }.toSet()
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callback.onFailed(failureResults) }
            )
            return
        }
        if (builder.getActivity() == null) {
            BiometricLoggerImpl.e(
                IllegalStateException(),
                LocalizationHelper.getLocalizedString(
                    builder.getContext(),
                    R.string.biometriccompat_window_error
                )

            )
            val failureResults = builder.availableTypesForCancellation().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.INTERNAL_ERROR,
                    description = LocalizationHelper.getLocalizedString(
                        builder.getContext(),
                        R.string.biometriccompat_window_error
                    )
                )
            }.toSet()
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callback.onFailed(failureResults) }
            )
            return
        }
        BiometricLoggerImpl.d("BiometricPromptCompat.authenticate() stage2")
        val started = SystemClock.elapsedRealtime()
        if (builder.requestsExplicitCredentialOnly()) {
            readFlowStatus(authFlowId, { BiometricManagerCompat.isDeviceSecureAvailable() }) { secure ->
                if (secure) {
                    builder.acceptPreparedStatus(emptySet(), Builder.CredentialStatus(true, false))
                    startAuth(callback, authFlowId, preflightCompleted = true, credentialOnly = true)
                } else {
                    waitUntilReadyForAuth(callback, started, authFlowId)
                }
            }
        } else {
            waitUntilReadyForAuth(callback, started, authFlowId)
        }
    }

    private fun waitUntilReadyForAuth(
        callback: AuthenticationCallback,
        startTime: Long,
        authFlowId: Long,
        onReady: (AuthenticationCallback, Long) -> Unit = { readyCallback, readyFlowId ->
            startAuth(readyCallback, readyFlowId)
        }
    ) {
        // The first cancellation already owns terminal delivery, including its cause.
        if (!isCurrentAuthFlow(authFlowId)) return
        val timeout = SystemClock.elapsedRealtime() - startTime >= BIOMETRIC_INITIALIZATION_TIMEOUT_MS
        if (!timeout && !isInitialized) {
            ExecutorHelper.postDelayed(
                { waitUntilReadyForAuth(callback, startTime, authFlowId, onReady) },
                50
            )
            return
        }
        readFlowStatus(authFlowId, read = {
            TruncatedTextFix.prepareDiskCache()
            builder.getAllAvailableTypes() to builder.readCredentialStatus()
        }) { (types, credentialStatus) ->
            builder.acceptPreparedStatus(types, credentialStatus)
            if (!timeout && types.isNotEmpty() && !builder.isTruncateChecked()) {
                ExecutorHelper.postDelayed(
                    { waitUntilReadyForAuth(callback, startTime, authFlowId, onReady) }, 50
                )
            } else {
                if (!builder.enroll && BiometricType.BIOMETRIC_FINGERPRINT in types &&
                    WideGamutBug.unsupportedColorMode(builder.getActivity())
                ) {
                    val description = LocalizationHelper.getLocalizedString(
                        builder.getContext(), R.string.biometriccompat_widegamut_error
                    )
                    val failures = types.mapTo(LinkedHashSet()) {
                        AuthenticationResult(it, reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE, description = description)
                    }
                    dispatchAfterFlowFinished(
                        finishFlow = { finishAuthFlow(authFlowId) },
                        dispatch = { callback.onFailed(failures) }
                    )
                } else {
                    continueAuthenticationAfterReadiness(callback, timeout, authFlowId, onReady)
                }
            }
        }
    }

    private fun <T> readFlowStatus(
        authFlowId: Long,
        read: () -> T,
        timeoutMillis: Long? = if (activeCompletion == null) PREFLIGHT_STATUS_TIMEOUT_MS else null,
        onSuccess: (T) -> Unit
    ) {
        val ownsFlow = authFlowOwner(authFlowId)
        val deliver: (Result<T>) -> Unit = { result ->
            result.fold(onSuccess) { error ->
                BiometricLoggerImpl.e(error)
                val timedOut = error is TimeoutException
                val failure = setOf(AuthenticationResult(
                    builder.getBiometricAuthRequest().type,
                    reason = if (timedOut) AuthenticationFailureReason.TIMEOUT
                        else AuthenticationFailureReason.INTERNAL_ERROR,
                    description = if (timedOut) null else biometricInternalErrorDescription()
                ))
                dispatchStatusFailure(checkNotNull(activeAuthCallback), activeCompletion, failure) {
                    finishAuthFlow(authFlowId)
                }
            }
        }
        if (timeoutMillis != null) {
            readOwnedAuthStatusWithDeadline(ExecutorHelper::startOnBackground, ExecutorHelper::post,
                { ExecutorHelper.postDelayed(it, timeoutMillis) }, ExecutorHelper::removeCallbacks,
                ownsFlow, read, deliver)
        } else {
            readOwnedAuthStatus(ExecutorHelper::startOnBackground, ExecutorHelper::post, ownsFlow, read, deliver)
        }
    }

    private fun continueAuthenticationAfterReadiness(
        callback: AuthenticationCallback,
        timeout: Boolean,
        authFlowId: Long,
        onReady: (AuthenticationCallback, Long) -> Unit
    ) {
        if (timeout || !builder.systemPolicy.allowsSoftwarePreparation(builder.getBiometricAuthRequest())) {
            continueAfterInitialSoftwarePreparation(callback, timeout, authFlowId, onReady)
            return
        }
        readFlowStatus(authFlowId, read = {
            builder.prepareSystemBiometricUi()
            canStartNativeBeforeSoftwarePreparation()
        }) { deferSoftwarePreparation ->
            if (deferSoftwarePreparation) {
                builder.deferSoftwarePreparation = true
                continueAfterInitialSoftwarePreparation(callback, false, authFlowId, onReady)
            } else {
                prepareInitialSoftwareWithDeadline(callback, authFlowId) {
                    builder.invalidateAvailableTypes()
                    continueAfterInitialSoftwarePreparation(callback, false, authFlowId, onReady)
                }
            }
        }
    }

    private fun prepareInitialSoftwareWithDeadline(
        callback: AuthenticationCallback,
        authFlowId: Long,
        onReady: () -> Unit
    ) {
        if (!isCurrentAuthFlow(authFlowId)) return
        val type = builder.getBiometricAuthRequest().type
        val context = builder.getContext().applicationContext
        val enroll = builder.enroll
        val input = builder.extras
        val wait = InitialSoftwarePreparationWait(ExecutorHelper::removeCallbacks) { ready ->
            ExecutorHelper.post {
                if (!isCurrentAuthFlow(authFlowId)) return@post
                initialSoftwarePreparation = null
                if (ready) onReady() else {
                    val result = AuthenticationResult(type, reason = AuthenticationFailureReason.TIMEOUT)
                    dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, { callback.onFailed(setOf(result)) })
                }
            }
        }
        initialSoftwarePreparation = wait
        ExecutorHelper.postDelayed(wait.timeout, 5_000L)
        ExecutorHelper.startOnBackground {
            if (!wait.isActive) return@startOnBackground
            try {
                SoftwareBiometricPromptRegistry.prepareInitial(
                    type, context, { wait.isActive }, enroll, input, wait.timeout, builder.includesBehavior()
                ) {
                    wait.finish(ready = true)
                }
            } catch (error: Exception) {
                BiometricLoggerImpl.e(error)
                wait.finish(ready = false)
            } catch (error: LinkageError) {
                BiometricLoggerImpl.e(error)
                wait.finish(ready = false)
            }
        }
    }

    private data class InitialAvailability(
        val types: Set<BiometricType>,
        val blocker: AuthenticationFailureReason?,
        val lockedOut: Boolean
    )

    private fun continueAfterInitialSoftwarePreparation(
        callback: AuthenticationCallback,
        timeout: Boolean,
        authFlowId: Long,
        onReady: (AuthenticationCallback, Long) -> Unit
    ) {
        readFlowStatus(authFlowId, read = {
            val types = builder.prepareRoutes()
            val request = builder.getBiometricAuthRequest()
            val blocker = when {
                builder.systemPolicy.identityCheck && runCatching {
                    BiometricManager.from(builder.getContext()).canAuthenticate(
                        BiometricManager.Authenticators.IDENTITY_CHECK
                    )
                }.getOrNull() != BiometricManager.BIOMETRIC_SUCCESS -> AuthenticationFailureReason.INSUFFICIENT_TRUST
                !builder.enroll && request.confirmation == BiometricConfirmation.ALL &&
                    !canConfirmSystemModalities(request.confirmation,
                        builder.getAuthenticationExecutionTypes().filter {
                            builder.selectedRoute(it)?.usesBiometricPromptHardware == true
                        }) -> AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE
                request.api == BiometricApi.LEGACY_API &&
                    request.type == BiometricType.BIOMETRIC_FACE &&
                    request.provider == BiometricProviderType.COMBINED &&
                    builder.selectedRoute(request.type) == null &&
                    !LegacyBiometric.hasEnrolledLegacyFace() &&
                    !LegacyBiometric.systemFaceEnrollment().allowsSoftwareFallback ->
                    AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE
                types.isEmpty() -> withBiometricDiscovery {
                    val failure = checkHardware()
                    when {
                        failure == AuthenticationFailureReason.UNKNOWN -> null
                        failure == AuthenticationFailureReason.HARDWARE_UNAVAILABLE && builder.forceDeviceCredential() -> null
                        timeout || builder.enroll -> failure
                        else -> BiometricManagerCompat.resolveHardwareFailure(request, failure)
                    }
                }
                else -> null
            }
            InitialAvailability(types, blocker, !timeout && blocker == null && builder.areSelectedTypesLockedOut())
        }) { availability ->
            val blocker = availability.blocker
            val failureResults = when {
                blocker != null -> setOf(AuthenticationResult(
                    if (blocker == AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE) {
                        builder.getBiometricAuthRequest().type
                    } else BiometricType.BIOMETRIC_ANY,
                    reason = blocker,
                    description = when (blocker) {
                        AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR -> getMissingPermissionsDescription()
                        AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE ->
                            builder.getContext().getString(R.string.biometriccompat_modality_unverifiable)
                        else -> null
                    }
                ))
                failIfNoEffectiveBiometrics(callback, authFlowId) -> return@readFlowStatus
                timeout -> availability.types.mapTo(LinkedHashSet()) {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.NOT_INITIALIZED_ERROR,
                        description = LocalizationHelper.getLocalizedString(
                            builder.getContext(), R.string.biometriccompat_long_init_error
                        )
                    )
                }
                availability.lockedOut -> availability.types.mapTo(LinkedHashSet()) {
                    AuthenticationResult(it, reason = AuthenticationFailureReason.LOCKED_OUT)
                }
                else -> {
                    onReady(callback, authFlowId)
                    return@readFlowStatus
                }
            }
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callback.onFailed(failureResults) }
            )
        }
    }

    private fun AuthenticationCallback.withMainThreadDelivery(): AuthenticationCallback {
        val delegate = this
        return object : AuthenticationCallback() {
            private fun deliver(callback: () -> Unit) {
                if (Looper.myLooper() == Looper.getMainLooper()) callback()
                else ExecutorHelper.post { callback() }
            }

            override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
                // The flow owner has already decided before crypto/enrollment and cleanup.
                // Do not reevaluate a mutable detector after committing that decision.
                deliver {
                    super.onSucceeded(confirmed)
                    delegate.onSucceeded(confirmed)
                }
            }

            override fun onCanceled(canceled: Set<AuthenticationResult>) {
                deliver { delegate.onCanceled(canceled.withMissingPermissionDescriptions()) }
            }

            override fun onAuthAttemptFailed(type: BiometricType) {
                deliver { delegate.onAuthAttemptFailed(type) }
            }

            override fun onSystemPromptError(code: Int, message: CharSequence) {
                deliver { delegate.onSystemPromptError(code, message) }
            }

            override fun onCustomFallbackSelected(optionIndex: Int) {
                deliver { delegate.onCustomFallbackSelected(optionIndex) }
            }

            override fun onFailed(failure: Set<AuthenticationResult>) {
                deliver { delegate.onFailed(failure.withMissingPermissionDescriptions()) }
            }

            override fun onSupplementalResult(result: SupplementalBiometricResult) {
                deliver { delegate.onSupplementalResult(result) }
            }

            override fun onUIOpened() {
                deliver { delegate.onUIOpened() }
            }

            override fun onUIClosed() {
                deliver { delegate.onUIClosed() }
            }
        }
    }

    private fun Set<AuthenticationResult>.withMissingPermissionDescriptions(): Set<AuthenticationResult> {
        if (none { it.reason == AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR && it.description.isNullOrBlank() }) {
            return this
        }
        val description = getMissingPermissionsDescription()
        return map { it.withMissingPermissionDescription(description) }.toSet()
    }

    private fun rejectsSystemPolicy(callback: AuthenticationCallback, authFlowId: Long): Boolean {
        val policy = builder.systemPolicy
        if (!policy.systemOnly) return false
        if (policy.permits(Build.VERSION.SDK_INT, builder.getBiometricAuthRequest(), builder.enroll,
                builder.isSilentAuthEnabled()) && (!policy.identityCheck ||
                builder.getContext().checkSelfPermission(android.Manifest.permission.SET_BIOMETRIC_DIALOG_ADVANCED) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)) return false
        dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, {
            callback.onFailed(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY,
                reason = AuthenticationFailureReason.INSUFFICIENT_TRUST)))
        })
        return true
    }

    private fun checkHardware(): AuthenticationFailureReason {
        val biometricAuthRequest = builder.getBiometricAuthRequest()
        val authSnapshot = BiometricManagerCompat.getAuthSnapshot(
            biometricAuthRequest,
            ignoreCameraCheck = false
        )
        val ignoreMissedSoftwareBiometric =
            builder.enroll && BiometricManagerCompat.isBiometricReadyForEnroll(
                biometricAuthRequest
                    .withProvider(provider = BiometricProviderType.SOFTWARE)
            )

        if (!authSnapshot.state.hardwareDetected) {
            BiometricLoggerImpl.e("BiometricPromptCompat.checkHardware - isHardwareDetected")
            return AuthenticationFailureReason.NO_HARDWARE
        } else if (!ignoreMissedSoftwareBiometric && !authSnapshot.state.enrolled
        ) {
            BiometricLoggerImpl.e("BiometricPromptCompat.checkHardware - hasEnrolled")
            return AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
        } else if (!PermissionUtils.INSTANCE.hasSelfPermissions(
                getUsedPermissionsForSelectedModules()
            )
        ) {
            BiometricLoggerImpl.e("BiometricPromptCompat.checkHardware - missed permissions")
            return AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR
        } else if (authSnapshot.state.lockedOut
        ) {
            BiometricLoggerImpl.e("BiometricPromptCompat.checkHardware - isLockOut")
            return AuthenticationFailureReason.LOCKED_OUT
        } else if (authSnapshot.state.permanentlyLocked
        ) {
            BiometricLoggerImpl.e("BiometricPromptCompat.checkHardware - isBiometricSensorPermanentlyLocked")
            return AuthenticationFailureReason.HARDWARE_UNAVAILABLE
        } else
            return AuthenticationFailureReason.UNKNOWN
    }

    private fun startAuth(
        callbackOuter: AuthenticationCallback,
        authFlowId: Long,
        preflightCompleted: Boolean = false,
        credentialOnly: Boolean = false
    ) {
        if (!isCurrentAuthFlow(authFlowId)) {
            return
        }
        if (builder.getActivity() == null) {
            BiometricLoggerImpl.e(
                IllegalStateException(),
                LocalizationHelper.getLocalizedString(
                    builder.getContext(),
                    R.string.biometriccompat_window_error
                )

            )
            val failureResults = builder.getAllAvailableTypes().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.INTERNAL_ERROR,
                    description = LocalizationHelper.getLocalizedString(
                        builder.getContext(),
                        R.string.biometriccompat_window_error
                    )
                )
            }.toSet()
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callbackOuter.onFailed(failureResults) }
            )
            return
        }
        val authTask = authTask@{
            if (!isCurrentAuthFlow(authFlowId)) {
                return@authTask
            }
            if (builder.getActivity() == null) {
                BiometricLoggerImpl.e(
                    IllegalStateException(),
                    LocalizationHelper.getLocalizedString(
                        builder.getContext(),
                        R.string.biometriccompat_window_error
                    )
                )
                val failureResults = builder.getAllAvailableTypes().map {
                    AuthenticationResult(
                        it,
                        reason = AuthenticationFailureReason.INTERNAL_ERROR,
                        description = LocalizationHelper.getLocalizedString(
                            builder.getContext(),
                            R.string.biometriccompat_window_error
                        )
                    )
                }.toSet()
                dispatchAfterFlowFinished(
                    finishFlow = { finishAuthFlow(authFlowId) },
                    dispatch = { callbackOuter.onFailed(failureResults) }
                )
            } else {
                BiometricLoggerImpl.d("BiometricPromptCompat.startAuth")
                if (!credentialOnly && failIfNoEffectiveBiometrics(callbackOuter, authFlowId)) return@authTask
                if (!credentialOnly) builder.freezeAuthenticationRequirements()
                val implementation = if (credentialOnly) null else impl
                builder.systemPromptOwnsUi = when (implementation) {
                    is BiometricPromptApi28Impl -> builder.systemPromptUiOwner() == AuthenticationUiOwner.SYSTEM
                    is BiometricPromptGenericImpl -> {
                        implementation.prepareUiSession()
                        implementation.systemPromptOwnsUi
                    }
                    else -> credentialOnly
                }
                val foregroundFeedback = ForegroundFeedbackSession()
                builder.foregroundFeedback = foregroundFeedback
                val credentialHost = WeakReference(builder.getActivity())
                fun createActivityViewWatcher(hostWindow: View? = null) = try {
                    if (!credentialOnly && !builder.isSilentAuthEnabled()) ActivityViewWatcher(
                        builder,
                        object : ActivityViewWatcher.ForceToCloseCallback {
                            override fun onCloseBiometric() {
                                BiometricLoggerImpl.e("BiometricPromptCompat.onCloseBiometric")
                                cancelCurrentFlow()
                            }
                        }, hostWindow) else null
                } catch (e: Throwable) {
                    BiometricLoggerImpl.e(e)
                    null
                }
                var activityViewWatcher = createActivityViewWatcher()

                var hadUi = false
                val ui = AuthFlowUi(builder.isUIOpened) { BiometricNotificationManager.dismissAll() }
                var authenticationSucceeded = false
                val setupFlow = builder.enroll
                val enrollmentPublication = if (setupFlow) EnrollmentPublication() else null
                val enrollmentCommitted = AtomicBoolean(false)
                val cleanupTimedOut = AtomicBoolean(false)
                var successCredentialGeneration: Long? = null
                var successfulSources = EnrollmentAcknowledgements<AbstractBiometricModule>()
                var successfulSoftwareRoutes = emptySet<SoftwareBiometricModule>()
                val lastKnownOrientation = AtomicInteger(0)
                val orientationLocked = AtomicBoolean(false)
                val completion = AuthFlowCompletion(
                    post = { task -> ExecutorHelper.post { task() } },
                    ownsFlow = { authFlowGeneration.get() == authFlowId && authFlowInProgress.get() },
                    cleanup = {
                        ui.dismissNotifications()
                        runCatching { foregroundFeedback.close() }.onFailure { BiometricLoggerImpl.e(it) }
                        if (builder.foregroundFeedback === foregroundFeedback) builder.foregroundFeedback = null
                        // All engine/UI teardown belongs to this generation. No cleanup is
                        // queued after release: client callbacks may immediately start again.
                        if (implementationStarted) {
                            runCatching { implementation?.cancelAuthentication() }
                                .onFailure { BiometricLoggerImpl.e(it) }
                            runCatching { LegacyBiometric.cancelAuthentication() }
                                .onFailure { BiometricLoggerImpl.e(it) }
                        }
                        runCatching { activityViewWatcher?.resetListeners() }.onFailure { BiometricLoggerImpl.e(it) }
                        builder.isUIOpened.set(false)
                        builder.release()
                        val host = credentialHost.get()?.takeUnless { it.isDestroyed }
                        if (orientationLocked.getAndSet(false)) {
                            host?.requestedOrientation = lastKnownOrientation.get()
                        }
                        if (hadUi && !credentialOnly) appBackgroundDetector.detachListeners()
                        if (hadUi && !credentialOnly && !builder.isSilentAuthEnabled()) {
                            host?.let {
                                StatusBarTools.setNavBarAndStatusBarColors(
                                    it.window, builder.getNavBarColor(),
                                    builder.getDividerColor(), builder.getStatusBarColor()
                                )
                            }
                        }
                    },
                    release = {
                        enrollmentPublication?.stopObserving()
                        finishAuthFlow(authFlowId)
                    },
                    onClosed = { if (hadUi) callbackOuter.onUIClosed() },
                    enrollmentPublication = enrollmentPublication,
                    scheduleCleanupDeadline = { ExecutorHelper.postDelayed(it, TERMINAL_STATUS_TIMEOUT_MS) },
                    removeCleanupDeadline = ExecutorHelper::removeCallbacks,
                    onCleanupTimeout = { cleanupTimedOut.set(true) },
                    afterCleanup = { complete ->
                        val enrollments = if (setupFlow) builder.detachEnrollmentSession() else null
                        val ownsFlow = authFlowOwner(authFlowId)
                        val sources = successfulSources
                        val acceptedRoutes = successfulSoftwareRoutes
                        val acceptedCredential = successCredentialGeneration
                        val enrollmentCredential = builder.enrollmentCredentialProof
                        val stillOwned = {
                            !cleanupTimedOut.get() && ownsFlow() &&
                                credentialHost.get()?.let { !it.isFinishing && !it.isDestroyed } == true &&
                                enrollmentPublication?.isCanceled != true &&
                                enrollmentCredential?.isCurrent() != false &&
                                acceptedRoutes.none { it.runtime?.isRetired == true } &&
                                isCredentialAccessibilityCurrent(acceptedCredential, A11yDetection.settingsGeneration)
                        }
                        val succeeded = authenticationSucceeded && stillOwned()
                        if (succeeded || enrollments?.hasTrackedProviders() == true) {
                            val request = builder.getBiometricAuthRequest()
                            ExecutorHelper.scope.launch {
                                try {
                                    enrollments?.let { session ->
                                        runCatching {
                                            session.finish(
                                                succeeded = succeeded && stillOwned(),
                                                stillOwned = { stillOwned() && enrollmentPublication?.claim() != false },
                                                onPublished = { enrollmentCommitted.set(true) }
                                            )
                                        }.onFailure { error ->
                                            BiometricLoggerImpl.e(error, "Software biometric enrollment commit failed")
                                        }
                                    }
                                    if (stillOwned() && (enrollmentCommitted.get() || (!setupFlow && succeeded))) {
                                        runCatching {
                                            if (sources.systemPrompt && stillOwned()) {
                                                HardwareAccessImpl.getInstance(request.withApi(BiometricApi.BIOMETRIC_API))
                                                    .updateBiometricEnrollChanged(stillOwned)
                                            }
                                            sources.modules.forEach { module ->
                                                if (stillOwned()) module.updateBiometricEnrollChanged(stillOwned)
                                            }
                                        }.onFailure { BiometricLoggerImpl.e(it) }
                                    }
                                } finally {
                                    ExecutorHelper.post { complete() }
                                }
                            }
                        } else {
                            enrollments?.finish(succeeded = false)
                            complete()
                        }
                    }
                )
                activeCompletion = completion
                val callback = object : AuthenticationCallback() {
                    private var restarting = false
                    private var userSelectedDeviceCredential = false

                    fun selectFallback(action: BiometricFallbackAction): Boolean {
                        if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing() || restarting ||
                            credentialStageStarted || activeCredentialHost() == null ||
                            action !in builder.getCompatFallbackActions()
                        ) return false

                        when (action) {
                            is BiometricFallbackAction.Custom -> {
                                completion.finish { callbackOuter.onCustomFallbackSelected(action.index) }
                            }
                            BiometricFallbackAction.DeviceCredential -> {
                                userSelectedDeviceCredential = true
                                credentialStageStarted = true
                                ui.dismissNotifications()
                                builder.setCredentialStage(force = true)
                                appBackgroundDetector.pauseFragmentDismiss()
                                activityViewWatcher?.resetListeners()
                                activityViewWatcher = null
                                postWhileActive {
                                    if (action in builder.getCompatFallbackActions()) {
                                        authenticateInternal(this, credentialOnly = true, fromCompatFallback = true)
                                    } else {
                                        cancelCurrentFlow(AuthenticationFailureReason.CANCELED_BY_USER)
                                    }
                                }
                            }
                        }
                        return true
                    }

                    override fun onAuthAttemptFailed(type: BiometricType) {
                        postWhileActive {
                            if (!restarting) runCatching { callbackOuter.onAuthAttemptFailed(type) }
                        }
                    }

                    override fun onSystemPromptError(code: Int, message: CharSequence) {
                        if (isCurrentAuthFlow(authFlowId) && !completion.isFinishing() && !restarting) {
                            runCatching { callbackOuter.onSystemPromptError(code, message) }
                        }
                    }

                    private fun postWhileActive(task: () -> Unit) {
                        ExecutorHelper.post {
                            if (isCurrentAuthFlow(authFlowId) && !completion.isFinishing()) task()
                        }
                    }

                    private fun restartWithCurrentFlow(beforeRestart: () -> Unit = {}) {
                        restarting = true
                        ExecutorHelper.postDelayed({
                            if (isCurrentAuthFlow(authFlowId) && !completion.isFinishing()) {
                                beforeRestart()
                                restarting = false
                                if (isCurrentAuthFlow(authFlowId)) authenticateInternal(this)
                            }
                        }, builder.getContext().resources.getInteger(android.R.integer.config_shortAnimTime).toLong())
                    }

                    override fun onSucceeded(result: Set<AuthenticationResult>) {
                        if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing() || restarting) return
                        val credentialGeneration = confirmedCredentialGeneration.also { confirmedCredentialGeneration = null }
                        if (credentialStageStarted && credentialGeneration == null) return
                        super.onSucceeded(result)
                        val confirmed = result.toSet()
                        successfulSources = enrollmentAcknowledgements(
                            confirmed, credential = credentialGeneration != null,
                            enrolledThisRun = if (builder.enroll) builder.getConfirmedEnrollTypes() else null
                        ) { builder.confirmedLegacyModule(it) }
                        successfulSoftwareRoutes = successfulSources.modules.filterIsInstanceTo(LinkedHashSet())
                        // The platform can close its prompt before the off-main check returns.
                        restarting = true
                        if (!credentialOnly) appBackgroundDetector.pauseFragmentDismiss()
                        scanRuntimeHooks {
                            if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing()) return@scanRuntimeHooks
                            restarting = false
                            acceptSuccess(confirmed, credentialGeneration)
                        }
                    }

                    private fun acceptSuccess(result: Set<AuthenticationResult>, credentialGeneration: Long?) {
                        if (builder.getActivity() == null) {
                            cancelCurrentFlow()
                            return
                        }
                        hookFailureOrNull(result)?.let { failure ->
                            // Terminal rejection, before enrollment commit or crypto use. Do not
                            // route through onFailed's device-credential restart heuristic.
                            completion.finish { callbackOuter.onFailed(failure) }
                            return
                        }
                        if (credentialGeneration != null) {
                            if (credentialGeneration != A11yDetection.settingsGeneration) {
                                onCanceled(untrustedAccessibilityResults())
                                return
                            }
                            restarting = true
                            // The credential stage is closing while the protected reset runs.
                            activityViewWatcher?.resetListeners()
                            activityViewWatcher = null
                            val tryBiometrics = !credentialOnly && !userSelectedDeviceCredential
                            val promptOwner = WeakReference(this@BiometricPromptCompat)
                            val ownsFlow = authFlowOwner(authFlowId)
                            readFlowStatus(authFlowId, read = {
                                val canReset = {
                                    ownsFlow() && promptOwner.get()?.activeCompletion?.isFinishing() == false &&
                                        isCredentialAccessibilityCurrent(credentialGeneration, A11yDetection.settingsGeneration)
                                }
                                runCatching {
                                    BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked(canReset)
                                }.onFailure { BiometricLoggerImpl.e(it) }
                                tryBiometrics && canReset() && runCatching {
                                    promptOwner.get()?.checkHardware() == AuthenticationFailureReason.UNKNOWN
                                }.onFailure { BiometricLoggerImpl.e(it) }.getOrDefault(false)
                            }, timeoutMillis = TERMINAL_STATUS_TIMEOUT_MS) { retryBiometrics ->
                                restarting = false
                                if (credentialGeneration != A11yDetection.settingsGeneration) {
                                    onCanceled(untrustedAccessibilityResults())
                                } else if (activeCredentialHost() == null) {
                                    cancelCurrentFlow()
                                } else if (retryBiometrics || builder.allowsCredentialOnlyCompletion()) {
                                    finishSuccess(result, retryBiometrics, credentialGeneration)
                                } else {
                                    val description = builder.getContext().getString(
                                        R.string.biometriccompat_authentication_trust_required
                                    )
                                    val failure = builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
                                        AuthenticationResult(it, reason = AuthenticationFailureReason.INSUFFICIENT_TRUST,
                                            description = description)
                                    }
                                    completion.finish { callbackOuter.onFailed(failure) }
                                }
                            }
                        } else {
                            finishSuccess(result)
                        }
                    }

                    private fun activeCredentialHost(): FragmentActivity? =
                        credentialHost.get()?.takeIf {
                            it === builder.getActivity() &&
                                    it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                        }

                    private fun finishSuccess(
                        result: Set<AuthenticationResult>,
                        retryBiometrics: Boolean = false,
                        credentialGeneration: Long? = null
                    ) {
                        if (retryBiometrics) {
                            // The stopped credential prompt must not dismiss its replacement.
                            val detector = appBackgroundDetector
                            detector.cancelPendingFragmentDismiss()
                            builder.setCredentialStage(force = false)
                            // The old fragment can also stop during the retry animation.
                            restartWithCurrentFlow {
                                detector.cancelPendingFragmentDismiss()
                                detector.resumeFragmentDismiss()
                                rebindActivityViewWatcher()
                                if (hadUi && activeCredentialHost() != null) detector.attachListeners()
                            }
                            return
                        }
                        if (builder.enroll) builder.markEnrollConfirmedResults(result)
                        if (builder.shouldVerifyAutomaticCrypto() && result.any { it.type == BiometricType.BIOMETRIC_ANY }) {
                            restarting = true
                            val confirmed = result.toSet()
                            readFlowStatus(authFlowId, {
                                CryptographyManager.encryptData(
                                    AndroidContext.appContext.packageName.toByteArray(Charset.forName("UTF-8")),
                                    confirmed.filterTo(LinkedHashSet()) {
                                        it.cryptoSecurityLevel == CryptoSecurityLevel.HARDWARE_BACKED
                                    }
                                ) != null
                            }, timeoutMillis = TERMINAL_STATUS_TIMEOUT_MS) { verified ->
                                restarting = false
                                if (verified) {
                                    deliverSuccess(confirmed.mapTo(LinkedHashSet()) { it.withoutCrypto() },
                                        credentialGeneration)
                                } else {
                                    onCanceled(builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
                                        AuthenticationResult(
                                            it, reason = AuthenticationFailureReason.CRYPTO_ERROR,
                                            description = LocalizationHelper.getLocalizedString(
                                                builder.getContext(), R.string.biometriccompat_cryptography_failed_error
                                            )
                                        )
                                    })
                                }
                            }
                            return
                        }
                        deliverSuccess(result.toSet(), credentialGeneration)
                    }

                    private fun deliverSuccess(delivered: Set<AuthenticationResult>, credentialGeneration: Long?) {
                        val host = builder.getActivity()
                        if (host == null || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                            successfulSoftwareRoutes.any { it.runtime?.isRetired == true }) {
                            cancelCurrentFlow()
                            return
                        }
                        enrollmentPublication?.observeHost(host)
                        val factors = successfulSources.completedFactors(delivered, credentialGeneration != null) { module ->
                            if (module is SoftwareBiometricModule) BiometricProviderType.SOFTWARE
                            else BiometricProviderType.HARDWARE
                        }
                        authenticationSucceeded = true
                        successCredentialGeneration = credentialGeneration
                        val accessibilityCancellation = credentialGeneration?.let { untrustedAccessibilityResults() }
                        val weakHost = WeakReference(host)
                        completion.finish {
                            val owner = weakHost.get()
                            if (!isCredentialAccessibilityCurrent(credentialGeneration, A11yDetection.settingsGeneration)) {
                                callbackOuter.onCanceled(accessibilityCancellation.orEmpty())
                            } else if (owner == null || owner.isDestroyed || owner.isFinishing ||
                                !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                                enrollmentPublication?.isCanceled == true ||
                                successfulSoftwareRoutes.any { it.runtime?.isRetired == true }
                            ) {
                                callbackOuter.onCanceled(cancellationResults(
                                    delivered.mapNotNullTo(LinkedHashSet()) { it.type },
                                    if (enrollmentPublication?.isCanceled == true) AuthenticationFailureReason.CANCELED_BY_USER
                                    else AuthenticationFailureReason.CANCELED
                                ))
                            } else if (setupFlow && !enrollmentCommitted.get()) {
                                val reason = if (cleanupTimedOut.get()) AuthenticationFailureReason.TIMEOUT
                                    else AuthenticationFailureReason.HARDWARE_UNAVAILABLE
                                callbackOuter.onFailed(delivered.mapTo(LinkedHashSet()) {
                                    AuthenticationResult(it.type, reason = reason)
                                })
                            } else {
                                callbackOuter.onSucceeded(factors)
                            }
                        }
                    }

                    private fun rebindActivityViewWatcher() {
                        val host = activeCredentialHost()
                        if (host == null) {
                            cancelCurrentFlow()
                        } else {
                            activityViewWatcher = createActivityViewWatcher(host.window.decorView)
                            if (hadUi) activityViewWatcher?.setupListeners()
                        }
                    }

                    override fun onCanceled(canceled: Set<AuthenticationResult>) {
                        if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing()) return
                        completion.finish {
                            if (canceled.any { it.reason == AuthenticationFailureReason.INTERNAL_ERROR }) {
                                callbackOuter.onFailed(canceled)
                            } else {
                                callbackOuter.onCanceled(canceled)
                            }
                        }
                    }

                    override fun onFailed(canceled: Set<AuthenticationResult>) {
                        if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing() || restarting) return
                        if (!credentialOnly && builder.isUIOpened.get() &&
                            canceled.none { it.reason == AuthenticationFailureReason.TIMEOUT } &&
                            (builder.nativeErrorReceivedAt ?: SystemClock.elapsedRealtime()) - startTsImpl <=
                                builder.getContext().resources.getInteger(android.R.integer.config_longAnimTime) &&
                            builder.isDeviceCredentialFallbackAllowed() && !builder.forceDeviceCredential()
                        ) {
                            restarting = true
                            val detector = appBackgroundDetector
                            detector.pauseFragmentDismiss()
                            activityViewWatcher?.resetListeners()
                            activityViewWatcher = null
                            val previousLockout = builder.wasPermanentlyLocked()
                            readOwnedAuthStatusWithDeadline(
                                ExecutorHelper::startOnBackground, ExecutorHelper::post,
                                { ExecutorHelper.postDelayed(it, NATIVE_LOCKOUT_STATUS_TIMEOUT_MS) },
                                ExecutorHelper::removeCallbacks,
                                { isCurrentAuthFlow(authFlowId) && !completion.isFinishing() },
                                {
                                    previousLockout != BiometricManagerCompat.isBiometricSensorPermanentlyLocked(
                                        builder.getBiometricAuthRequest()
                                    )
                                }
                            ) { status ->
                                detector.resumeFragmentDismiss()
                                if (status.onFailure { BiometricLoggerImpl.e(it) }.getOrDefault(false)) {
                                    ui.dismissNotifications()
                                    builder.setCredentialStage(force = true)
                                    restartWithCurrentFlow()
                                } else {
                                    completion.finish { callbackOuter.onFailed(canceled) }
                                }
                            }
                            return
                        }
                        completion.finish { callbackOuter.onFailed(canceled) }
                    }

                    override fun onSupplementalResult(result: SupplementalBiometricResult) {
                        postWhileActive {
                            runCatching { callbackOuter.onSupplementalResult(result) }
                                .onFailure { BiometricLoggerImpl.e(it) }
                        }
                    }

                    override fun onUIOpened() {
                        if (!isCurrentAuthFlow(authFlowId) || completion.isFinishing()) return
                        val firstOpen = ui.openStage(
                            !credentialStageStarted && !builder.isSilentAuthEnabled() &&
                                builder.isNotificationEnabled() && DevicesWithKnownBugs.hasUnderDisplayFingerprint
                        ) {
                            BiometricNotificationManager.showNotification(builder) {
                                isCurrentAuthFlow(authFlowId) && !completion.isFinishing() &&
                                    !credentialStageStarted && !builder.forceDeviceCredential()
                            }
                        }
                        if (firstOpen) {
                            hadUi = true
                            val multiWindowSupport = builder.getMultiWindowSupport()
                            if (!credentialStageStarted && DevicesWithKnownBugs.hasUnderDisplayFingerprint &&
                                multiWindowSupport.canLockCurrentOrientation
                            ) {
                                lastKnownOrientation.set(
                                    builder.getActivity()?.requestedOrientation
                                        ?: multiWindowSupport.requestedScreenOrientation
                                )
                                orientationLocked.set(true)
                                builder.getActivity()?.requestedOrientation =
                                    multiWindowSupport.requestedScreenOrientation
                            }
                            BiometricLoggerImpl.d("BiometricPromptCompat.AuthenticationCallback.onUIOpened")
                            val s =
                                "BiometricOpeningTime: onUIOpened << ${SystemClock.elapsedRealtime() - startTs} ms"
                            BiometricLoggerImpl.d("BiometricPromptCompat $s")
                            if (!credentialStageStarted) postWhileActive {
                                if (!credentialStageStarted) appBackgroundDetector.attachListeners()
                            }
                            ExecutorHelper.post {
                                // Preserve the opened/closed callback pair even for synchronous success.
                                if (authFlowGeneration.get() == authFlowId && authFlowInProgress.get()) {
                                    callbackOuter.onUIOpened()
                                }
                            }
                            if (!credentialStageStarted && !builder.isSilentAuthEnabled()) {
                                postWhileActive { if (!credentialStageStarted) activityViewWatcher?.setupListeners() }
                                postWhileActive {
                                    if (credentialStageStarted) return@postWhileActive
                                    builder.getActivity()?.let {
                                        StatusBarTools.setNavBarAndStatusBarColors(
                                            it.window,
                                            DialogMainColor.getColor(
                                                builder.getContext(),
                                                DarkLightThemes.isNightModeCompatWithInscreen(
                                                    builder.getContext()
                                                )
                                            ),
                                            DialogMainColor.getColor(
                                                builder.getContext(),
                                                !DarkLightThemes.isNightModeCompatWithInscreen(
                                                    builder.getContext()
                                                )
                                            ),
                                            builder.getStatusBarColor()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    override fun onUIClosed() {
                        if (!restarting && !credentialStageStarted) completion.finish()
                    }
                }
                builder.onCompatFallbackSelected = callback::selectFallback
                authenticateInternal(callback, credentialOnly)
            }
        }
        when {
            !preflightCompleted -> runAuthPreflight(callbackOuter, authFlowId, authTask, SensorCheckStage.CAPTURE)
            credentialOnly || builder.forceDeviceCredential() -> authTask()
            // Access may have changed while the user confirmed the enrollment credential.
            else -> prepareSensorRoutes(callbackOuter, authFlowId, SensorCheckStage.CAPTURE, authTask)
        }
    }

    private fun runAuthPreflight(
        callback: AuthenticationCallback,
        authFlowId: Long,
        authTask: () -> Unit,
        finalStage: SensorCheckStage = SensorCheckStage.PREPARATION,
        requestNotificationPermission: Boolean = builder.enroll,
        shouldPrepareModules: () -> Boolean = { true }
    ) {
        val runPreflight = {
            if (isCurrentAuthFlow(authFlowId)) {
                runAuthPreflightStages(
                    shouldPrepareModules = shouldPrepareModules,
                    prepareRoutes = { next ->
                        prepareSensorRoutes(callback, authFlowId, SensorCheckStage.DISCOVERY, next)
                    },
                    checkPermissions = { next -> checkPermissions(callback, authFlowId, next) },
                    checkSensor = { next ->
                        prepareSensorRoutes(callback, authFlowId, SensorCheckStage.PREPARATION, next)
                    },
                    prepareModulesTask = { next ->
                        checkModulePreparation(callback, authFlowId) {
                            if (builder.enroll) builder.invalidateSelectedRoutes()
                            next()
                        }
                    },
                    authenticate = { prepareSensorRoutes(callback, authFlowId, finalStage, authTask) }
                )
            }
        }
        if (requestNotificationPermission) {
            checkNotificationPermissions(authFlowId, runPreflight)
        } else {
            runPreflight.invoke()
        }
    }

    private fun failIfNoActiveBiometrics(
        callback: AuthenticationCallback,
        authFlowId: Long,
        deniedPermissions: Collection<String>? = null
    ): Boolean {
        if (builder.getAllAvailableTypes().isNotEmpty()) {
            return false
        }
        val canceledResults = setOf(
            AuthenticationResult(
                BiometricType.BIOMETRIC_ANY,
                reason = AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR,
                description = getMissingPermissionsDescription(deniedPermissions)
            )
        )
        dispatchAfterFlowFinished(
            finishFlow = { finishAuthFlow(authFlowId) },
            dispatch = { callback.onCanceled(canceledResults) }
        )
        return true
    }

    private fun failIfNoEffectiveBiometrics(
        callback: AuthenticationCallback,
        authFlowId: Long
    ): Boolean {
        if (builder.enroll && awaitingSystemEnrollment) return false
        val missingRequiredTypes = builder.missingAuthenticationTrustResults()
        if (missingRequiredTypes.isNotEmpty()) {
            dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, { callback.onFailed(missingRequiredTypes) })
            return true
        }
        if (!builder.enroll && builder.getAllAvailableTypes().isNotEmpty() &&
            builder.getEligibleAuthenticationTypes().isEmpty()) {
            val failures = builder.getAllAvailableTypes().mapTo(LinkedHashSet()) {
                AuthenticationResult(it, reason = AuthenticationFailureReason.INSUFFICIENT_TRUST,
                    description = builder.getContext().getString(R.string.biometriccompat_authentication_trust_required))
            }
            dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, { callback.onFailed(failures) })
            return true
        }
        if (if (builder.enroll) builder.getPendingEnrollTypes().isNotEmpty() else builder.getEffectiveAvailableTypes().isNotEmpty()) {
            return false
        }
        if (builder.enroll) {
            finishAndDispatchEnrollTerminalOutcome(
                authFlowId = authFlowId,
                callback = callback,
                canceledResults = emptyEffectiveBiometricCancellationResults(builder.getEnrollScopeTypes())
            )
        } else {
            val canceledResults =
                emptyEffectiveBiometricCancellationResults(builder.getAllAvailableTypes())
            dispatchAfterFlowFinished(
                finishFlow = { finishAuthFlow(authFlowId) },
                dispatch = { callback.onCanceled(canceledResults) }
            )
        }
        return true
    }

    private fun checkNotificationPermissions(authFlowId: Long, authTask: () -> Unit) {
        if (!builder.isSilentAuthEnabled() && DevicesWithKnownBugs.hasUnderDisplayFingerprint &&
            builder.isNotificationEnabled()
        ) {
            BiometricNotificationManager.initNotificationsPreferences()
            val host = builder.getActivity()
            if (host != null) {
                cancelOwnedUi = NotificationPermissionsHelper.checkOwned(host, BiometricNotificationManager.CHANNEL_ID) {
                    if (isCurrentAuthFlow(authFlowId)) {
                        cancelOwnedUi = null
                        if (it) authTask() else cancelCurrentFlow(AuthenticationFailureReason.CANCELED_BY_USER)
                    }
                }
                return
            }
        }
        authTask()
    }

    private fun checkPermissions(
        callback: AuthenticationCallback,
        authFlowId: Long,
        authTask: () -> Unit
    ) {
        readFlowStatus(authFlowId, {
            val permissionsMap = getUsedPermissionsMapForSelectedModules()
            permissionsMap to deniedPermissions(permissionsMap)
        }) { (permissionsMap, denied) ->
            if (denied.isEmpty()) {
                authTask()
                return@readFlowStatus
            }
            if (!builder.enroll) {
                // Authentication only uses routes that are already permitted.
                if (disablePermissionDeniedModules(permissionsMap, denied)) {
                    readFlowStatus(authFlowId, builder::prepareRoutes) {
                        if (!failIfNoActiveBiometrics(callback, authFlowId, denied) &&
                            !failIfNoEffectiveBiometrics(callback, authFlowId)) authTask()
                    }
                } else authTask()
                return@readFlowStatus
            }

            fun continueAfterPermissionCheck() {
                readFlowStatus(authFlowId, { deniedPermissions(permissionsMap) }) { stillDenied ->
                    val hasGrantedRoute = permissionsMap.any { (_, permissions) -> permissions.none(stillDenied::contains) }
                    disablePermissionDeniedModules(permissionsMap, stillDenied)
                    readFlowStatus(authFlowId, builder::prepareRoutes) {
                        if (!stopAfterPermissionDenied(callback, stillDenied.toList(), authFlowId) &&
                            (hasGrantedRoute || !failIfNoActiveBiometrics(callback, authFlowId, stillDenied))
                        ) authTask()
                    }
                }
            }
            val host = builder.getActivity()
            if (host == null) continueAfterPermissionCheck()
            else cancelOwnedUi = PermissionsFragment.launchOwned(host, denied.toList()) { returned ->
                if (!isCurrentAuthFlow(authFlowId)) return@launchOwned
                cancelOwnedUi = null
                if (returned) continueAfterPermissionCheck() else cancelCurrentFlow(AuthenticationFailureReason.CANCELED_BY_USER)
            }
        }
    }

    private fun deniedPermissions(permissionsMap: List<Pair<BiometricType, List<String>>>): Set<String> =
        permissionsMap.flatMap { it.second }.toSet().filterTo(LinkedHashSet()) {
            !PermissionUtils.INSTANCE.hasSelfPermissions(it)
        }

    private fun stopAfterPermissionDenied(
        callback: AuthenticationCallback,
        deniedPermissions: List<String>,
        authFlowId: Long
    ): Boolean {
        if (!shouldStopAfterPermissionDenied(
                builder.enroll,
                deniedPermissions,
                hasUsableBiometricRoute(
                    builder.getAllAvailableTypes().map { builder.selectedRoute(it) }
                )
            )
        ) {
            return false
        }

        val canceledResults = setOf(
            AuthenticationResult(
                BiometricType.BIOMETRIC_ANY,
                reason = AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR,
                description = getMissingPermissionsDescription(deniedPermissions)
            )
        )
        dispatchAfterFlowFinished(
            finishFlow = { finishAuthFlow(authFlowId) },
            dispatch = { callback.onCanceled(canceledResults) }
        )
        return true
    }

    private fun disablePermissionDeniedModules(
        permissionsMap: List<Pair<BiometricType, List<String>>>,
        denied: Set<String>
    ): Boolean {
        val deniedModules = permissionsMap
            .filter { (_, permissions) -> permissions.any(denied::contains) }
            .mapNotNull { (type, _) -> getSelectedBiometricModule(type) }
        deniedModules.forEach(builder::disableBiometricModule)
        return deniedModules.isNotEmpty()
    }

    private fun checkModulePreparation(
        callback: AuthenticationCallback,
        authFlowId: Long,
        authTask: () -> Unit
    ) {
        if (!builder.systemPolicy.allowsSoftwarePreparation(builder.getBiometricAuthRequest())) {
            authTask()
            return
        }
        if (builder.deferSoftwarePreparation) {
            // Permissions/sensor checks may have removed the native route since readiness.
            readFlowStatus(authFlowId, ::canStartNativeBeforeSoftwarePreparation) { canDefer ->
                if (canDefer) {
                    authTask()
                } else {
                    builder.deferSoftwarePreparation = false
                    prepareInitialSoftwareWithDeadline(callback, authFlowId) {
                        builder.invalidateAvailableTypes()
                        runAuthPreflight(callback, authFlowId, authTask, requestNotificationPermission = false)
                    }
                }
            }
            return
        }
        BiometricLoggerImpl.e("BiometricPromptCompat.checkModulePreparation")
        modulePreparationCancellation?.cancel()
        val preparationCancellation = CancellationSignal()
        modulePreparationCancellation = preparationCancellation
        LegacyBiometric.prepareSoftwareModulesForAuthentication(
            builder.getBiometricAuthRequest(),
            getSoftwarePreparationTypes(),
            builder.enroll,
            builder.getDisabledModuleTags(),
            isActive = { isCurrentAuthFlow(authFlowId) },
            cancellationSignal = preparationCancellation,
            onModuleSkipped = { module ->
                if (isCurrentAuthFlow(authFlowId)) {
                    builder.disableBiometricModule(module)
                }
            },
            callback = object : AbstractSoftwareBiometricManager.PreparationCallback() {
                override fun onPrepared() {
                    if (isCurrentAuthFlow(authFlowId) && modulePreparationCancellation === preparationCancellation) {
                        modulePreparationCancellation = null
                        authTask.invoke()
                    }
                }

                override fun onPreparationError(errMsgId: Int, errString: CharSequence?) {
                    if (!isCurrentAuthFlow(authFlowId)) {
                        return
                    }
                    val reason = mapPreparationError(errMsgId)
                    val canceledResults = builder.availableTypesForCancellation().map { type ->
                            AuthenticationResult(
                                type,
                                reason = reason,
                                description = errString?.takeIf { it.isNotBlank() }
                                    ?: if (reason == AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR) {
                                        getMissingPermissionsDescription()
                                    } else {
                                        null
                                    }
                            )
                        }.toSet()
                    dispatchAfterFlowFinished(
                        finishFlow = { finishAuthFlow(authFlowId) },
                        dispatch = { callback.onCanceled(canceledResults) }
                    )
                }

                override fun onPreparationCanceled() {
                    if (!isCurrentAuthFlow(authFlowId)) {
                        return
                    }
                    val canceledResults = builder.availableTypesForCancellation().map { type ->
                            AuthenticationResult(
                                type,
                                reason = AuthenticationFailureReason.CANCELED
                            )
                        }.toSet()
                    dispatchAfterFlowFinished(
                        finishFlow = { finishAuthFlow(authFlowId) },
                        dispatch = { callback.onCanceled(canceledResults) }
                    )

                }
            }
        )
    }

    private fun mapPreparationError(errMsgId: Int): AuthenticationFailureReason {
        return when (errMsgId) {
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS ->
                AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR

            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT ->
                AuthenticationFailureReason.NO_HARDWARE

            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                AuthenticationFailureReason.HARDWARE_UNAVAILABLE

            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT ->
                AuthenticationFailureReason.LOCKED_OUT

            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT ->
                AuthenticationFailureReason.HARDWARE_UNAVAILABLE

            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_TIMEOUT ->
                AuthenticationFailureReason.TIMEOUT

            else -> AuthenticationFailureReason.UNKNOWN
        }
    }

    private fun getMissingPermissionsDescription(deniedPermissions: Collection<String>? = null): CharSequence {
        // Failure delivery can run on Main after the flow has cleared its prepared routes.
        val cameraPermissionRequired = deniedPermissions?.contains(Manifest.permission.CAMERA)
            ?: builder.preparedRoutesRequireCameraPermission()
        val message = if (cameraPermissionRequired) {
            dev.skomlach.common.R.string.biometriccompat_camera_permission_required
        } else {
            dev.skomlach.common.R.string.biometriccompat_permissions_request_failed
        }
        return LocalizationHelper.getLocalizedString(builder.getContext(), message)
    }

    private fun blockedSensorResult(type: BiometricType, denial: SensorDenial): AuthenticationResult {
        if (denial.access == SensorAccess.PERMISSION_REQUIRED) {
            return AuthenticationResult(type, reason = AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR,
                description = getMissingPermissionsDescription(listOf(denial.permission)))
        }
        val message = when {
            denial.access == SensorAccess.UNAVAILABLE -> R.string.biometriccompat_face_error_hw_not_available
            denial.permission == Manifest.permission.CAMERA ->
                R.string.biometriccompat_sensor_privacy_start_use_camera_notification_content_title
            else -> R.string.biometriccompat_sensor_privacy_start_use_mic_notification_content_title
        }
        return AuthenticationResult(type, reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
            description = biometricText(message))
    }

    private fun prepareSensorRoutes(
        callback: AuthenticationCallback,
        authFlowId: Long,
        stage: SensorCheckStage,
        authTask: () -> Unit
    ) {
        val beforePermissions = stage == SensorCheckStage.DISCOVERY
        val sensorStage = if (stage == SensorCheckStage.CAPTURE &&
            (builder.isSilentAuthEnabled() || builder.forceDeviceCredential())
        ) SensorCheckStage.PREPARATION else stage
        val host = builder.getActivity()
        val input = builder.extras
        readFlowStatus(authFlowId, read = {
            builder.prepareRoutes()
            val sensors = BiometricSensorAccess(sensorStage)
            val types = if (builder.enroll) builder.getAllAvailableTypes() else builder.getAuthenticationExecutionTypes()
            val blocked = types.mapNotNull { type ->
                val route = builder.selectedRoute(type) ?: return@mapNotNull null
                sensors.denial(route, input)?.let { type to it }
            }
            blocked to sensors.requiresResumedHost
        }) { (blocked, requiresHost) ->
            val requireAll = builder.getBiometricAuthRequest().confirmation == BiometricConfirmation.ALL
            if (beforePermissions && requireAll) builder.freezeAuthenticationRequirements()

            fun proceed() {
                if (!beforePermissions && (failIfNoActiveBiometrics(callback, authFlowId) ||
                        failIfNoEffectiveBiometrics(callback, authFlowId))) return
                val hostLost = requiresHost && (host == null || builder.getActivity() !== host ||
                    host.isFinishing || host.isDestroyed || host.lifecycle.currentState != Lifecycle.State.RESUMED)
                if (hostLost || sensorStage == SensorCheckStage.CAPTURE && builder.extras !== input) {
                    cancelCurrentFlow()
                } else authTask()
            }

            if (blocked.isEmpty()) {
                proceed()
                return@readFlowStatus
            }
            fun cancelBlocked() {
                if (blocked.any { (_, denial) -> denial.access == SensorAccess.FOREGROUND_REQUIRED }) {
                    cancelCurrentFlow()
                    return
                }
                val results = blocked.mapTo(LinkedHashSet()) { (type, denial) -> blockedSensorResult(type, denial) }
                dispatchAfterFlowFinished({ finishAuthFlow(authFlowId) }, { callback.onCanceled(results) })
            }
            if (requireAll) {
                cancelBlocked()
            } else {
                blocked.forEach { (type, _) -> builder.disableBiometricType(type) }
                readFlowStatus(authFlowId, builder::prepareRoutes) { remaining ->
                    if (remaining.isEmpty()) cancelBlocked() else proceed()
                }
            }
        }
    }

    private fun canStartNativeBeforeSoftwarePreparation(): Boolean =
        canPrepareSoftwareAlongsideNative(
            builder.enroll,
            builder.isSilentAuthEnabled() || builder.forceDeviceCredential() || builder.isSystemBiometricUiMissing(),
            builder.getBiometricAuthRequest().confirmation,
            builder.getPrimaryAvailableTypes().any {
                builder.selectedRoute(it)?.usesBiometricPromptHardware == true
            },
            shouldUseBiometricPromptImpl()
        )

    private fun shouldUseBiometricPromptImpl(): Boolean {
        if (builder.authenticationStageTypes != null && builder.getAuthenticationExecutionTypes().none {
                builder.selectedRoute(it)?.usesBiometricPromptHardware == true
            }) return false
        if (builder.getBiometricAuthRequest().provider == BiometricProviderType.SOFTWARE) {
            return false
        }

        if (builder.hasSoftwareEnrollTargets()) return false

        if (isHigherPrioritySoftwareSelectedThanBiometricPrompt()) {
            return false
        }

        if (builder.getBiometricAuthRequest().api == BiometricApi.BIOMETRIC_API) {
            return true
        }

        if (builder.getBiometricAuthRequest().api == BiometricApi.AUTO &&
            !HardwareAccessImpl.getInstance(builder.getBiometricAuthRequest()).isNewBiometricApi
        ) {
            return false
        }

        return builder.getAuthenticationExecutionTypes().any { type ->
            isSelectedBiometricPromptHardwareType(type)
        }
    }

    private fun isHigherPrioritySoftwareSelectedThanBiometricPrompt(): Boolean {
        val selectedRoutes = builder.getAuthenticationExecutionTypes()
            .mapNotNull { type -> builder.selectedRoute(type) }
        return selectedRoutes.any { it.usesBiometricPromptHardware } &&
                selectedRoutes.any { it.hasAboveSystemSoftwarePriority }
    }

    private fun getUsedPermissionsMapForSelectedModules(): List<Pair<BiometricType, List<String>>> {
        val types = if (builder.enroll) builder.getAllAvailableTypes() else builder.getAuthenticationExecutionTypes()
        return types.map { type ->
            val permissions = builder.getSelectedTypePermissions(type)
            Pair(
                type,
                permissions
            )
        }
    }

    private fun getUsedPermissionsForSelectedModules(): List<String> {
        return getUsedPermissionsMapForSelectedModules()
            .flatMap { it.second }
            .distinct()
    }

    private fun getSoftwarePreparationTypes(): Set<BiometricType> {
        return builder.getAuthenticationExecutionTypes()
            .filter { type -> isSelectedSoftwareType(type) }
            .toSet()
    }

    private fun isSelectedBiometricPromptHardwareType(type: BiometricType): Boolean {
        return builder.selectedRoute(type)?.usesBiometricPromptHardware == true
    }

    private fun isSelectedSoftwareType(type: BiometricType): Boolean {
        return builder.selectedRoute(type)?.provider == BiometricProviderType.SOFTWARE
    }

    private fun getSelectedBiometricModule(type: BiometricType): BiometricModule? {
        return builder.selectedRoute(type)?.module
    }

    private fun untrustedAccessibilityResults(): Set<AuthenticationResult> =
        builder.availableTypesForCancellation().mapTo(LinkedHashSet()) {
            AuthenticationResult(it, reason = AuthenticationFailureReason.CANCELED_BY_USER,
                description = LocalizationHelper.getLocalizedString(
                    builder.getContext(), R.string.biometriccompat_untrusted_a11y_error
                ))
        }


    private fun authenticateInternal(
        callback: AuthenticationCallback,
        credentialOnly: Boolean = false,
        fromCompatFallback: Boolean = false
    ) {
        val authFlowId = ownedAuthFlowGeneration.get()
        if (!isCurrentAuthFlow(authFlowId)) return
        fun resultTypes() = builder.availableTypesForCancellation()
        BiometricLoggerImpl.e("BiometricPromptCompat.authenticateInternal();  isDeviceCredentialFallbackAllowed=${builder.isDeviceCredentialFallbackAllowed()}; forceDeviceCredential=${builder.forceDeviceCredential()}")
        if (builder.getActivity() == null) {
            BiometricLoggerImpl.e(
                IllegalStateException(),
                LocalizationHelper.getLocalizedString(
                    builder.getContext(),
                    R.string.biometriccompat_window_error
                )

            )
            callback.onFailed(resultTypes().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.INTERNAL_ERROR,
                    description = LocalizationHelper.getLocalizedString(
                        builder.getContext(),
                        R.string.biometriccompat_window_error
                    )
                )
            }.toSet())
            return
        }
        try {
            credentialStageStarted = credentialOnly || builder.forceDeviceCredential()
            confirmedCredentialGeneration = null
            if (!credentialStageStarted) {
                BiometricLoggerImpl.d("BiometricPromptCompat.authenticateInternal() - impl.authenticate $impl")
                BiometricLoggerImpl.d("BiometricPromptCompat BiometricOpeningTime: authenticateInternal >> regular ${SystemClock.elapsedRealtime() - startTs} ms")
                startTsImpl = SystemClock.elapsedRealtime()
                implementationStarted = true
                impl.authenticate(callback)
            } else {
                BiometricLoggerImpl.d("BiometricPromptCompat BiometricOpeningTime: authenticateInternal >> credentials ${SystemClock.elapsedRealtime() - startTs} ms")
                backgroundDetectorCache.peek(Unit)?.detachListeners()
                if (implementationStarted) {
                    impl.cancelAuthentication()
                    implementationStarted = false
                }
                if (builder.getCryptographyPurpose() != null) {
                    callback.onFailed(resultTypes().map {
                        AuthenticationResult(
                            it,
                            reason = AuthenticationFailureReason.CRYPTO_ERROR,
                            description = LocalizationHelper.getLocalizedString(
                                builder.getContext(),
                                R.string.biometriccompat_cryptography_not_supported_error
                            )
                        )
                    }.toSet())
                    return
                }
                fun launchCredential(title: CharSequence, generation: Long) {
                    val host = builder.getActivity()
                    if (host == null) {
                        cancelCurrentFlow()
                        return
                    }
                    val credentialTitle = if (fromCompatFallback) builder.getTitle() ?: title else title
                    val description = if (fromCompatFallback) builder.getDescription() else
                        LocalizationHelper.getLocalizedString(host, R.string.biometriccompat_use_devicecredentials)
                    fun permitsSelectedCredential() = !fromCompatFallback ||
                        BiometricFallbackAction.DeviceCredential in builder.getCompatFallbackActions()
                    // Every credential stage uses the system screen-lock confirmation. A
                    // biometric backend is never allowed to produce this stage's result.
                    cancelOwnedUi = CredentialsRequestFragment.launchOwned(host, credentialTitle, description,
                        useSystemBiometricPrompt = fromCompatFallback,
                        subtitle = builder.getSubtitle().takeIf { fromCompatFallback },
                        canLaunch = {
                            isCurrentAuthFlow(authFlowId) &&
                                    generation == A11yDetection.settingsGeneration &&
                                    permitsSelectedCredential()
                        }
                    ) { verified ->
                        if (!isCurrentAuthFlow(authFlowId)) return@launchOwned
                        cancelOwnedUi = null
                        if (generation != A11yDetection.settingsGeneration) {
                            callback.onCanceled(untrustedAccessibilityResults())
                        } else if (verified && permitsSelectedCredential()) {
                            confirmedCredentialGeneration = generation
                            callback.onSucceeded(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY)))
                        } else {
                            callback.onCanceled(resultTypes().mapTo(LinkedHashSet()) {
                                AuthenticationResult(it, reason = AuthenticationFailureReason.CANCELED_BY_USER,
                                    description = LocalizationHelper.getLocalizedString(
                                        builder.getContext(), R.string.biometriccompat_credentials_error
                                    ))
                            })
                        }
                    }
                    callback.onUIOpened()
                }
                val context = builder.getContext()
                val previousTitle = builder.getTitle() ?: ""
                readFlowStatus(authFlowId, {
                    val app = AndroidContext.appContext
                    val title = runCatching {
                        val info = app.applicationInfo
                        app.packageManager.getApplicationLabel(info).ifEmpty { app.getString(info.labelRes) }
                    }.getOrDefault(previousTitle)
                    trustedCredentialAccessibilityGeneration(context) to title
                }, timeoutMillis = CREDENTIAL_STATUS_TIMEOUT_MS) { (generation, title) ->
                    val host = builder.getActivity()
                    if (host == null) {
                        cancelCurrentFlow()
                    } else if (generation != null && generation == A11yDetection.settingsGeneration) {
                        launchCredential(title, generation)
                    } else {
                        cancelOwnedUi = UntrustedAccessibilityFragment.launchOwned(host, title,
                            canLaunchSettings = { isCurrentAuthFlow(authFlowId) && activeCompletion?.isFinishing() != true }
                        ) { checkedGeneration ->
                            if (!isCurrentAuthFlow(authFlowId)) return@launchOwned
                            cancelOwnedUi = null
                            if (checkedGeneration != null) launchCredential(title, checkedGeneration)
                            else callback.onCanceled(untrustedAccessibilityResults())
                        }
                        callback.onUIOpened()
                    }
                }
            }
        } catch (e: IllegalStateException) {
            callback.onFailed(resultTypes().map {
                AuthenticationResult(
                    it,
                    reason = AuthenticationFailureReason.INTERNAL_ERROR,
                    description = biometricInternalErrorDescription()
                )
            }.toSet())
        }
    }

    fun cancelAuthentication() {
        authStartup.cancelQueued()
        cancelByUser()
    }

    private fun cancelByUser() {
        cancelCurrentFlow(AuthenticationFailureReason.CANCELED_BY_USER, cancelPendingEnrollment = true)
    }

    private fun cancelCurrentFlow(
        reason: AuthenticationFailureReason = AuthenticationFailureReason.CANCELED,
        cancelPendingEnrollment: Boolean = false
    ) {
        val authFlowId = ownedAuthFlowGeneration.get()
        if (authFlowId < 0L || authFlowGeneration.get() != authFlowId || !authFlowInProgress.get()) return
        val currentCompletion = activeCompletion
        if (ownedAuthFlowGeneration.get() != authFlowId) return
        if (cancelPendingEnrollment) {
            currentCompletion?.cancelPendingEnrollment()
        }
        if (currentCompletion?.isFinishing() == true) return
        val previous = canceledAuthFlowGeneration.getAndAccumulate(authFlowId, ::maxOf)
        if (previous >= authFlowId) return
        ExecutorHelper.post {
            if (authFlowGeneration.get() != authFlowId || !authFlowInProgress.get()) return@post
            val callback = activeAuthCallback
            val results = cancellationResults(builder.availableTypesForCancellation(), reason)
            val completion = activeCompletion
            if (completion != null) {
                completion.finish { callback?.onCanceled(results) }
            } else {
                dispatchAfterFlowFinished(
                    finishFlow = { finishAuthFlow(authFlowId) },
                    dispatch = { callback?.onCanceled(results) }
                )
            }
        }
    }

    private fun isCurrentAuthFlow(authFlowId: Long): Boolean {
        return ownedAuthFlowGeneration.get() == authFlowId && isAuthFlowActive(
            expectedGeneration = authFlowId,
            currentGeneration = authFlowGeneration.get(),
            inProgress = authFlowInProgress.get(),
            canceled = canceledAuthFlowGeneration.get() == authFlowId
        )
    }

    private fun authFlowOwner(authFlowId: Long): () -> Boolean {
        val owner = ownedAuthFlowGeneration
        val canceled = canceledAuthFlowGeneration
        return {
            owner.get() == authFlowId && isAuthFlowActive(
                expectedGeneration = authFlowId,
                currentGeneration = authFlowGeneration.get(),
                inProgress = authFlowInProgress.get(),
                canceled = canceled.get() == authFlowId
            )
        }
    }

    private fun finishAuthFlow(authFlowId: Long): Boolean {
        if (!ownedAuthFlowGeneration.compareAndSet(authFlowId, -1L)) return false
        initialSoftwarePreparation?.cancel()
        initialSoftwarePreparation = null
        modulePreparationCancellation?.cancel()
        modulePreparationCancellation = null
        runCatching { cancelOwnedUi?.invoke() }.onFailure { BiometricLoggerImpl.e(it) }
        cancelOwnedUi = null
        awaitingSystemEnrollment = false
        builder.endAuthFlow(authFlowId)
        backgroundDetectorCache.endFlow(authFlowId)
        implementationCache.endFlow(authFlowId)
        activeCompletion = null
        activeAuthCallback = null
        implementationStarted = false
        credentialStageStarted = false
        confirmedCredentialGeneration = null
        return authFlowInProgress.finishAuthFlowIfCurrent(
            expectedGeneration = authFlowId,
            currentGeneration = authFlowGeneration.get()
        )
    }

    @ColorInt
    fun getDialogMainColor(): Int {
        if (!API_ENABLED)
            return ContextCompat.getColor(builder.getContext(), R.color.material_grey_50)
        return DialogMainColor.getColor(
            builder.getContext(),
            DarkLightThemes.isNightModeCompatWithInscreen(builder.getContext())
        )
    }

    abstract class AuthenticationCallback {
        // Reject a known local compromise before dispatch; this cannot attest an unmodified process.
        internal fun hookFailureOrNull(results: Set<AuthenticationResult>): Set<AuthenticationResult>? =
            hookDetectionFailure(results, reference.get())

        @MainThread
        @CallSuper
        @Throws(BiometricAuthException::class) // Retained for Java source compatibility; no longer thrown here.
        open fun onSucceeded(confirmed: Set<AuthenticationResult>) {
            // Rejection happens before dispatch, even when a consumer does not call super.
        }

        @MainThread
        open fun onCanceled(canceled: Set<AuthenticationResult>) {
        }

        /** Terminal result for an app-provided option. [optionIndex] is zero-based in builder order. */
        @MainThread
        open fun onCustomFallbackSelected(optionIndex: Int) {}

        /** A non-terminal mismatch. The current prompt remains active. */
        @MainThread
        open fun onAuthAttemptFailed(type: BiometricType) {}

        /** Terminal for the system branch only. Other selected providers may still succeed. */
        @MainThread
        open fun onSystemPromptError(code: Int, message: CharSequence) {}

        @MainThread
        open fun onFailed(
            canceled: Set<AuthenticationResult>
        ) {
        }

        /** Advisory signal only: it neither authorizes nor denies the operation by itself. */
        @MainThread
        open fun onSupplementalResult(result: SupplementalBiometricResult) {}

        @MainThread
        open fun onUIOpened() {
        }

        @MainThread
        open fun onUIClosed() {
        }
    }

    class Builder(
        private val biometricAuthRequest: BiometricAuthRequest,
        private var activity: FragmentActivity? = null
    ) {
        companion object {
            init {
                //lazy init
                init()
            }
        }

        private val availableTypeCache = AuthFlowRouteCache<Boolean, HashSet<BiometricType>>(serializeCalculation = false)
        private val systemBiometricUiCache = AuthFlowRouteCache<Unit, SystemBiometricUiStatus>(serializeCalculation = false)
        private data class FrameworkFingerprintUiEvidence(
            val owners: VerifiedFrameworkFingerprintUiOwners,
            val sensor: FingerprintSensorEvidence
        )

        private val frameworkFingerprintUiCache =
            AuthFlowRouteCache<Unit, FrameworkFingerprintUiEvidence>(serializeCalculation = false)
        private val filteredTypeCache = AuthFlowRouteCache<Boolean, Set<BiometricType>>(serializeCalculation = false)
        private val disabledModuleTags = Collections.synchronizedSet(HashSet<Int>())
        private val disabledBiometricTypes = Collections.synchronizedSet(HashSet<BiometricType>())
        internal var deferSoftwarePreparation = false
        internal var waitingForAuthWithoutPromptFragment = false
        internal var nativeErrorReceivedAt: Long? = null
        @Volatile internal var authFlowActive: () -> Boolean = { true }
        private val selectedRouteCache =
            AuthFlowRouteCache<BiometricType, SelectedBiometricRoute?>(serializeCalculation = false)
        private val legacyModuleCache = AuthFlowRouteCache<BiometricType, BiometricModule?>(serializeCalculation = false)
        private val effectiveEnrollTypesCache = AuthFlowRouteCache<Unit, Set<BiometricType>>(serializeCalculation = false)
        private val enrollmentStateCache = AuthFlowRouteCache<BiometricType, BiometricAuthState>(serializeCalculation = false)
        private val systemEnrollmentHardwareCache = AuthFlowRouteCache<BiometricType, Boolean>(serializeCalculation = false)
        private data class DeferredRoutes(
            val admitted: Map<BiometricType, SelectedBiometricRoute> = emptyMap(),
            val excluded: Set<BiometricType> = emptySet()
        )
        @Volatile private var deferredRoutes = DeferredRoutes()
        private val primaryAvailableTypes: HashSet<BiometricType>
            get() = availableTypeCache.getOrPut(true) {
            val types = HashSet<BiometricType>()
            val isNewBiometric =
                HardwareAccessImpl.getInstance(biometricAuthRequest).isNewBiometricApi
            val api =
                if (isNewBiometric) BiometricApi.BIOMETRIC_API else BiometricApi.LEGACY_API
            if (biometricAuthRequest.type == BiometricType.BIOMETRIC_ANY) {
                for (type in requestedTypes()) {
                    val request = biometricAuthRequest.withApi(api).withType(type)
                    if (enroll) {
                        val combinedReady = !isNewBiometric &&
                                isAnyEnrollTypeReady(
                                    type,
                                    BiometricManagerCompat.getAuthSnapshot(
                                        request.withProvider(
                                            provider = BiometricProviderType.COMBINED
                                        )
                                    )
                                )
                        val hardwareReady = !combinedReady &&
                                isAnyEnrollTypeReady(
                                    type,
                                    BiometricManagerCompat.getAuthSnapshot(
                                        request.withProvider(
                                            provider = BiometricProviderType.HARDWARE
                                        )
                                    )
                                )
                        if (combinedReady || hardwareReady) {
                            types.add(type)
                        }
                    } else if (BiometricManagerCompat.getAuthSnapshot(request).available) {
                        types.add(type)
                    }
                }
                if (!enroll && types.isEmpty() && isNewBiometric &&
                    BiometricManagerCompat.untypedSystemBiometricRoute(biometricAuthRequest) != null
                ) types.add(BiometricType.BIOMETRIC_ANY)
            } else {
                if (enroll) {
                    val combinedReady = !isNewBiometric &&
                            isAnyEnrollTypeReady(
                                biometricAuthRequest.type,
                                BiometricManagerCompat.getAuthSnapshot(
                                    biometricAuthRequest.withProvider(provider = BiometricProviderType.COMBINED)
                                )
                            )
                    val hardwareReady = !combinedReady &&
                            isAnyEnrollTypeReady(
                                biometricAuthRequest.type,
                                BiometricManagerCompat.getAuthSnapshot(
                                    biometricAuthRequest.withProvider(provider = BiometricProviderType.HARDWARE)
                                )
                            )
                    if (combinedReady || hardwareReady)
                        types.add(biometricAuthRequest.type)
                } else if (BiometricManagerCompat.getAuthSnapshot(biometricAuthRequest).available)
                    types.add(biometricAuthRequest.type)

            }
            types
        }
        private val secondaryAvailableTypes: HashSet<BiometricType>
            get() = availableTypeCache.getOrPut(false) {
            val types = HashSet<BiometricType>()
            if (HardwareAccessImpl.getInstance(biometricAuthRequest).isNewBiometricApi) {
                if (biometricAuthRequest.type == BiometricType.BIOMETRIC_ANY) {
                    for (type in requestedTypes()) {
                        val request =
                            biometricAuthRequest.withApi(BiometricApi.LEGACY_API).withType(type)
                        val combinedReady = enroll &&
                                isAnyEnrollTypeReady(
                                    type,
                                    BiometricManagerCompat.getAuthSnapshot(
                                        request.withProvider(
                                            provider = BiometricProviderType.COMBINED
                                        )
                                    )
                                )
                        if (combinedReady) {
                            types.add(type)
                        } else if (!enroll &&
                            BiometricManagerCompat.getAuthSnapshot(request).available
                        ) {
                            types.add(type)
                        }
                }
                } else {
                    val combinedReady = enroll &&
                            isAnyEnrollTypeReady(
                                biometricAuthRequest.type,
                                BiometricManagerCompat.getAuthSnapshot(
                                    biometricAuthRequest.withProvider(provider = BiometricProviderType.COMBINED)
                                )
                            )
                    if (combinedReady) {
                        types.add(biometricAuthRequest.type)
                    } else if (BiometricManagerCompat.getAuthSnapshot(biometricAuthRequest).available)
                        types.add(biometricAuthRequest.type)
                }
                types.removeAll(primaryAvailableTypes)
            }
            types
        }

        private fun isAnyEnrollTypeReady(
            type: BiometricType,
            snapshot: BiometricAuthSnapshot
        ): Boolean {
            val module = LegacyBiometric.getSelectedBiometricModule(
                type,
                snapshot.request.provider,
                enroll,
                getDisabledModuleTags()
            )
            val moduleState = module?.getModuleState()
            val shouldPreferModule = snapshot.request.provider == BiometricProviderType.SOFTWARE ||
                    !hasBiometricPromptHardwareType(type) ||
                    (!shouldPreferSystemHardwareFace(type) &&
                            (module?.priority ?: BiometricModule.PRIORITY_SYSTEM_HARDWARE) >
                            BiometricModule.PRIORITY_SYSTEM_HARDWARE)
            return isSetupRouteSelectable(snapshot.state, moduleState, shouldPreferModule)
        }

        private var silentAuth = false
        private var authWindowSec = 30

        private var dialogTitle: CharSequence? = null
            get() {
                if (field.isNullOrEmpty())
                    field = BiometricTitle.getRelevantTitle(
                        getActivity() ?: getContext(),
                        if (trustPolicyFlowId == -1L) getAllAvailableTypes() else preparedAvailableTypes
                    )
                return field
            }

        private var dialogSubtitle: CharSequence? = null

        private var dialogDescription: CharSequence? = null

        private var negativeButtonText: CharSequence? = null
        private var fallbackOptions: BiometricFallbackOptions? = null
        private var activeFallbackOptions: BiometricFallbackOptions? = null
        internal var onCompatFallbackSelected: ((BiometricFallbackAction) -> Boolean)? = null

        private lateinit var multiWindowSupport: MultiWindowSupport
        private var inBubbleTask = false

        private var notificationEnabled = false

        private var backgroundBiometricIconsEnabled = true
        internal var foregroundFeedback: ForegroundFeedbackSession? = null
        private var biometricFeedbackOptions = BiometricFeedbackOptions()

        /** Configure the app-window message card. Does not alter biometric routing or trust. */
        fun setBiometricFeedbackOptions(options: BiometricFeedbackOptions): Builder {
            biometricFeedbackOptions = options
            return this
        }

        fun getBiometricFeedbackOptions(): BiometricFeedbackOptions = biometricFeedbackOptions

        internal var systemPromptOwnsUi = false
        internal var frameworkFingerprintUiOwner = AuthenticationUiOwner.UNKNOWN
        private var declaredFrameworkFingerprintWindowMode: FrameworkFingerprintUiProfile.WindowMode? = null

        /**
         * Presentation override for a framework FingerprintManager stage only.
         * Set SYSTEM only after verifying that this runtime/backend supplies a complete prompt.
         * UNKNOWN keeps automatic compatibility behavior; it does not probe by window focus.
         * Mixed requests run a system-owned fingerprint stage before remaining compat routes.
         * Software and known missing-system-UI exceptions retain compat UI.
         * This setting never changes authentication routing or accepted sensor/crypto results.
         */
        fun setFrameworkFingerprintUiOwner(owner: AuthenticationUiOwner): Builder {
            frameworkFingerprintUiOwner = owner
            return this
        }

        /**
         * The verified host mode for choosing a scoped [FrameworkFingerprintUiProfile].
         * Supply the current mode for each request when the app owns the multi-window or Bubble
         * host identity. Null clears the declaration. For ambiguous multi-window hosts, the
         * verified owners for App Bubble and other multi-window modes must agree.
         */
        fun setFrameworkFingerprintUiWindowMode(mode: FrameworkFingerprintUiProfile.WindowMode?): Builder {
            declaredFrameworkFingerprintWindowMode = mode
            return this
        }

        private data class CryptoRequest(
            val purpose: BiometricCryptographyPurpose? = null,
            val appFlowDecryption: AppFlowDecryption? = null,
            val fallbackAllowed: Boolean = false
        )
        private var configuredCryptoRequest = CryptoRequest()
        private var activeCryptoRequest: CryptoRequest? = null
        private val cryptoRequest get() = activeCryptoRequest ?: configuredCryptoRequest

        @ColorInt
        private var colorNavBar: Int = Color.TRANSPARENT

        @ColorInt
        private var dividerColor: Int = Color.TRANSPARENT

        @ColorInt
        private var colorStatusBar: Int = Color.TRANSPARENT

        @Volatile private var isTruncateChecked: Boolean? = null


        private var isDeviceCredentialFallbackAllowed: Boolean = true
        private var forcedCredentialOverride: Boolean? = null
        private var flowCredentialOverride: Boolean? = null
        private var automaticCryptoVerification = false
        @Volatile private var authHost: FragmentActivity? = null
        @Volatile private var authHostDestroyed = false
        private var authHostObserver: DefaultLifecycleObserver? = null
        @Volatile private var lastKnownPermanentLockout = false
        @Volatile private var preparedCredentialStatus: CredentialStatus? = null
        @Volatile private var preparedAvailableTypes: Set<BiometricType> = emptySet()

        internal data class CredentialStatus(val deviceSecure: Boolean, val permanentlyLocked: Boolean)

        internal fun readCredentialStatus(): CredentialStatus {
            return CredentialStatus(
                BiometricManagerCompat.isDeviceSecureAvailable(),
                BiometricManagerCompat.isBiometricSensorPermanentlyLocked(biometricAuthRequest)
            )
        }

        internal fun acceptPreparedStatus(types: Set<BiometricType>, status: CredentialStatus) {
            preparedAvailableTypes = types
            preparedCredentialStatus = status
            lastKnownPermanentLockout = status.permanentlyLocked
        }

        internal fun availableTypesForCancellation(): Set<BiometricType> =
            preparedAvailableTypes.ifEmpty { setOf(biometricAuthRequest.type) }

        internal fun wasPermanentlyLocked(): Boolean = preparedCredentialStatus?.permanentlyLocked == true
        internal var enroll: Boolean = false
        @Volatile internal var enrollmentCredentialProof: EnrollmentCredentialProof? = null
        internal var extras: Bundle? = null
        internal var behaviorAuthMode: BehaviorAuthMode = BehaviorAuthMode.EXPLICIT
        internal var passiveBehaviorOwner: Any? = null
        private var behaviorModeSpecified = false
        private var activeBehaviorSelection: Boolean? = null

        // Existing integrations may opt in via a mode, a capture surface or sealed provider extras.
        private fun behaviorSelected() = behaviorModeSpecified || passiveBehaviorOwner != null ||
            behaviorTypingView.get() != null ||
            behaviorSignatureContainer.get() != null || extras?.let {
                it.containsKey("behavior.account_id") || it.containsKey("behavior.mode") ||
                    it.containsKey("behavior.session_nonce")
            } == true

        internal fun includesBehavior() = activeBehaviorSelection ?: behaviorSelected()

        internal fun requestedTypes() = biometricAuthRequest.expandedTypes(includesBehavior())
        private var behaviorTypingView = WeakReference<TextView?>(null)
        private var behaviorSignatureContainer = WeakReference<ViewGroup?>(null)
        private val confirmedEnrollTypes = Collections.synchronizedSet(LinkedHashSet<BiometricType>())
        private val rollbackEligibleEnrollTypes = LinkedHashSet<BiometricType>()
        private fun newEnrollmentSession(): EnrollmentRollbackSession<SoftwareBiometricModule> {
            val transaction = SoftwareBiometricEnrollmentVisibility.commits.newTransaction()
            return EnrollmentRollbackSession(
                start = { it.trackEnrollmentRollback(transaction) },
                finish = { module, scope, succeeded -> module.finishEnrollmentRollback(scope, succeeded) },
                transaction = transaction
            )
        }
        private var softwareEnrollments = newEnrollmentSession()
        internal var voicePhrase: CharSequence? = null
        internal var isUIOpened = AtomicBoolean(false)
        private var observer: Observer<Activity?>? = null

        private fun observeWindowColors() {
            if (observer != null) return
            val activityObserver = object : Observer<Activity?> {
                override fun onChanged(context: Activity?) {
                    val host = context ?: return
                    if (host !== getActivity()) return
                    colorNavBar = host.window.navigationBarColor
                    colorStatusBar = host.window.statusBarColor
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        dividerColor = host.window.navigationBarDividerColor
                    }
                    if (!isSilentAuthEnabled() && isUIOpened.get()) {
                        ExecutorHelper.post {
                            if (observer !== this || !isUIOpened.get() || host !== getActivity()) return@post
                            StatusBarTools.setNavBarAndStatusBarColors(
                                host.window,
                                DialogMainColor.getColor(
                                    getContext(),
                                    DarkLightThemes.isNightModeCompatWithInscreen(getContext())
                                ),
                                DialogMainColor.getColor(
                                    getContext(),
                                    !DarkLightThemes.isNightModeCompatWithInscreen(getContext())
                                ),
                                getStatusBarColor()
                            )
                        }
                    }
                }
            }
            observer = activityObserver
            ExecutorHelper.post {
                if (observer === activityObserver) {
                    getActivity()?.let { AndroidContext.resumedActivityLiveData.observe(it, activityObserver) }
                }
            }
        }

        init {

            scanRuntimeHooks()
            readHostWindow()
        }

        /** Only a fresh, unlaunched builder can be moved into the library's prompt window. */
        internal fun attachPromptHost(host: FragmentActivity) {
            check(trustPolicyFlowId == -1L && authHost == null)
            activity = host
            readHostWindow()
        }

        private fun readHostWindow() {
            getActivity()?.let { context ->
                this.colorNavBar = context.window.navigationBarColor
                this.colorStatusBar = context.window.statusBarColor
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dividerColor = context.window.navigationBarDividerColor
                }
            }
            if (API_ENABLED) {
                multiWindowSupport = activity?.let { MultiWindowSupport.get(it) } ?: MultiWindowSupport.get()
            }
        }

        constructor(dummy_reference: FragmentActivity) : this(
            BiometricAuthRequest.default(), dummy_reference
        )

        /* Access modifiers changed, original: protected */
        @Throws(Throwable::class)
        fun finalize() {
            release()
        }

        fun release() {
            val releasedObserver = observer
            observer = null
            ExecutorHelper.post {
                releasedObserver?.let(AndroidContext.resumedActivityLiveData::removeObserver)
            }
        }

        fun isSilentAuthEnabled(): Boolean {
            return silentAuth
        }

        fun getAuthWindow(): Int {
            return authWindowSec
        }

        fun enableSilentAuth(authWindowSec: Int = 30) {
            if (authWindowSec <= 0) throw IllegalArgumentException("AuthWindow can't be less then 0")
            BiometricLoggerImpl.e(
                "WARNING!!!\n" +
                        "Keep in mind - some devices use the own built-in animations " +
                        "(camera animation for Face/Iris) or other type of UI " +
                        "(Fingerprint dialog and/or under-screen recognition animation)" +
                        " and this leads to the uselessness of this function. " +
                        "Use BiometricManagerCompat.isSilentAuthAvailable() to check"
            )
            this.authWindowSec = authWindowSec
            this.silentAuth = true
        }

        fun shouldAutoVerifyCryptoAfterSuccess(): Boolean {
            //Known issue: at least "OnePlus 9" call onSuccess when "Cancel" button clicked,
            //so checking the crypto is only the way to check real reason - it's Canceled or Success

            //Due to limitations, applicable only for Fingerprint
            //https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/issues/305
            return cryptoRequest.purpose == null &&
                    deviceInfo?.model?.startsWith("OnePlus 9", ignoreCase = true) == true &&
                    Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2 &&
                    BiometricType.BIOMETRIC_FINGERPRINT in getAuthenticationExecutionTypes()
        }

        internal fun prepareAutomaticCryptoVerification(systemPrompt: Boolean) {
            automaticCryptoVerification = systemPrompt && !enroll && shouldAutoVerifyCryptoAfterSuccess() &&
                    selectedRoute(BiometricType.BIOMETRIC_FINGERPRINT)?.usesBiometricPromptHardware == true
        }

        internal fun shouldVerifyAutomaticCrypto(): Boolean =
            automaticCryptoVerification && cryptoRequest.purpose == null && !forceDeviceCredential()

        internal fun getAuthenticationCryptographyPurpose(): BiometricCryptographyPurpose? =
            getCryptographyPurpose() ?: if (shouldVerifyAutomaticCrypto()) {
                BiometricCryptographyPurpose(BiometricCryptographyPurpose.ENCRYPT)
            } else null

        internal fun allowsAuthenticationCryptoFallback(): Boolean =
            isCryptoFallbackAllowed() && !shouldVerifyAutomaticCrypto()

        internal fun setCredentialStage(force: Boolean) {
            flowCredentialOverride = force
        }

        fun getTitle(): CharSequence? {
            return dialogTitle
        }

        fun getSubtitle(): CharSequence? {
            return dialogSubtitle
        }

        fun getDescription(): CharSequence? {
            return dialogDescription
        }

        fun getNavBarColor(): Int {
            return colorNavBar
        }

        fun getStatusBarColor(): Int {
            return colorStatusBar
        }

        fun getDividerColor(): Int {
            return dividerColor
        }

        fun forceDeviceCredential(): Boolean {
            if (!isDeviceCredentialFallbackAllowed()) return false
            return flowCredentialOverride ?: forcedCredentialOverride ?: preparedCredentialStatus?.permanentlyLocked
                ?: lastKnownPermanentLockout
        }

        internal fun requestsExplicitCredentialOnly(): Boolean =
            !systemPolicy.systemOnly && canStartForcedCredentialOnly(
                enroll = setupFlow,
                explicitlyAllowed = forcedCredentialOverride == true && isDeviceCredentialFallbackAllowed,
                confirmation = biometricAuthRequest.confirmation,
                minimumTrust = getBiometricTrustPolicy().minimumTrust
            )

        internal fun allowsCredentialOnlyCompletion(): Boolean = !systemPolicy.systemOnly && canFinishWithDeviceCredential(
            setupFlow, biometricAuthRequest.confirmation, getBiometricTrustPolicy().minimumTrust
        )

        fun isDeviceCredentialFallbackAllowed(): Boolean {
            return !systemPolicy.systemOnly && isDeviceCredentialFallbackAllowed && (preparedCredentialStatus?.deviceSecure
                ?: (trustPolicyFlowId == -1L && BiometricManagerCompat.isDeviceSecureAvailable()))
        }

        internal fun getCompatFallbackActions(): List<BiometricFallbackAction> =
            activeFallbackOptions?.visibleActions(
                supportsMultiple = supportsSystemFallbackOptions(),
                hasNegativeButton = negativeButtonText != null,
                allowsDeviceCredential = isDeviceCredentialFallbackAllowed() &&
                    allowsCredentialOnlyCompletion() && getCryptographyPurpose() == null
            ).orEmpty()


        fun isBackgroundBiometricIconsEnabled(): Boolean {
            return backgroundBiometricIconsEnabled
        }

        fun isNotificationEnabled(): Boolean {
            return notificationEnabled
        }

        fun isTruncateChecked(): Boolean {
            if (isTruncateChecked == null) {
                isTruncateChecked = false
                val check = Runnable {
                    TruncatedTextFix.recalculateTexts(
                        this,
                        object : TruncatedTextFix.OnTruncateChecked {
                            override fun onDone() {
                                isTruncateChecked = true
                            }
                        })
                }
                // Avoid an extra 50 ms readiness poll when preparation completes on this thread.
                if (Looper.myLooper() == Looper.getMainLooper()) check.run()
                else ExecutorHelper.post(check)
            }
            return isTruncateChecked == true
        }

        fun getPrimaryAvailableTypes(): Set<BiometricType> {
            return getEnabledTypes(primary = true)
                .filterNotTo(HashSet()) { shouldRouteLegacyBeforeSystemHardware(it) }
        }

        fun getSecondaryAvailableTypes(): Set<BiometricType> {
            val types = getEnabledTypes(primary = false).toHashSet()
            getEnabledTypes(primary = true)
                .filterTo(types) { shouldRouteLegacyBeforeSystemHardware(it) }
            deferredRoutes.admitted.keys.filterTo(types) { admittedDeferredRoute(it) != null }
            return types
        }

        fun getAllAvailableTypes(): Set<BiometricType> {
            val types = HashSet<BiometricType>()
            types.addAll(getPrimaryAvailableTypes())
            types.addAll(getSecondaryAvailableTypes())
            return types
        }

        internal fun getEffectiveAvailableTypes(): Set<BiometricType> {
            val allTypes = getAllAvailableTypes()
            if (!enroll) {
                return allTypes
            }

            return effectiveEnrollTypesCache.getOrPut(Unit) {
                resolveEffectiveEnrollTypes(
                    types = allTypes,
                    hasSystemHardware = ::hasSystemEnrollmentHardware,
                    keepSystemType = { type ->
                        shouldKeepSystemEnrollType(selectedRoute(type)) ||
                                shouldRouteLegacyBeforeSystemHardware(type)
                    },
                    isActive = { type ->
                        val state = getEnrollmentState(type)
                        state.hardwareDetected && !state.lockedOut && !state.permanentlyLocked
                    }
                ).toSet()
            }
        }

        internal fun hasSystemEnrollmentHardware(type: BiometricType): Boolean =
            systemEnrollmentHardwareCache.getOrPut(type) {
                BiometricManagerCompat.getAuthSnapshot(
                    BiometricAuthRequest.default().withType(type).withProvider(BiometricProviderType.HARDWARE)
                ).state.hardwareDetected
            }

        private fun getEnrollmentState(type: BiometricType): BiometricAuthState =
            enrollmentStateCache.getOrPut(type) {
                // Preflight handles policy blocks before permission prompts, including required factors.
                // Do not cache a reversible policy change as a permanent lockout.
                val state = selectedTypeSnapshot(type, ignoreCameraCheck = true).state
                if (Manifest.permission.CAMERA in getSelectedTypePermissions(type) &&
                    SensorPrivacyCheck.isCameraInUse() && !SensorPrivacyCheck.isCameraBlocked()
                ) {
                    state.copy(lockedOut = true)
                } else state
            }

        internal fun prepareRoutes(): Set<BiometricType> {
            prepareSystemBiometricUi()
            val types = getAllAvailableTypes()
            types.forEach {
                selectedRoute(it)
                preparedLegacyModule(it)
            }
            if (enroll) {
                types.forEach { hasSystemEnrollmentHardware(it) }
                types.forEach { getEnrollmentState(it) }
                getEffectiveAvailableTypes()
            }
            return types
        }

        internal fun prepareSystemBiometricUi() {
            systemBiometricUiCache.getOrPut(Unit) {
                val provider = CheckBiometricUI.provider(getContext())
                SystemBiometricUiStatus(
                    provider.availabilityWithoutPromptLayout,
                    DevicesWithKnownBugs.isMissingBiometricUiWithWorkarounds(provider)
                )
            }
            if (biometricAuthRequest.provider != BiometricProviderType.SOFTWARE &&
                (biometricAuthRequest.type == BiometricType.BIOMETRIC_ANY ||
                    biometricAuthRequest.type == BiometricType.BIOMETRIC_FINGERPRINT)
            ) {
                frameworkFingerprintUiCache.getOrPut(Unit) {
                    FrameworkFingerprintUiEvidence(
                        FrameworkFingerprintUiProfile.readVerifiedOwners(),
                        DevicesWithKnownBugs.fingerprintSensor
                    )
                }
            }
        }

        internal fun isSystemBiometricUiMissing(): Boolean =
            systemBiometricUiCache.peek(Unit)?.isMissing(forSilentAuth = false) == true

        internal fun frameworkFingerprintWindowMode(): FrameworkFingerprintUiProfile.HostMode =
            resolveFrameworkFingerprintWindowMode(getActivity(), inBubbleTask, declaredFrameworkFingerprintWindowMode)

        internal val preparedFingerprintSensor: FingerprintSensorEvidence?
            get() = frameworkFingerprintUiCache.peek(Unit)?.sensor

        internal fun systemPromptUiOwner(): AuthenticationUiOwner =
            resolveAuthenticationUiOwner(AuthenticationUiBackend.SYSTEM_PROMPT, isSystemBiometricUiMissing()).owner

        internal fun legacyFingerprintUi(
            module: BiometricModule,
            mode: FrameworkFingerprintUiProfile.HostMode = frameworkFingerprintWindowMode(),
            forSilentAuth: Boolean = false
        ): LegacyFingerprintUi = resolveLegacyFingerprintUi(
            module,
            systemBiometricUiCache.peek(Unit)?.isMissing(forSilentAuth) == true,
            frameworkFingerprintUiOwner,
            frameworkFingerprintUiCache.peek(Unit)?.owners?.ownerFor(mode) ?: AuthenticationUiOwner.UNKNOWN,
            readSensor = { preparedFingerprintSensor }
        ).also { ui ->
            BiometricLoggerImpl.d("Biometric UI: backend=${module.tag()}, sensorPlacement=${ui.sensor?.placement}, " +
                "sensorEvidence=${ui.sensor?.source}, owner=${ui.owner}, evidence=${ui.decision.evidence}, windowMode=$mode")
        }

        internal var authenticationStageTypes: Set<BiometricType>? = null
        private var configuredTrustPolicy = BiometricTrustPolicy()
        private var activeTrustPolicy: BiometricTrustPolicy? = null
        private var trustPolicyFlowId = -1L
        private var setupFlow = false
        private var admittedAuthenticationTypes: Set<BiometricType>? = null

        /** Changes apply to the next operation; an active flow keeps its original policy. */
        fun setBiometricTrustPolicy(policy: BiometricTrustPolicy): Builder {
            configuredTrustPolicy = policy
            if (activeTrustPolicy == null) selectedRouteCache.invalidate()
            return this
        }

        fun getBiometricTrustPolicy(): BiometricTrustPolicy = activeTrustPolicy ?: configuredTrustPolicy

        internal fun canCaptureVoiceFromMicrophone(): Boolean =
            !isSilentAuthEnabled() && !VoicePcmInput.hasInput(extras)

        private fun SoftwareBiometricModule.routeTrust() = runtime?.captureTrust(
            microphone = manager?.biometricType == BiometricType.BIOMETRIC_VOICE && canCaptureVoiceFromMicrophone()
        )

        private fun permitsAuthentication(route: SelectedBiometricRoute): Boolean = runCatching {
            if (systemPolicy.systemOnly && !route.usesBiometricPromptHardware) return@runCatching false
            val capture = (route.module as? SoftwareBiometricModule)?.routeTrust()
            getBiometricTrustPolicy().permitsSelectedAuthenticationRoute(
                biometricAuthRequest, route, capture?.profile, capture?.trusted == true
            )
        }.getOrDefault(false)

        internal fun getEligibleAuthenticationTypes(): Set<BiometricType> {
            val types = getEffectiveAvailableTypes().filterTo(LinkedHashSet()) { type ->
                if (type == BiometricType.BIOMETRIC_ANY && isSilentAuthEnabled()) return@filterTo false
                val route = selectedRoute(type) ?: return@filterTo false
                permitsAuthentication(route)
            }
            return preferExternalFingerprintForAnyAuthentication(
                types, biometricAuthRequest.confirmation, authenticationStageTypes, ::selectedRoute
            )
        }

        internal fun freezeAuthenticationRequirements() {
            if (!enroll && admittedAuthenticationTypes == null) {
                admittedAuthenticationTypes = getEligibleAuthenticationTypes().toSet()
            }
        }

        internal fun getRequiredAuthenticationTypes(): Set<BiometricType> =
            admittedAuthenticationTypes ?: getEligibleAuthenticationTypes()

        internal fun getAuthenticationCompletionTypes(): Set<BiometricType> {
            if (isBehaviorFirstStage()) return setOf(BiometricType.BIOMETRIC_BEHAVIOR)
            return resolveAuthenticationTrustScope(biometricAuthRequest.confirmation, admittedAuthenticationTypes,
                getEligibleAuthenticationTypes(), authenticationStageTypes)
        }

        internal fun missingAuthenticationTrustResults(): Set<AuthenticationResult> {
            if (enroll || biometricAuthRequest.confirmation != BiometricConfirmation.ALL) return emptySet()
            return (getAuthenticationCompletionTypes() - getAuthenticationExecutionTypes()).mapTo(LinkedHashSet()) {
                AuthenticationResult(it, reason = AuthenticationFailureReason.INSUFFICIENT_TRUST,
                    description = getContext().getString(R.string.biometriccompat_authentication_trust_required))
            }
        }

        internal fun getAuthenticationExecutionTypes(): Set<BiometricType> {
            val available = getEffectiveAvailableTypes()
            if (enroll) return available
            val eligible = getEligibleAuthenticationTypes()
            val executable = available.filterTo(LinkedHashSet()) { type ->
                type in eligible || (type == BiometricType.BIOMETRIC_BEHAVIOR && selectedRoute(type) != null)
            }
            return authenticationStageTypes?.let { executable.intersect(it) } ?: executable
        }

        internal fun isBehaviorFirstStage(): Boolean = !enroll &&
            authenticationStageTypes == setOf(BiometricType.BIOMETRIC_BEHAVIOR)

        internal fun getEnrollScopeTypes(): Set<BiometricType> {
            return getAllAvailableTypes()
        }

        internal fun getCurrentEnrollCompletionTypes(): Set<BiometricType> {
            if (!enroll) {
                return getAllAvailableTypes()
            }
            val effectiveTypes = getEffectiveAvailableTypes()
            return getEnrollScopeTypes().filterTo(LinkedHashSet()) { type ->
                if (confirmedEnrollTypes.contains(type)) {
                    return@filterTo true
                }
                val state = getEnrollmentState(type)
                state.hardwareDetected && !state.lockedOut && !state.permanentlyLocked &&
                        (state.enrolled || effectiveTypes.contains(type))
            }
        }

        internal fun getPendingEnrollTypes(): Set<BiometricType> {
            return if (!enroll) {
                getAllAvailableTypes()
            } else {
                val effectiveTypes = getEffectiveAvailableTypes()
                val softwareTypes = effectiveTypes.filterTo(LinkedHashSet()) {
                    selectedRoute(it)?.provider == BiometricProviderType.SOFTWARE
                }
                if (softwareTypes.isNotEmpty()) return softwareTypes
                if (effectiveTypes.isNotEmpty()) {
                    effectiveTypes
                } else {
                    getCurrentEnrollCompletionTypes().filterTo(LinkedHashSet()) { type ->
                        !confirmedEnrollTypes.contains(type)
                    }
                }
            }
        }

        internal fun hasSoftwareEnrollTargets(): Boolean = enroll &&
                getPendingEnrollTypes().any { selectedRoute(it)?.provider == BiometricProviderType.SOFTWARE }

        internal fun requiresEnrollmentCredential(): Boolean = getPendingEnrollTypes().any { type ->
            val module = selectedRoute(type)?.module as? SoftwareBiometricModule
            module?.manager?.requiresDeviceCredentialForEnrollment() == true
        }

        internal fun getPreSatisfiedEnrollResults(): Set<AuthenticationResult> {
            if (!enroll) {
                return emptySet()
            }
            return resolvePreSatisfiedEnrollResults(
                scopeTypes = getCurrentEnrollCompletionTypes(),
                pendingTypes = getPendingEnrollTypes()
            ) { type ->
                getEnrollmentState(type).enrolled
            }
        }

        internal fun resetEnrollSessionState() {
            softwareEnrollments.finish(succeeded = false)
            softwareEnrollments = newEnrollmentSession()
            confirmedEnrollTypes.clear()
            rollbackEligibleEnrollTypes.clear()
        }

        internal fun markEnrollConfirmedResults(results: Collection<AuthenticationResult>) {
            results.forEach { result ->
                val type = result.type ?: return@forEach
                if (!getEnrollScopeTypes().contains(type)) {
                    return@forEach
                }
                confirmedEnrollTypes.add(type)
                val route = selectedRoute(type)
                if (route?.provider == BiometricProviderType.SOFTWARE) {
                    rollbackEligibleEnrollTypes.add(type)
                }
            }
        }

        internal fun markEnrollConfirmedTypes(types: Collection<BiometricType>) {
            types.forEach { type ->
                if (getEnrollScopeTypes().contains(type)) {
                    confirmedEnrollTypes.add(type)
                }
            }
        }

        internal fun getConfirmedEnrollTypes(): Set<BiometricType> {
            return synchronized(confirmedEnrollTypes) { LinkedHashSet(confirmedEnrollTypes) }
        }

        internal fun getRollbackEligibleEnrollTypes(): Set<BiometricType> {
            return LinkedHashSet(rollbackEligibleEnrollTypes)
        }

        internal fun trackSoftwareEnrollment(type: BiometricType) {
            if (!enroll) return
            val module = selectedRoute(type)?.module as? SoftwareBiometricModule ?: return
            softwareEnrollments.track(module)
        }

        internal fun detachEnrollmentSession(): EnrollmentRollbackSession<SoftwareBiometricModule> =
            softwareEnrollments.also { softwareEnrollments = newEnrollmentSession() }

        internal fun getEnrolledHardwareScopeTypes(): Set<BiometricType> {
            return getEnrollScopeTypes().filterTo(LinkedHashSet()) { type ->
                BiometricManagerCompat.getAuthSnapshot(
                    BiometricAuthRequest.default()
                        .withType(type)
                        .withProvider(BiometricProviderType.HARDWARE)
                ).state.enrolled
            }
        }

        internal fun areSelectedTypesLockedOut(ignoreCameraCheck: Boolean = true): Boolean {
            val types = getEffectiveAvailableTypes()
            return types.isNotEmpty() && types.all { isSelectedTypeLockedOut(it, ignoreCameraCheck) }
        }

        internal fun getSelectedTypePermissions(type: BiometricType): List<String> {
            return selectedRoute(type)?.requiredPermissions(extras).orEmpty()
        }

        internal fun isSelectedTypeAvailable(type: BiometricType, ignoreCameraCheck: Boolean): Boolean {
            val snapshot = selectedTypeSnapshot(type, ignoreCameraCheck)
            return snapshot.available &&
                    !snapshot.state.lockedOut &&
                    !snapshot.state.permanentlyLocked
        }

        internal fun getDisabledModuleTags(): Set<Int> {
            val excluded = synchronized(disabledModuleTags) { HashSet(disabledModuleTags) }
            if (enroll) return excluded
            val policy = getBiometricTrustPolicy()
            for (type in requestedTypes()) {
                for (module in LegacyBiometric.getAvailableBiometricModules(type, biometricAuthRequest.provider)) {
                    val software = module as? SoftwareBiometricModule ?: continue
                    val allowed = runCatching {
                        val capture = software.routeTrust()
                        capture != null && policy.permitsExecution(type, false,
                            capture.profile, capture.trusted,
                            supplemental = type == BiometricType.BIOMETRIC_BEHAVIOR)
                    }.getOrDefault(false)
                    if (!allowed) excluded.add(module.tag())
                }
            }
            return excluded
        }

        internal fun beginAuthFlow(authFlowId: Long, onHostDestroyed: () -> Unit) {
            deferredRoutes = DeferredRoutes()
            authHost = resolveActivity()
            authHostDestroyed = false
            val host = authHost
            preparedCredentialStatus = null
            preparedAvailableTypes = emptySet()
            admittedAuthenticationTypes = null
            activeTrustPolicy = configuredTrustPolicy
            activeSystemPolicy = configuredSystemPolicy
            activeBehaviorSelection = behaviorSelected()
            activeCryptoRequest = configuredCryptoRequest
            trustPolicyFlowId = authFlowId
            setupFlow = enroll
            enrollmentCredentialProof = null
            activeFallbackOptions = fallbackOptions.takeUnless { setupFlow }
            flowCredentialOverride = null
            automaticCryptoVerification = false
            if (host != null) {
                val observer = object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) {
                        if (trustPolicyFlowId == authFlowId) {
                            authHostDestroyed = true
                            onHostDestroyed()
                        }
                    }
                }
                authHostObserver = observer
                ExecutorHelper.post {
                    if (trustPolicyFlowId != authFlowId || authHostObserver !== observer) return@post
                    if (host.isDestroyed || host.isFinishing) onHostDestroyed()
                    else host.lifecycle.addObserver(observer)
                }
            }
            observeWindowColors()
            authenticationStageTypes = null
            deferSoftwarePreparation = false
            waitingForAuthWithoutPromptFragment = false
            disabledModuleTags.clear()
            disabledBiometricTypes.clear()
            selectedRouteCache.beginFlow(authFlowId)
            availableTypeCache.beginFlow(authFlowId)
            systemBiometricUiCache.beginFlow(authFlowId)
            frameworkFingerprintUiCache.beginFlow(authFlowId)
            filteredTypeCache.beginFlow(authFlowId)
            legacyModuleCache.beginFlow(authFlowId)
            effectiveEnrollTypesCache.beginFlow(authFlowId)
            enrollmentStateCache.beginFlow(authFlowId)
            systemEnrollmentHardwareCache.beginFlow(authFlowId)
        }

        internal fun endAuthFlow(authFlowId: Long) {
            if (trustPolicyFlowId == authFlowId) {
                val host = authHost
                val hostObserver = authHostObserver
                authHost = null
                authHostObserver = null
                if (host != null && hostObserver != null) {
                    ExecutorHelper.post { host.lifecycle.removeObserver(hostObserver) }
                }
                release()
                flowCredentialOverride = null
                automaticCryptoVerification = false
                preparedCredentialStatus = null
                authFlowActive = { false }
                enrollmentCredentialProof = null
                activeFallbackOptions = null
                onCompatFallbackSelected = null
                deferredRoutes = DeferredRoutes()
                preparedAvailableTypes = emptySet()
                admittedAuthenticationTypes = null
                activeTrustPolicy = null
                activeSystemPolicy = null
                activeBehaviorSelection = null
                activeCryptoRequest = null
                setupFlow = false
                trustPolicyFlowId = -1L
            }
            authenticationStageTypes = null
            selectedRouteCache.endFlow(authFlowId)
            availableTypeCache.endFlow(authFlowId)
            systemBiometricUiCache.endFlow(authFlowId)
            frameworkFingerprintUiCache.endFlow(authFlowId)
            filteredTypeCache.endFlow(authFlowId)
            legacyModuleCache.endFlow(authFlowId)
            effectiveEnrollTypesCache.endFlow(authFlowId)
            enrollmentStateCache.endFlow(authFlowId)
            systemEnrollmentHardwareCache.endFlow(authFlowId)
        }

        internal fun invalidateAvailableTypes() {
            availableTypeCache.invalidate()
            isTruncateChecked = null
            invalidateSelectedRoutes()
        }

        internal fun invalidateSelectedRoutes() {
            selectedRouteCache.invalidate()
            filteredTypeCache.invalidate()
            legacyModuleCache.invalidate()
            effectiveEnrollTypesCache.invalidate()
            enrollmentStateCache.invalidate()
            systemEnrollmentHardwareCache.invalidate()
            IconStateHelper.refreshAvailability()
        }

        internal fun disableBiometricModule(module: BiometricModule) {
            disabledModuleTags.add(module.tag())
            invalidateSelectedRoutes()
            BiometricLoggerImpl.d("BiometricPromptCompat.Builder disabled module=${module.javaClass.simpleName}")
        }

        internal fun disableBiometricType(type: BiometricType) {
            disabledBiometricTypes.add(type)
            invalidateSelectedRoutes()
            BiometricLoggerImpl.d("BiometricPromptCompat.Builder disabled biometric type=$type")
        }

        private data class PermissionRetryRoute(
            val selected: SelectedBiometricRoute? = null,
            val legacy: BiometricModule? = null,
            val available: Boolean = false,
            val enrollmentState: BiometricAuthState = BiometricAuthState(false, false, false, false),
            val eligibleForEnrollment: Boolean = false,
            val systemPrompt: SelectedBiometricRoute? = null
        )

        internal fun recordPermissionFailure(type: BiometricType, moduleTag: Int) {
            disabledModuleTags.add(moduleTag)
            if (selectedRouteCache.peek(type)?.module?.tag() == moduleTag) {
                publishPermissionRoute(type, PermissionRetryRoute())
            } else {
                // API28 can have a platform route and a legacy provider of the same type.
                legacyModuleCache.updatePrepared(type) { it?.takeUnless { module -> module.tag() == moduleTag } }
                IconStateHelper.refreshAvailability()
            }
        }

        internal fun preparePermissionRetry(
            type: BiometricType,
            moduleTag: Int,
            ownsAttempt: () -> Boolean,
            onPrepared: (useSystemPrompt: Boolean) -> Unit
        ) {
            val flowId = trustPolicyFlowId
            val settled = AtomicBoolean(false)
            val isActive = { authFlowActive() && trustPolicyFlowId == flowId && ownsAttempt() }
            fun publish(route: PermissionRetryRoute) {
                if (!isActive() || !settled.compareAndSet(false, true)) return
                disabledModuleTags.add(moduleTag)
                publishPermissionRoute(type, route)
                onPrepared(route.systemPrompt != null)
            }
            val timeout = Runnable { publish(PermissionRetryRoute()) }
            ExecutorHelper.postDelayed(timeout, TimeUnit.SECONDS.toMillis(5))
            readOwnedAuthStatus(ExecutorHelper::startOnBackground, ExecutorHelper::post,
                { !settled.get() && isActive() }, {
                    val excluded = getDisabledModuleTags() + moduleTag
                    val sensors = BiometricSensorAccess()
                    val selected = readSelectedRoute(type, excluded)?.takeIf { sensors.blockedPermission(it, extras) == null }
                    val legacy = readLegacyModuleForRoute(type, selected, excluded)
                    val available = legacy != null || selected?.usesBiometricPromptHardware == true ||
                        hasBiometricPromptHardwareType(type)
                    val enrollmentState = if (enroll && available) {
                        val request = biometricAuthRequest.withType(type)
                        val routed = selected?.let { request.withApi(it.api).withProvider(it.provider) } ?: request
                        BiometricManagerCompat.getAuthSnapshot(routed).state
                    } else BiometricAuthState(false, false, false, false)
                    PermissionRetryRoute(selected, legacy, available, enrollmentState,
                        enroll && enrollmentState.readyForEnroll && (selected?.hasAboveSystemSoftwarePriority == true ||
                            shouldKeepSystemEnrollType(selected) || !hasSystemEnrollmentHardware(type)),
                        systemPrompt = readPermissionRetrySystemRoute(type, legacy != null))
                }
            ) { ready ->
                ExecutorHelper.removeCallbacks(timeout)
                publish(ready.getOrElse { PermissionRetryRoute() })
            }
        }

        private fun readPermissionRetrySystemRoute(
            deniedType: BiometricType,
            hasLegacyReplacement: Boolean
        ): SelectedBiometricRoute? {
            // A typed fingerprint snapshot depends on the legacy backend. Query the prompt
            // directly and keep its result untyped when that backend cannot start.
            val useSystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                biometricAuthRequest.canRetryWithUntypedSystemPrompt(deniedType, enroll,
                    isSilentAuthEnabled(), hasLegacyReplacement) {
                    val authenticators = if (getCryptographyPurpose() == null) {
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                    } else BiometricManager.Authenticators.BIOMETRIC_STRONG
                    runCatching { BiometricManager.from(getContext()).canAuthenticate(authenticators) }
                        .getOrNull() == BiometricManager.BIOMETRIC_SUCCESS
                }
            return if (useSystem) createBiometricPromptRoute(BiometricType.BIOMETRIC_ANY) else null
        }

        private fun publishPermissionRoute(type: BiometricType, route: PermissionRetryRoute) {
            // Replace only the failed type. Other callbacks keep using their warmed route entries.
            selectedRouteCache.setPrepared(type, route.selected)
            legacyModuleCache.setPrepared(type, route.legacy)
            if (!route.available) {
                filteredTypeCache.updatePrepared(true) { it - type }
                filteredTypeCache.updatePrepared(false) { it - type }
            }
            route.systemPrompt?.let { prompt ->
                selectedRouteCache.setPrepared(prompt.type, prompt)
                filteredTypeCache.setPrepared(true, readEnabledTypes(primary = true) + prompt.type)
                authenticationStageTypes = authenticationStageTypes?.plus(prompt.type)
            }
            if (enroll) {
                enrollmentStateCache.setPrepared(type, route.enrollmentState)
                effectiveEnrollTypesCache.updatePrepared(Unit) {
                    if (route.eligibleForEnrollment) it + type else it - type
                }
            }
            IconStateHelper.refreshAvailability()
        }

        private fun getEnabledTypes(primary: Boolean): Set<BiometricType> =
            readEnabledTypes(primary) - deferredRoutes.excluded

        private fun readEnabledTypes(primary: Boolean): Set<BiometricType> = filteredTypeCache.getOrPut(primary) {
            val types = if (primary) primaryAvailableTypes else secondaryAvailableTypes
            val enabledTypes = types.filterNotTo(HashSet()) { disabledBiometricTypes.contains(it) }
            // Availability describes hardware/providers, not authorization policy.
            val disabled = synchronized(disabledModuleTags) { HashSet(disabledModuleTags) }
            if (disabled.isEmpty()) {
                return@getOrPut enabledTypes
            }
            enabledTypes.filterTo(HashSet()) { type ->
                LegacyBiometric.getSelectedBiometricModule(
                    type,
                    biometricAuthRequest.provider,
                    enroll,
                    disabled
                ) != null || hasBiometricPromptHardwareType(type)
            }
        }

        private fun hasBiometricPromptHardwareType(type: BiometricType): Boolean {
            if (biometricAuthRequest.provider == BiometricProviderType.SOFTWARE ||
                Build.VERSION.SDK_INT < Build.VERSION_CODES.P
            ) {
                return false
            }
            val request = biometricAuthRequest
                .withApi(BiometricApi.BIOMETRIC_API)
                .withType(type)
                .withProvider(BiometricProviderType.HARDWARE)
            val snapshot = BiometricManagerCompat.getAuthSnapshot(request)
            return if (enroll) {
                snapshot.readyForEnroll
            } else {
                snapshot.available
            }
        }

        private fun isSelectedTypeLockedOut(
            type: BiometricType,
            ignoreCameraCheck: Boolean
        ): Boolean {
            return selectedTypeSnapshot(type, ignoreCameraCheck).state.lockedOut
        }

        private fun selectedTypeSnapshot(
            type: BiometricType,
            ignoreCameraCheck: Boolean
        ): BiometricAuthSnapshot {
            return BiometricManagerCompat.getAuthSnapshot(routeAwareRequest(type), ignoreCameraCheck)
        }

        private fun routeAwareRequest(type: BiometricType): BiometricAuthRequest {
            val route = selectedRoute(type) ?: return biometricAuthRequest.withType(type)
            return biometricAuthRequest.withType(type)
                .withApi(route.api)
                .withProvider(route.provider)
        }

        internal fun selectedRoute(type: BiometricType): SelectedBiometricRoute? {
            val deferred = deferredRoutes
            if (type in deferred.excluded) return null
            if (type in deferred.admitted) return admittedDeferredRoute(type)
            return selectedRouteCache.getOrPut(type) {
                readSelectedRoute(type, getDisabledModuleTags())
            }
        }

        private fun preparedRoute(type: BiometricType): SelectedBiometricRoute? {
            val deferred = deferredRoutes
            if (type in deferred.excluded) return null
            return if (type in deferred.admitted) admittedDeferredRoute(type) else selectedRouteCache.peek(type)
        }

        internal fun preparedSoftwareModule(type: BiometricType): SoftwareBiometricModule? =
            preparedRoute(type)?.module as? SoftwareBiometricModule

        // Use the module captured for this request, even if the registry has since changed.
        internal fun confirmedLegacyModule(type: BiometricType): AbstractBiometricModule? =
            (preparedRoute(type)?.module ?: legacyModuleCache.peek(type)) as? AbstractBiometricModule

        internal fun preparedRoutesRequireCameraPermission(): Boolean =
            BiometricType.entries.any { Manifest.permission.CAMERA in preparedRoute(it)?.permissions.orEmpty() }

        internal fun preferredPreparedLegacyModule(types: Collection<BiometricType>): Pair<BiometricType, BiometricModule>? =
            types.mapNotNull { type -> preparedLegacyModule(type)?.let { type to it } }
                .minWithOrNull(compareByDescending<Pair<BiometricType, BiometricModule>> { it.second.priority }
                    .thenBy { it.first.ordinal })

        internal fun preparedLegacyModule(type: BiometricType): BiometricModule? {
            val deferred = deferredRoutes
            if (type in deferred.excluded) return null
            if (type in deferred.admitted) return admittedDeferredRoute(type)?.module
            return legacyModuleCache.getOrPut(type) {
                readLegacyModuleForRoute(type, selectedRoute(type), getDisabledModuleTags())
            }
        }

        internal fun preparedLegacyModules(types: Collection<BiometricType?>): Map<BiometricType, BiometricModule> =
            types.filterNotNull().mapNotNull { type -> preparedLegacyModule(type)?.let { type to it } }.toMap()

        private fun readLegacyModuleForRoute(
            type: BiometricType,
            route: SelectedBiometricRoute?,
            excluded: Set<Int>
        ): BiometricModule? =
            if (route?.usesBiometricPromptHardware == true) {
                LegacyBiometric.getSelectedBiometricModule(type, biometricAuthRequest.provider, enroll, excluded)
                    ?.takeUnless { BiometricSensorAccess().blocks(it, extras) }
            } else route?.module

        private fun admittedDeferredRoute(type: BiometricType): SelectedBiometricRoute? =
            deferredRoutes.admitted[type]?.takeUnless {
                type in disabledBiometricTypes || it.module?.tag() in disabledModuleTags
            }

        internal fun publishDeferredRoutes(
            admitted: Map<BiometricType, SelectedBiometricRoute>,
            excluded: Set<BiometricType>
        ) {
            deferredRoutes = DeferredRoutes(admitted, excluded)
            IconStateHelper.refreshAvailability()
        }

        internal fun readDeferredSoftwareRoutes(
            nativeTypes: Set<BiometricType>,
            skippedModuleTags: Set<Int>
        ): Map<BiometricType, SelectedBiometricRoute> {
            val excluded = getDisabledModuleTags() + skippedModuleTags
            val stageTypes = authenticationStageTypes
            return requestedTypes().filter {
                it !in nativeTypes && it !in disabledBiometricTypes && (stageTypes == null || it in stageTypes)
            }.mapNotNull { type ->
                val route = readSelectedRoute(type, excluded)
                if (route?.provider == BiometricProviderType.SOFTWARE &&
                    (type == BiometricType.BIOMETRIC_BEHAVIOR || permitsAuthentication(route))
                ) type to route else null
            }.toMap()
        }

        private fun readSelectedRoute(
            type: BiometricType,
            excluded: Set<Int>
        ): SelectedBiometricRoute? {
            val request = biometricAuthRequest
            if (systemPolicy.systemOnly || request.api == BiometricApi.BIOMETRIC_API) return biometricPromptRoute(type)
            val biometricPromptRoute = if (request.api == BiometricApi.AUTO) biometricPromptRoute(type) else null
            val legacyHardwareRoute = legacyHardwareRoute(type, excluded)
            val fallbackRoute = if (request.provider == BiometricProviderType.HARDWARE) legacyHardwareRoute
                else fallbackRoute(type, excluded)
            return pickSelectedBiometricRoute(
                requestApi = biometricAuthRequest.api,
                preferSystemFaceHardware = shouldPreferSystemHardwareFace(type),
                preferHighPrioritySoftware = fallbackRoute?.hasAboveSystemSoftwarePriority == true,
                biometricPromptRoute = biometricPromptRoute,
                legacyHardwareRoute = legacyHardwareRoute,
                fallbackRoute = fallbackRoute,
                requestType = biometricAuthRequest.type,
                confirmation = if (enroll) BiometricConfirmation.ANY else biometricAuthRequest.confirmation
            )
        }

        private fun biometricPromptRoute(type: BiometricType): SelectedBiometricRoute? =
            if (hasBiometricPromptHardwareType(type)) createBiometricPromptRoute(type) else null

        private fun createBiometricPromptRoute(type: BiometricType): SelectedBiometricRoute {
            val request = biometricAuthRequest
                .withApi(BiometricApi.BIOMETRIC_API)
                .withType(type)
                .withProvider(BiometricProviderType.HARDWARE)
            return SelectedBiometricRoute(
                type = type,
                provider = BiometricProviderType.HARDWARE,
                usesBiometricPromptHardware = true,
                permissions = BiometricManagerCompat.getUsedPermissions(listOf(type), request, enroll),
                api = BiometricApi.BIOMETRIC_API
            )
        }

        private fun legacyHardwareRoute(type: BiometricType, excluded: Set<Int>): SelectedBiometricRoute? {
            if (biometricAuthRequest.api == BiometricApi.BIOMETRIC_API ||
                biometricAuthRequest.provider == BiometricProviderType.SOFTWARE
            ) {
                return null
            }
            val module = LegacyBiometric.getSelectedBiometricModule(
                type,
                BiometricProviderType.HARDWARE,
                enroll,
                excluded
            ) ?: return null
            if (!isLegacyModuleRouteAvailable(module)) {
                return null
            }
            return SelectedBiometricRoute(
                type = type,
                provider = BiometricProviderType.HARDWARE,
                usesBiometricPromptHardware = false,
                permissions = BiometricManagerCompat.getUsedPermissions(module),
                api = BiometricApi.LEGACY_API,
                module = module
            )
        }

        private fun fallbackRoute(type: BiometricType, excluded: Set<Int>): SelectedBiometricRoute? {
            val module = LegacyBiometric.getSelectedBiometricModule(
                type,
                biometricAuthRequest.provider,
                enroll,
                excluded
            ) ?: return null
            if (!isLegacyModuleRouteAvailable(module)) {
                return null
            }
            val provider = if (module is SoftwareBiometricModule) {
                BiometricProviderType.SOFTWARE
            } else {
                BiometricProviderType.HARDWARE
            }
            return SelectedBiometricRoute(
                type = type,
                provider = provider,
                usesBiometricPromptHardware = false,
                permissions = BiometricManagerCompat.getUsedPermissions(module),
                api = BiometricApi.LEGACY_API,
                module = module
            )
        }

        private fun isLegacyModuleRouteAvailable(module: BiometricModule): Boolean {
            val state = module.getModuleState()
            return if (enroll) {
                state.hardwarePresent && !state.lockedOut && !state.permanentlyLocked
            } else {
                state.hardwarePresent &&
                        state.enrolled &&
                        !state.lockedOut &&
                        !state.permanentlyLocked
            }
        }

        private fun shouldRouteLegacyBeforeSystemHardware(type: BiometricType): Boolean =
            biometricAuthRequest.provider != BiometricProviderType.HARDWARE &&
                    biometricAuthRequest.api != BiometricApi.BIOMETRIC_API &&
                    selectedRoute(type)?.hasAboveSystemSoftwarePriority == true

        private fun shouldPreferSystemHardwareFace(type: BiometricType): Boolean =
            type == BiometricType.BIOMETRIC_FACE &&
                    LegacyBiometric.platformFaceSupport() == PlatformFaceSupport.SUPPORTED

        private fun verifyActivity(activity: FragmentActivity): Boolean =
            !activity.isDestroyed && !activity.isFinishing && !activity.supportFragmentManager.isStateSaved

        private fun resolveActivity(): FragmentActivity? =
            selectBiometricAuthHost(activity, { AndroidContext.activity as? FragmentActivity }, ::verifyActivity)

        fun getActivity(): FragmentActivity? {
            if (trustPolicyFlowId != -1L) return authHost?.takeIf { !authHostDestroyed && verifyActivity(it) }
            return resolveActivity()
        }

        fun getContext(): Context {
            return AndroidContext.appContext
        }

        fun getCryptographyPurpose(): BiometricCryptographyPurpose? {
            return cryptoRequest.purpose?.let { it.copy(initVector = it.initVector?.copyOf()) }
        }

        internal fun getAppFlowDecryption(): AppFlowDecryption? = cryptoRequest.appFlowDecryption

        fun isCryptoFallbackAllowed(): Boolean {
            return cryptoRequest.fallbackAllowed
        }

        fun getBiometricAuthRequest(): BiometricAuthRequest {
            return biometricAuthRequest
        }

        fun getMultiWindowSupport(): MultiWindowSupport {
            return getActivity()?.let { MultiWindowSupport.get(it, inBubbleTask) } ?: multiWindowSupport
        }

        /** Presentation hint for child Activities in an app-managed Bubble task. */
        fun setInBubbleTask(value: Boolean): Builder {
            inBubbleTask = value
            return this
        }

        private var configuredSystemPolicy = SystemPromptPolicy()
        private var activeSystemPolicy: SystemPromptPolicy? = null
        internal val systemPolicy get() = activeSystemPolicy ?: configuredSystemPolicy

        /** Explicit classes exclude software, legacy, silent, setup and device credential routes.
         * Class 3 requires Android 11+, Class 2 Android 9+. Defaults to COMPAT. */
        fun setMinStrength(strength: BiometricStrength): Builder = apply {
            configuredSystemPolicy = configuredSystemPolicy.copy(strength = strength)
            if (activeSystemPolicy == null) selectedRouteCache.invalidate()
        }

        /** Privileged clients only. Requires active Identity Check and Class 3. */
        fun setIdentityCheckEnabled(enabled: Boolean): Builder = apply {
            configuredSystemPolicy = configuredSystemPolicy.copy(identityCheck = enabled)
            if (activeSystemPolicy == null) selectedRouteCache.invalidate()
        }

        /** Ask the system for explicit confirmation after passive recognition. */
        fun setConfirmationRequired(required: Boolean): Builder = apply {
            configuredSystemPolicy = configuredSystemPolicy.copy(confirmationRequired = required)
        }

        fun setCryptographyPurpose(
            biometricCryptographyPurpose: BiometricCryptographyPurpose
        ): Builder {
            configuredCryptoRequest = configuredCryptoRequest.copy(
                purpose = biometricCryptographyPurpose.copy(initVector = biometricCryptographyPurpose.initVector?.copyOf()),
                appFlowDecryption = null
            )
            return this
        }

        /**
         * Selects an app-flow record for decryption. Requires [setCryptoFallbackAllowed].
         * Historical records encrypted with a protected key can use this with their original IV.
         * For an older name-derived record, supply a digest from independently trusted metadata:
         * SHA-256(IV || SHA-256(AAD) || ciphertext including its GCM tag).
         */
        @JvmOverloads
        fun setAppFlowDecryption(iv: ByteArray, trustedLegacyRecordSha256: ByteArray? = null): Builder {
            configuredCryptoRequest = configuredCryptoRequest.copy(
                purpose = BiometricCryptographyPurpose(BiometricCryptographyPurpose.DECRYPT, iv.copyOf()),
                appFlowDecryption = AppFlowDecryption(trustedLegacyRecordSha256)
            )
            return this
        }

        /**
         * Allows compatibility crypto for biometric providers that cannot bind authentication to
         * Android Keystore auth-per-use keys. Results from this path are marked as
         * [CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND] and are not treated as hardware-backed
         * by [dev.skomlach.biometric.compat.crypto.CryptographyManager].
         */
        fun setCryptoFallbackAllowed(enabled: Boolean): Builder {
            configuredCryptoRequest = configuredCryptoRequest.copy(fallbackAllowed = enabled)
            return this
        }

        fun setForceDeviceCredentials(enabled: Boolean): Builder {
            if (this.isDeviceCredentialFallbackAllowed) {
                forcedCredentialOverride = enabled
            }
            return this
        }

        fun setDeviceCredentialFallbackAllowed(enabled: Boolean): Builder {
            this.isDeviceCredentialFallbackAllowed = enabled
            forcedCredentialOverride = null
            return this
        }

        fun setEnabledBackgroundBiometricIcons(enabled: Boolean): Builder {
            this.backgroundBiometricIconsEnabled = enabled
            return this
        }

        fun setEnabledNotification(enabled: Boolean): Builder {
            this.notificationEnabled = enabled
            return this
        }

        fun setTitle(dialogTitle: CharSequence?): Builder {
            this.dialogTitle = dialogTitle
            return this
        }

        fun setTitle(@StringRes dialogTitleRes: Int): Builder {
            dialogTitle = (getActivity() ?: getContext()).getString(dialogTitleRes)
            return this
        }

        fun setSubtitle(dialogSubtitle: CharSequence?): Builder {
            this.dialogSubtitle = dialogSubtitle
            return this
        }

        fun setSubtitle(@StringRes dialogSubtitleRes: Int): Builder {
            dialogSubtitle = (getActivity() ?: getContext()).getString(dialogSubtitleRes)
            return this
        }

        fun setDescription(dialogDescription: CharSequence?): Builder {
            this.dialogDescription = dialogDescription
            return this
        }

        fun setDescription(@StringRes dialogDescriptionRes: Int): Builder {
            dialogDescription = (getActivity() ?: getContext()).getString(dialogDescriptionRes)
            return this
        }

        fun setExtras(extras: Bundle?): Builder {
            this.extras = extras?.let { Bundle(it) }
            return this
        }

        fun getExtras(): Bundle? {
            return extras?.let { Bundle(it) }
        }

        fun setBehaviorTypingView(view: TextView?): Builder {
            behaviorTypingView = WeakReference(view)
            return this
        }

        fun getBehaviorTypingView(): TextView? {
            return behaviorTypingView.get()
        }

        fun setBehaviorSignatureContainer(container: ViewGroup?): Builder {
            behaviorSignatureContainer = WeakReference(container)
            return this
        }

        fun getBehaviorSignatureContainer(): ViewGroup? {
            return behaviorSignatureContainer.get()
        }

        fun setBehaviorAuthMode(mode: BehaviorAuthMode): Builder {
            // An active input binding stays passive until its owner closes it.
            behaviorModeSpecified = true
            behaviorAuthMode = mode
            return this
        }

        fun getBehaviorAuthMode(): BehaviorAuthMode {
            return if (passiveBehaviorOwner != null) BehaviorAuthMode.PASSIVE else behaviorAuthMode
        }

        fun setVoicePhrase(phrase: CharSequence?): Builder {
            val normalizedPhrase = VoicePhrasePolicy.requestLabel(phrase)
            voicePhrase = normalizedPhrase
            val updatedExtras = Bundle(extras ?: Bundle())
            if (normalizedPhrase == null) {
                updatedExtras.remove(EXTRA_VOICE_PHRASE)
            } else {
                updatedExtras.putString(EXTRA_VOICE_PHRASE, normalizedPhrase)
            }
            extras = updatedExtras
            return this
        }

        fun getVoicePhrase(): CharSequence? {
            return voicePhrase
        }

        fun setVoicePcmSample(sampleRateHz: Int, pcmFloat: FloatArray?): Builder {
            return if (pcmFloat == null) clearVoiceSample() else setVoicePcmSamples(sampleRateHz, listOf(pcmFloat))
        }

        fun setVoicePcmSamples(sampleRateHz: Int, vararg pcmSamples: FloatArray): Builder {
            return setVoicePcmSamples(sampleRateHz, pcmSamples.asList())
        }

        /** Reject the entire request if any sample is malformed. Use [clearVoiceSample] to reset. */
        fun setVoicePcmSamples(sampleRateHz: Int, pcmSamples: Collection<FloatArray>): Builder {
            extras = VoicePcmInput.replace(extras, sampleRateHz, pcmSamples)
            return this
        }

        /**
         * @deprecated Precomputed embeddings are rejected by the Voice provider because
         * they bypass trusted PCM capture. Use [setVoicePcmSample], [setVoicePcmSamples],
         * or the provider's automatic capture flow instead.
         */
        @Deprecated(
            message = "Precomputed voice embeddings are not accepted; provide PCM capture instead",
            level = DeprecationLevel.WARNING
        )
        fun setVoiceEmbedding(embedding: FloatArray?): Builder {
            val updatedExtras = VoicePcmInput.clear(extras)
            embedding
                ?.copyOf()
                ?.takeIf { it.isNotEmpty() }
                ?.let { updatedExtras.putFloatArray(EXTRA_VOICE_EMBEDDING, it) }
            extras = updatedExtras
            return this
        }

        fun clearVoiceSample(): Builder {
            extras = VoicePcmInput.clear(extras)
            return this
        }

        fun getNegativeButtonText(): CharSequence? {
            return negativeButtonText
        }

        /**
         * Replaces the options for the library's custom authentication dialog. Android 36.1 and
         * newer show up to four custom options, plus screen lock when the request permits it.
         * Older versions show only the first custom option as a text button. An explicit
         * [setNegativeButtonText] takes precedence. Call with no options to use the platform's
         * default action rules in the custom dialog.
         */
        fun setFallbackOptions(vararg options: BiometricFallbackOption): Builder {
            fallbackOptions = BiometricFallbackOptions(options)
            return this
        }

        @Deprecated("BiometricPromptCompat.setNegativeButtonText may not work properly on some devices!")
        fun setNegativeButtonText(text: CharSequence?): Builder {
            negativeButtonText = text
            return this
        }

        @Deprecated("BiometricPromptCompat.setNegativeButtonText may not work properly on some devices!")
        fun setNegativeButtonText(@StringRes res: Int): Builder {
            negativeButtonText = (getActivity() ?: getContext()).getString(res)
            return this
        }

        fun build(): BiometricPromptCompat {
            return BiometricPromptCompat(this)
        }
    }

}
