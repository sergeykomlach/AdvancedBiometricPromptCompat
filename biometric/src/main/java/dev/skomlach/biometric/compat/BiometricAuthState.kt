/*
 *  Copyright (c) 2026 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

import androidx.annotation.RestrictTo
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModuleState
import dev.skomlach.biometric.compat.crypto.AppFlowCryptoRegistry
import dev.skomlach.biometric.compat.crypto.CryptoAccessType
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// Software providers live in the module registry. Resolve before reading the cache as
// older AUTO snapshots may include system enrollment even for software-only requests.
internal fun BiometricAuthRequest.snapshotRequest(): BiometricAuthRequest? {
    if (provider != BiometricProviderType.SOFTWARE) return this
    return when (api) {
        BiometricApi.AUTO -> withApi(BiometricApi.LEGACY_API)
        BiometricApi.LEGACY_API -> this
        BiometricApi.BIOMETRIC_API -> null
    }
}

internal fun BiometricAuthRequest.stateCacheKey(name: String): String {
    // Old aggregate software snapshots could be true solely because of a supplemental profile.
    val aggregate = type == BiometricType.BIOMETRIC_ANY && provider != BiometricProviderType.HARDWARE &&
        api != BiometricApi.BIOMETRIC_API
    return "$name-$api-$type-$provider" + if (aggregate) "-primary" else ""
}

internal fun BiometricType.includes(candidate: BiometricType, includeBehavior: Boolean): Boolean =
    if (this == BiometricType.BIOMETRIC_ANY) includeBehavior || candidate != BiometricType.BIOMETRIC_BEHAVIOR
    else this == candidate

internal fun BiometricAuthRequest.expandedTypes(includeBehavior: Boolean = false): List<BiometricType> =
    if (type != BiometricType.BIOMETRIC_ANY) listOf(type)
    else BiometricType.entries.filter { it != BiometricType.BIOMETRIC_ANY && type.includes(it, includeBehavior) }

data class BiometricAuthState(
    val hardwareDetected: Boolean,
    val enrolled: Boolean,
    val lockedOut: Boolean,
    val permanentlyLocked: Boolean
) {
    val available: Boolean
        get() = hardwareDetected && enrolled

    val readyForUsage: Boolean
        get() = available && !lockedOut && !permanentlyLocked

    val readyForEnroll: Boolean
        get() = hardwareDetected && !lockedOut && !permanentlyLocked
}

enum class BiometricAuthRouteSource {
    LEGACY,
    BIOMETRIC_PROMPT
}

data class BiometricAuthRouteState(
    val request: BiometricAuthRequest,
    val source: BiometricAuthRouteSource,
    val state: BiometricAuthState
)

data class BiometricAuthSnapshot(
    val request: BiometricAuthRequest,
    val routes: List<BiometricAuthRouteState>,
    val state: BiometricAuthState
) {
    val available: Boolean
        get() = state.available

    val readyForUsage: Boolean
        get() = state.readyForUsage && !requiresSensorSpecificRoute(
            request.type,
            request.api == BiometricApi.BIOMETRIC_API ||
                request.api == BiometricApi.AUTO && routes.isNotEmpty() &&
                routes.none { it.source == BiometricAuthRouteSource.LEGACY && it.state.readyForUsage }
        )

    val readyForEnroll: Boolean
        get() = state.readyForEnroll
}

internal fun requiresSensorSpecificRoute(type: BiometricType, usesSystemPrompt: Boolean): Boolean =
    type != BiometricType.BIOMETRIC_ANY && usesSystemPrompt

internal fun BiometricAuthRequest.allowsUntypedSystemBiometric(): Boolean =
    type == BiometricType.BIOMETRIC_ANY && confirmation == BiometricConfirmation.ANY &&
        api != BiometricApi.LEGACY_API && provider != BiometricProviderType.SOFTWARE

internal fun BiometricAuthRequest.canRetryWithUntypedSystemPrompt(
    deniedType: BiometricType,
    enroll: Boolean,
    silent: Boolean,
    hasLegacyReplacement: Boolean,
    isSystemReady: () -> Boolean
): Boolean = deniedType == BiometricType.BIOMETRIC_FINGERPRINT && !enroll && !silent &&
    !hasLegacyReplacement && allowsUntypedSystemBiometric() && isSystemReady()

internal data class SelectedBiometricRoute(
    val type: BiometricType,
    val provider: BiometricProviderType,
    val usesBiometricPromptHardware: Boolean,
    val permissions: List<String>,
    val api: BiometricApi = BiometricApi.AUTO,
    val module: BiometricModule? = null
) {
    val hasAboveSystemSoftwarePriority: Boolean
        get() = provider == BiometricProviderType.SOFTWARE && module != null &&
                module.priority > BiometricModule.PRIORITY_SYSTEM_HARDWARE
}

internal fun preferExternalFingerprintForAnyAuthentication(
    types: Set<BiometricType>,
    confirmation: BiometricConfirmation,
    stageTypes: Set<BiometricType>?,
    routeForType: (BiometricType) -> SelectedBiometricRoute?
): Set<BiometricType> {
    val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
    if (confirmation != BiometricConfirmation.ANY || fingerprint !in types ||
        stageTypes?.contains(fingerprint) == false ||
        routeForType(fingerprint)?.hasAboveSystemSoftwarePriority != true
    ) return types

    // BiometricPrompt can offer its built-in fingerprint regardless of the advertised modality.
    return types.filterNotTo(LinkedHashSet()) { routeForType(it)?.usesBiometricPromptHardware == true }
}

internal fun aggregateAnyBiometricState(states: Collection<BiometricAuthState>): BiometricAuthState {
    val detectedStates = states.filter { it.hardwareDetected }
    return BiometricAuthState(
        hardwareDetected = detectedStates.isNotEmpty(),
        enrolled = detectedStates.any { it.enrolled },
        lockedOut = detectedStates.any { it.lockedOut },
        permanentlyLocked = detectedStates.isNotEmpty() && detectedStates.all { it.permanentlyLocked }
    )
}

internal fun aggregateTypedAutoBiometricState(
    legacyState: BiometricAuthState,
    biometricPromptState: BiometricAuthState,
    preferLegacyEnrollment: Boolean
): BiometricAuthState {
    val detectedStates = listOf(legacyState, biometricPromptState).filter { it.hardwareDetected }
    if (detectedStates.isEmpty()) {
        return BiometricAuthState(
            hardwareDetected = false,
            enrolled = false,
            lockedOut = false,
            permanentlyLocked = false
        )
    }

    val enrolled = if (preferLegacyEnrollment && legacyState.hardwareDetected) {
        legacyState.enrolled
    } else {
        detectedStates.any { it.enrolled }
    }

    return BiometricAuthState(
        hardwareDetected = true,
        enrolled = enrolled,
        lockedOut = detectedStates.any { it.lockedOut },
        permanentlyLocked = detectedStates.all { it.permanentlyLocked }
    )
}

internal fun isSetupRouteSelectable(
    routeState: BiometricAuthState,
    moduleState: BiometricModuleState?,
    preferModule: Boolean
): Boolean {
    if (preferModule && moduleState != null) {
        return moduleState.hardwarePresent &&
                !moduleState.lockedOut &&
                !moduleState.permanentlyLocked
    }
    return routeState.hardwareDetected &&
            !routeState.lockedOut &&
            !routeState.permanentlyLocked
}

internal fun pickSelectedBiometricRoute(
    requestApi: BiometricApi,
    preferSystemFaceHardware: Boolean,
    preferHighPrioritySoftware: Boolean,
    biometricPromptRoute: SelectedBiometricRoute?,
    legacyHardwareRoute: SelectedBiometricRoute?,
    fallbackRoute: SelectedBiometricRoute?,
    requestType: BiometricType = BiometricType.BIOMETRIC_ANY,
    confirmation: BiometricConfirmation = BiometricConfirmation.ANY
): SelectedBiometricRoute? {
    val highPrioritySoftwareRoute = fallbackRoute?.takeIf {
        preferHighPrioritySoftware && !preferSystemFaceHardware && it.provider == BiometricProviderType.SOFTWARE
    }
    return when (requestApi) {
        BiometricApi.BIOMETRIC_API -> biometricPromptRoute
        BiometricApi.LEGACY_API -> highPrioritySoftwareRoute ?: legacyHardwareRoute ?: fallbackRoute
        BiometricApi.AUTO -> when {
            highPrioritySoftwareRoute != null -> highPrioritySoftwareRoute
            legacyHardwareRoute != null &&
                    (requestType != BiometricType.BIOMETRIC_ANY || confirmation == BiometricConfirmation.ALL) ->
                legacyHardwareRoute
            else -> biometricPromptRoute ?: legacyHardwareRoute ?: fallbackRoute
        }
    }
}

internal fun shouldKeepSystemEnrollType(route: SelectedBiometricRoute?): Boolean {
    return route?.provider == BiometricProviderType.SOFTWARE ||
            (route?.type == BiometricType.BIOMETRIC_FACE &&
                route.provider == BiometricProviderType.HARDWARE)
}

internal data class Api28StartAuthStagePlan(
    val shouldShowSystemPrompt: Boolean,
    val legacyAuthTypes: List<BiometricType>,
    val backgroundPreparationTypes: List<BiometricType>
)

internal fun shouldShowInitialCompatDialog(
    explicitSystemUiBug: Boolean,
    heuristicReportsMissingUi: Boolean,
    hasSelectedSystemPromptRoute: Boolean
): Boolean {
    return explicitSystemUiBug ||
            (heuristicReportsMissingUi && !hasSelectedSystemPromptRoute)
}

internal fun shouldPersistAuthState(
    cached: BiometricAuthState,
    current: BiometricAuthState
): Boolean {
    return cached.hardwareDetected != current.hardwareDetected ||
            cached.enrolled != current.enrolled ||
            cached.lockedOut != current.lockedOut
}

internal fun shouldShowPostSystemCompatDialog(
    systemPromptStarted: Boolean,
    hasPendingLegacyRoute: Boolean
): Boolean {
    return !systemPromptStarted && hasPendingLegacyRoute
}

internal fun planApi28StartAuthStage(
    remainingPrimaryTypes: Collection<BiometricType>,
    remainingSecondaryTypes: Collection<BiometricType>,
    routeForType: (BiometricType) -> SelectedBiometricRoute?,
    requiresReadyExtrasBeforeAuthentication: (BiometricType) -> Boolean,
    canPrepareInBackground: (BiometricType) -> Boolean = { false }
): Api28StartAuthStagePlan {
    val shouldShowSystemPrompt = remainingPrimaryTypes.isNotEmpty()
    val needsPreparation = if (shouldShowSystemPrompt) {
        remainingSecondaryTypes.filter { type ->
            routeForType(type)?.provider == BiometricProviderType.SOFTWARE &&
                    requiresReadyExtrasBeforeAuthentication(type)
        }
    } else emptyList()
    return Api28StartAuthStagePlan(
        shouldShowSystemPrompt = shouldShowSystemPrompt,
        legacyAuthTypes = remainingSecondaryTypes.filterNot { it in needsPreparation },
        backgroundPreparationTypes = needsPreparation.filter(canPrepareInBackground)
    )
}

internal fun isSamsungDeviceModel(model: String?): Boolean {
    val normalized = model?.trim()?.lowercase() ?: return false
    return normalized.startsWith("samsung") ||
            normalized.startsWith("galaxy") ||
            normalized.startsWith("sm-")
}
/**
 * Starts a single authentication flow exactly once for a shared in-progress flag.
 */
