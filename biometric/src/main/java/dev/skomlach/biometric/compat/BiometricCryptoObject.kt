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

import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.Mac

/**
 * Biometric crypto wrapper aligned with Android's Signature/Cipher/Mac contract.
 *
 * Exactly one primitive is normally supplied by callers. [cryptoSecurityLevel]
 * describes whether the primitive is hardware-bound or app-managed.
 */
data class BiometricCryptoObject(
    val signature: Signature? = null,
    val cipher: Cipher? = null,
    val mac: Mac? = null,
    val cryptoSecurityLevel: CryptoSecurityLevel = if (signature == null && cipher == null && mac == null)
        CryptoSecurityLevel.NONE else CryptoSecurityLevel.HARDWARE_BACKED
)

internal fun BiometricCryptoObject.hasSinglePrimitive(): Boolean =
    when {
        signature != null -> cipher == null && mac == null
        cipher != null -> mac == null
        else -> mac != null
    }

internal fun BiometricCryptoObject.matchesPrimitive(returned: BiometricCryptoObject?): Boolean =
    hasSinglePrimitive() && returned != null &&
        cipher === returned.cipher && signature === returned.signature && mac === returned.mac
