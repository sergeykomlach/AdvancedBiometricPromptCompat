package dev.skomlach.biometric.bridge

/**
 * Optional native handoff. On the main thread consume a fresh BehaviorEvidence.toPayload()
 * once for the requested stream, or return null. Revalidate consent, authenticated owner,
 * foreground session and capture context at consumption. Drop pending data on pause or logout.
 * Never capture input or perform inference in this callback. Dart/JS cannot supply evidence.
 */
fun interface BehaviorEvidenceHost {
    fun takeBehaviorEvidence(continuous: Boolean): Map<String, String>?
}

internal fun behaviorPayload(source: Map<String, String>?, continuous: Boolean): Map<String, Any> {
    if (source == null) return mapOf("status" to "unavailable")
    val error = mapOf("status" to "error")
    if (source.size !in 1..5) return error
    val result = mutableMapOf<String, Any>("status" to "evidence")
    for ((field, value) in source) {
        val valid = when (field) {
            "verdict" -> value in setOf("RECOGNIZED", "INSUFFICIENT_DATA", "REJECTED")
            "risk", "imitationRisk" -> (!continuous || field == "risk") &&
                value in setOf("LOW", "UNCERTAIN", "ELEVATED")
            "suitability" -> !continuous && value in setOf("REPEATABLE", "UNSTABLE", "INSUFFICIENT_DATA")
            "quality" -> !continuous && value == "NONE"
            else -> false
        }
        if (!valid) return error
        result[field] = value
    }
    return if ("verdict" in result && (continuous || "quality" in result)) result else error
}