internal fun AtomicBoolean.tryStartAuthFlow(): Boolean {
    return compareAndSet(false, true)
}

/**
 * Releases the shared gate only for the flow that still owns the current generation.
 */
internal fun AtomicBoolean.finishAuthFlowIfCurrent(
    expectedGeneration: Long,
    currentGeneration: Long
): Boolean {
    return expectedGeneration == currentGeneration && compareAndSet(true, false)
}

internal fun runAuthPreflightStages(
    shouldPrepareModules: () -> Boolean,
    prepareRoutes: ((() -> Unit) -> Unit) = { next -> next() },
    checkPermissions: ((() -> Unit) -> Unit),
    checkSensor: ((() -> Unit) -> Unit),
    prepareModulesTask: ((() -> Unit) -> Unit),
    authenticate: () -> Unit
) {
    prepareRoutes {
        checkPermissions {
            checkSensor {
                if (shouldPrepareModules()) {
                    prepareModulesTask(authenticate)
                } else {
                    authenticate()
                }
            }
        }
    }
}

internal fun canStartForcedCredentialOnly(
    enroll: Boolean,
    explicitlyAllowed: Boolean,
    confirmation: BiometricConfirmation,
    minimumTrust: BiometricTrustLevel
): Boolean = explicitlyAllowed &&
    canFinishWithDeviceCredential(enroll, confirmation, minimumTrust)

