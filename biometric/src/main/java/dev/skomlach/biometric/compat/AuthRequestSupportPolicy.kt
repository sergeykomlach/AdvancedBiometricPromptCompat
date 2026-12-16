package dev.skomlach.biometric.compat

import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule

/** AUTO/ANY already expands both APIs. Before initialization only cached states are available. */
@JvmSynthetic
internal fun discoveryCandidates(
    snapshot: BiometricAuthSnapshot,
    cachedHardware: (BiometricAuthRequest) -> Boolean
): List<BiometricAuthRequest> {
    val any = snapshot.request
    val requests = linkedSetOf<BiometricAuthRequest>()
    if (snapshot.state.hardwareDetected) requests += any
    fun addTyped(request: BiometricAuthRequest) {
        requests += request.withApi(BiometricApi.AUTO)
        // A platform prompt cannot enforce a named modality.
        if (request.api == BiometricApi.LEGACY_API) requests += request
    }
    if (snapshot.routes.isEmpty()) {
        for (api in BiometricApi.entries) {
            if (api == BiometricApi.AUTO) continue
            for (type in BiometricType.entries) {
                if (type == BiometricType.BIOMETRIC_ANY) continue
                val request = any.withApi(api).withType(type)
                if (cachedHardware(request)) addTyped(request)
            }
        }
    } else if (snapshot.state.hardwareDetected) {
        // The aggregate includes the app setting veto. Individual routes contain raw states.
        for (route in snapshot.routes) {
            if (route.request.type != BiometricType.BIOMETRIC_ANY && route.state.hardwareDetected) {
                addTyped(route.request)
            }
        }
    }
    return requests.toList()
}

/** Share provider checks across AUTO and LEGACY for this read only. */
@JvmSynthetic
internal fun filterSupportedAuthRequests(
    candidates: List<BiometricAuthRequest>,
    preferSystemFace: () -> Boolean,
    hasLegacyHardware: (BiometricType) -> Boolean,
    fallbackPriority: (BiometricType, BiometricProviderType) -> Int?,
    hasSystemHardware: (BiometricType) -> Boolean
): List<BiometricAuthRequest> = candidates.groupBy { it.type to it.provider }.flatMap { (key, requests) ->
    val (type, provider) = key
    if (type == BiometricType.BIOMETRIC_ANY) return@flatMap requests
    val systemFace = type == BiometricType.BIOMETRIC_FACE && preferSystemFace()
    val legacy = !systemFace && hasLegacyHardware(type)
    val priority = if (systemFace || legacy) null else fallbackPriority(type, provider)
    val highPriority = priority != null && priority > BiometricModule.PRIORITY_SYSTEM_HARDWARE
    requests.filter { request ->
        val system = request.api == BiometricApi.AUTO && priority != null && !highPriority && hasSystemHardware(type)
        isAuthRequestRouteSupported(request, system, legacy, priority != null, systemFace, highPriority)
    }
}

/** Capability filtering only: enrollment and temporary availability remain separate state. */
internal fun isAuthRequestRouteSupported(
    request: BiometricAuthRequest,
    hasSystemHardware: Boolean,
    hasLegacyHardware: Boolean,
    hasFallbackModule: Boolean,
    preferSystemFace: Boolean,
    highPriorityFallback: Boolean
): Boolean {
    if (request.type == BiometricType.BIOMETRIC_ANY) return true
    if (request.type == BiometricType.BIOMETRIC_FACE && preferSystemFace) return false
    return when (request.api) {
        BiometricApi.BIOMETRIC_API -> false
        BiometricApi.LEGACY_API -> hasLegacyHardware || hasFallbackModule
        BiometricApi.AUTO -> hasLegacyHardware ||
            (hasFallbackModule && (!hasSystemHardware || highPriorityFallback))
    }
}
