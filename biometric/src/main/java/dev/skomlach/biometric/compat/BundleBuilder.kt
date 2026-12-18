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

import android.os.Build
import android.os.Bundle
import dev.skomlach.biometric.compat.custom.MicrophoneRecording
import dev.skomlach.biometric.compat.impl.LegacyFingerprintUi

object BundleBuilder {
    const val ENROLL = "isEnroll"
    const val TITLE = "prompt_title"
    const val SUBTITLE = "prompt_subtitle"
    const val DESCRIPTION = "prompt_description"
    private const val FINGERPRINT_PROMPT = "dev.skomlach.biometric.internal.fingerprintPrompt"

    @JvmSynthetic
    internal fun forLegacyPrompt(
        builder: BiometricPromptCompat.Builder,
        extras: Bundle?,
        fingerprint: LegacyFingerprintUi?
    ): Bundle = create(builder, extras).apply {
        if (fingerprint?.usesFingerprintPromptBridge(Build.VERSION.SDK_INT) == true) {
            putBoolean(FINGERPRINT_PROMPT, true)
        }
    }

    @JvmSynthetic
    internal fun usesFingerprintPrompt(bundle: Bundle?): Boolean =
        bundle?.getBoolean(FINGERPRINT_PROMPT, false) == true

    @JvmSynthetic
    internal fun clearFingerprintPrompt(bundle: Bundle) = bundle.remove(FINGERPRINT_PROMPT)

    fun create(
        biometricBuilderCompat: BiometricPromptCompat.Builder
    ): Bundle = create(biometricBuilderCompat, null)

    fun create(
        biometricBuilderCompat: BiometricPromptCompat.Builder,
        preparedExtras: Bundle?
    ): Bundle {
        val title = biometricBuilderCompat.getTitle()?.toString()
        val subtitle = biometricBuilderCompat.getSubtitle()?.toString()
        val description = biometricBuilderCompat.getDescription()?.toString()
        return Bundle().apply {
            biometricBuilderCompat.getExtras()?.let { putAll(it) }
            remove(MicrophoneRecording.KEY)
            preparedExtras?.let { putAll(it) }
            clearFingerprintPrompt(this)
            putBoolean(ENROLL, biometricBuilderCompat.enroll)
            title?.let { this.putString(TITLE, it) }
            subtitle?.let { this.putString(SUBTITLE, it) }
            description?.let { this.putString(DESCRIPTION, it) }
            AuthenticationTrustContext.write(this, biometricBuilderCompat.getBiometricTrustPolicy(),
                supplemental = biometricBuilderCompat.isBehaviorFirstStage() &&
                    BiometricType.BIOMETRIC_BEHAVIOR !in biometricBuilderCompat.getRequiredAuthenticationTypes(),
                enrollment = biometricBuilderCompat.enroll)
            EnrollmentCredentialProof.write(this, biometricBuilderCompat.enrollmentCredentialProof.takeIf {
                biometricBuilderCompat.enroll
            })
        }
    }
}