internal fun canFinishWithDeviceCredential(
    setup: Boolean,
    confirmation: BiometricConfirmation,
    minimumTrust: BiometricTrustLevel
): Boolean = !setup && confirmation == BiometricConfirmation.ANY &&
    minimumTrust != BiometricTrustLevel.SYSTEM_BIOMETRIC

internal fun dispatchAfterFlowFinished(
    finishFlow: () -> Boolean,
    dispatch: () -> Unit
): Boolean {
    if (!finishFlow()) {
        return false
    }
    dispatch()
    return true
}

internal class AuthFlowRouteCache<K, V>(private val serializeCalculation: Boolean = true) {
    private val values = HashMap<K, V>()
    private var activeFlowId: Long? = null
    private var revision = 0L

    @Synchronized
    fun beginFlow(flowId: Long) {
        activeFlowId = flowId
        invalidate()
    }

    @Synchronized
    fun endFlow(flowId: Long) {
        if (activeFlowId == flowId) {
            activeFlowId = null
            invalidate()
        }
    }

    @Synchronized
    fun invalidate() {
        revision++
        values.clear()
    }

    @Synchronized
    fun peek(key: K): V? = values[key]

    @Synchronized
    fun setPrepared(key: K, value: V) {
        if (activeFlowId == null) return
        revision++
        values[key] = value
    }

