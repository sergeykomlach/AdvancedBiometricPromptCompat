package dev.skomlach.biometric.bridge

import dev.skomlach.biometric.compat.BehaviorAuthMode
import dev.skomlach.biometric.compat.BiometricFallbackOption
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricStrength
import dev.skomlach.biometric.compat.auth.biometricRequest
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy

internal class BridgeRequest private constructor(
    val data: BiometricAuthRequestData,
    private val strength: BiometricStrength,
    private val confirmationRequired: Boolean,
    private val voicePhrase: String?,
    val behaviorMode: BehaviorAuthMode?,
    private val fallbacks: List<BiometricFallbackOption>
) {
    fun applyTo(builder: BiometricPromptCompat.Builder) {
        builder.setMinStrength(strength)
            .setConfirmationRequired(confirmationRequired)
        behaviorMode?.let(builder::setBehaviorAuthMode)
        voicePhrase?.let { builder.setVoicePhrase(it) }
        if (fallbacks.isNotEmpty()) builder.setFallbackOptions(*fallbacks.toTypedArray())
    }

    companion object {
        private val keys = setOf("api", "type", "provider", "confirmation", "title", "subtitle",
            "description", "allowDeviceCredential", "strength", "confirmationRequired",
            "voicePhrase", "behaviorMode", "fallbacks")

        fun parse(input: Map<*, *>): BridgeRequest {
            require(input.keys.all { it is String && it in keys })
            fun text(key: String): String? = if (key !in input) null else label(input[key])
            fun flag(key: String): Boolean = if (key !in input) false
                else requireNotNull(input[key] as? Boolean)
            val strength = choice<BiometricStrength>(text("strength")) ?: BiometricStrength.COMPAT
            val allowCredential = flag("allowDeviceCredential")
            require(!allowCredential || strength == BiometricStrength.COMPAT)
            val fallbacks = if ("fallbacks" !in input) emptyList() else {
                val labels = requireNotNull(input["fallbacks"] as? List<*>)
                require(labels.size <= 4)
                labels.map { BiometricFallbackOption(label(it)) }
            }
            val data = biometricRequest(
                type = choice(text("type")),
                provider = choice(text("provider")),
                api = choice(text("api")),
                confirmation = choice(text("confirmation")),
                title = text("title"), subtitle = text("subtitle"), description = text("description"),
                allowDeviceCredentialsFallback = allowCredential
            )
            return BridgeRequest(data, strength, flag("confirmationRequired"),
                VoicePhrasePolicy.requestLabel(text("voicePhrase")),
                choice<BehaviorAuthMode>(text("behaviorMode")), fallbacks)
        }

        private fun label(value: Any?): String {
            require(value is String && value.length <= 1024 && value.isNotBlank())
            return value
        }

        private inline fun <reified E : Enum<E>> choice(name: String?): E? =
            name?.let { enumValueOf<E>(it) }
    }
}