    @Synchronized
    fun updatePrepared(key: K, transform: (V) -> V) {
        if (!values.containsKey(key)) return
        setPrepared(key, transform(values.getValue(key)))
    }

    fun getOrPut(key: K, calculate: () -> V): V {
        if (serializeCalculation) {
            return synchronized(this) {
                when {
                    activeFlowId == null -> calculate()
                    values.containsKey(key) -> values.getValue(key)
                    else -> calculate().also { values[key] = it }
                }
            }
        }
        val preparedRevision = synchronized(this) {
            if (values.containsKey(key)) return values.getValue(key)
            revision.takeIf { activeFlowId != null }
        }
        val prepared = calculate()
        return synchronized(this) {
            when {
                revision != preparedRevision -> prepared
                values.containsKey(key) -> values.getValue(key)
                else -> prepared.also { values[key] = it }
            }
        }
    }
}

/**
 * Prevents callbacks from a canceled or replaced authentication flow from resuming its preflight.
 */
internal fun isAuthFlowActive(
    expectedGeneration: Long,
    currentGeneration: Long,
    inProgress: Boolean,
    canceled: Boolean
): Boolean {
    return expectedGeneration == currentGeneration && inProgress && !canceled
}

internal fun <T> readOwnedAuthStatus(
    dispatchBackground: (Runnable) -> Unit,
    dispatchMain: (Runnable) -> Unit,
    ownsFlow: () -> Boolean,
    read: () -> T,
    deliver: (Result<T>) -> Unit
) {
    dispatchBackground(Runnable {
        if (!ownsFlow()) return@Runnable
        val result = runCatching(read)
        dispatchMain(Runnable {
            if (ownsFlow()) deliver(result)
        })
    })
}

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@JvmSynthetic
fun <T> readOwnedAuthStatusWithDeadline(
    dispatchBackground: (Runnable) -> Unit,
    dispatchMain: (Runnable) -> Unit,
    scheduleDeadline: (Runnable) -> Unit,
    removeDeadline: (Runnable) -> Unit,
    ownsFlow: () -> Boolean,
    read: () -> T,
    deliver: (Result<T>) -> Unit
) {
    // A blocked worker must not retain the prompt through the ownership predicate after timeout.
    class Pending(val owns: () -> Boolean, val deliver: (Result<T>) -> Unit)
    val pending = AtomicReference<Pending?>(Pending(ownsFlow, deliver))
    val deadline = Runnable {
        val callback = pending.getAndSet(null)
        if (callback != null && callback.owns()) {
            callback.deliver(Result.failure(TimeoutException("Biometric status timed out")))
        }
    }
    scheduleDeadline(deadline)
    readOwnedAuthStatus(dispatchBackground, dispatchMain, { pending.get()?.owns?.invoke() == true }, read) { result ->
        val callback = pending.getAndSet(null) ?: return@readOwnedAuthStatus
        removeDeadline(deadline)
        callback.deliver(result)
    }
}

/** Preparation timeouts end the attempt before either a platform prompt or an app-flow fallback. */
internal fun prepareAuthenticationCrypto(
    registryKey: String?,
    ownsRequest: () -> Boolean,
    prepare: () -> BiometricCryptoObject,
    onTimeout: () -> Unit,
    acceptOnMain: () -> Boolean = { true },
    dispatchBackground: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
    dispatchMain: (Runnable) -> Unit = ExecutorHelper::post,
    scheduleDeadline: (Runnable) -> Unit = { ExecutorHelper.postDelayed(it, 5_000L) },
    removeDeadline: (Runnable) -> Unit = ExecutorHelper::removeCallbacks,
    onPrepared: (Result<BiometricCryptoObject>) -> Unit
) {
    readOwnedAuthStatusWithDeadline(
        dispatchBackground, dispatchMain, scheduleDeadline, removeDeadline, ownsRequest, {
            val crypto = prepare()
            val registration = registryKey?.let {
                val access = if (crypto.cryptoSecurityLevel == CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND)
                    CryptoAccessType.APP_FLOW else CryptoAccessType.BIOMETRIC
                AppFlowCryptoRegistry.prepareRegistration(it, access)
            }
            crypto to registration
        }
    ) { result ->
        if (result.exceptionOrNull() is TimeoutException) onTimeout()
        else if (acceptOnMain()) onPrepared(result.mapCatching { (crypto, register) ->
            register?.invoke()
            crypto
        })
    }
}

internal fun <T : Any> selectBiometricAuthHost(
    explicitHost: T?,
    resumedHost: () -> T?,
    isUsable: (T) -> Boolean
): T? = (explicitHost ?: resumedHost())?.takeIf(isUsable)

internal fun isCredentialAccessibilityCurrent(credentialGeneration: Long?, settingsGeneration: Long): Boolean =
    credentialGeneration == null || credentialGeneration == settingsGeneration

/**
 * Adds a caller-facing permission explanation only when the platform/OEM error did not provide one.
 */
internal fun AuthenticationResult.withMissingPermissionDescription(
    fallbackDescription: CharSequence
): AuthenticationResult {
    if (reason != AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR || !description.isNullOrBlank()) {
        return this
    }
    return copy(description = fallbackDescription)
}

internal fun normalizeBiometricErrorDescription(
    description: CharSequence?
): CharSequence? = description?.takeIf { it.isNotBlank() }

internal fun isSkippablePreparationError(errMsgId: Int): Boolean {
    return when (errMsgId) {
        dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
        dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
        dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE -> true

        else -> false
    }
}

internal fun resolveEffectiveEnrollTypes(
    types: Collection<BiometricType>,
    hasSystemHardware: (BiometricType) -> Boolean,
    keepSystemType: (BiometricType) -> Boolean = { false },
    isActive: (BiometricType) -> Boolean
): List<BiometricType> {
    return types
        .filter { type -> keepSystemType(type) || !hasSystemHardware(type) }
        .filter(isActive)
}

internal enum class BiometricSetupContinuation {
    CANCELED,
    COMPLETE_SYSTEM_ENROLLMENT,
    ENROLL_SOFTWARE,
    CONFIRM_HARDWARE
}

internal fun needsAutomaticSystemEnrollment(
    request: BiometricAuthRequest,
    readHardware: (BiometricAuthRequest) -> BiometricAuthState
): Boolean {
    if (request.provider == BiometricProviderType.SOFTWARE) return false
    val hardware = readHardware(request.withProvider(BiometricProviderType.HARDWARE))
    return hardware.readyForEnroll && !hardware.enrolled
}

internal fun resolveBiometricSetupContinuation(
    hardwareEnrollmentStillRequired: Boolean,
    hasSoftwareEnrollmentTargets: Boolean,
    hardwareEnrolledThisRun: Boolean,
    requiresCrypto: Boolean = false
): BiometricSetupContinuation = when {
    hardwareEnrollmentStillRequired -> BiometricSetupContinuation.CANCELED
    hasSoftwareEnrollmentTargets -> BiometricSetupContinuation.ENROLL_SOFTWARE
    hardwareEnrolledThisRun && !requiresCrypto -> BiometricSetupContinuation.COMPLETE_SYSTEM_ENROLLMENT
    else -> BiometricSetupContinuation.CONFIRM_HARDWARE
}

internal enum class EnrollTerminalStatus {
    CONTINUE,
    SUCCEEDED,
    FAILED,
    CANCELED
}

internal data class EnrollTerminalOutcome(
    val status: EnrollTerminalStatus,
    val results: Set<AuthenticationResult>
)

internal data class EnrollSessionOutcome(
    val status: EnrollTerminalStatus,
    val results: Set<AuthenticationResult>,
    val confirmedThisRun: Boolean,
    val rollbackSuccessfulEnrolls: Boolean
)

internal fun resolvePreSatisfiedEnrollResults(
    scopeTypes: Collection<BiometricType>,
    pendingTypes: Collection<BiometricType>,
    isEnrolled: (BiometricType) -> Boolean
): Set<AuthenticationResult> {
    val pendingSet = pendingTypes.toHashSet()
    return scopeTypes
        .asSequence()
        .filterNot { type -> pendingSet.contains(type) }
        .filter(isEnrolled)
        .mapTo(LinkedHashSet()) { type ->
            AuthenticationResult(type)
        }
}

internal fun resolveEnrollTerminalOutcome(
    confirmation: BiometricConfirmation,
    scopeTypes: Collection<BiometricType>,
    successResults: Collection<AuthenticationResult>,
    failureResults: Collection<AuthenticationResult> = emptySet(),
    canceledResults: Collection<AuthenticationResult> = emptySet(),
    terminal: Boolean
): EnrollTerminalOutcome {
    val outcome = resolveEnrollSessionOutcome(
        confirmation = confirmation,
        scopeTypes = scopeTypes,
        successResults = successResults,
        confirmedTypes = successResults.mapNotNull { it.type }.toSet(),
        failureResults = failureResults,
        canceledResults = canceledResults,
        rollbackEligibleTypes = emptySet(),
        terminal = terminal
    )
    return EnrollTerminalOutcome(
        status = outcome.status,
        results = outcome.results
    )
}

internal fun resolveEnrollSessionOutcome(
    confirmation: BiometricConfirmation,
    scopeTypes: Collection<BiometricType>,
    successResults: Collection<AuthenticationResult>,
    confirmedTypes: Collection<BiometricType>,
    failureResults: Collection<AuthenticationResult> = emptySet(),
    canceledResults: Collection<AuthenticationResult> = emptySet(),
    rollbackEligibleTypes: Collection<BiometricType> = confirmedTypes,
    terminal: Boolean
): EnrollSessionOutcome {
    val scopeSet = scopeTypes.toCollection(LinkedHashSet())
    val successSet = successResults
        .filter { result -> result.type != null && scopeSet.contains(result.type) }
        .toCollection(LinkedHashSet())
    val successTypes = successSet.mapNotNull { it.type }.toHashSet()
    val confirmedSet = confirmedTypes
        .filter { type -> scopeSet.contains(type) }
        .toCollection(LinkedHashSet())
    val confirmedThisRun = confirmedSet.isNotEmpty()
    val isSatisfied = when (confirmation) {
        BiometricConfirmation.ANY -> successSet.isNotEmpty() && confirmedThisRun
        BiometricConfirmation.ALL -> {
            scopeSet.isNotEmpty() &&
                    successTypes.containsAll(scopeSet) &&
                    confirmedThisRun
        }
    }
    if (isSatisfied) {
        return EnrollSessionOutcome(
            status = EnrollTerminalStatus.SUCCEEDED,
            results = successSet,
            confirmedThisRun = true,
            rollbackSuccessfulEnrolls = false
        )
    }
    if (!terminal) {
        return EnrollSessionOutcome(
            status = EnrollTerminalStatus.CONTINUE,
            results = emptySet(),
            confirmedThisRun = confirmedThisRun,
            rollbackSuccessfulEnrolls = false
        )
    }
    val failureSet = when {
        failureResults.isNotEmpty() -> failureResults.toCollection(LinkedHashSet())
        canceledResults.isNotEmpty() -> canceledResults.toCollection(LinkedHashSet())
        else -> emptyEffectiveBiometricCancellationResults(scopeSet)
    }
    val rollbackSet = rollbackEligibleTypes
        .filter { type -> confirmedSet.contains(type) && successTypes.contains(type) }
        .toSet()
    return EnrollSessionOutcome(
        // Only explicit cancellation results authorize onCanceled. Missing outcomes remain
        // failures, and any real error takes precedence over cancellation.
        status = if ((failureResults.isNotEmpty() || canceledResults.isNotEmpty()) &&
            failureSet.all { it.reason == AuthenticationFailureReason.CANCELED ||
                it.reason == AuthenticationFailureReason.CANCELED_BY_USER }) {
            EnrollTerminalStatus.CANCELED
        } else EnrollTerminalStatus.FAILED,
        results = failureSet,
        confirmedThisRun = confirmedThisRun,
        rollbackSuccessfulEnrolls = confirmation == BiometricConfirmation.ALL &&
                rollbackSet.isNotEmpty(),
    )
}

internal fun emptyEffectiveBiometricCancellationResults(
    allTypes: Collection<BiometricType>
): Set<AuthenticationResult> = cancellationResults(allTypes, AuthenticationFailureReason.CANCELED_BY_USER)

internal fun cancellationResults(
    allTypes: Collection<BiometricType>,
    reason: AuthenticationFailureReason
): Set<AuthenticationResult> {
    val sourceTypes = if (allTypes.isEmpty()) {
        listOf(BiometricType.BIOMETRIC_ANY)
    } else {
        allTypes.toList()
    }
    return sourceTypes.mapTo(LinkedHashSet()) { type ->
        AuthenticationResult(type, reason = reason)
    }
}
