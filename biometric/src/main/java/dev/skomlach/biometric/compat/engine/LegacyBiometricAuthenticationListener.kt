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

package dev.skomlach.biometric.compat.engine

import androidx.annotation.WorkerThread
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.SoftwarePromptStatus

interface LegacyBiometricAuthenticationListener {
    //user identity confirmed in module
    @WorkerThread
    fun onSuccess(result: AuthenticationResult)

    @WorkerThread
    fun onHelp(msg: CharSequence?)

    //failure happens in module
    @WorkerThread
    fun onFailure(result: AuthenticationResult)

    @WorkerThread
    fun onCanceled(result: AuthenticationResult)
}

/** Optional extension: existing binary listeners still need only the original four methods. */
internal interface StatusLegacyBiometricAuthenticationListener : LegacyBiometricAuthenticationListener {
    fun onStatus(source: BiometricType?, status: SoftwarePromptStatus)
}

internal interface PermissionFailureListener : LegacyBiometricAuthenticationListener {
    fun onPermissionFailure(result: AuthenticationResult, type: BiometricType, moduleTag: Int)
}

internal interface TerminalLegacyBiometricAuthenticationListener : LegacyBiometricAuthenticationListener {
    fun onTerminalFailure(result: AuthenticationResult)
}

internal fun LegacyBiometricAuthenticationListener.onStatus(source: BiometricType?, status: SoftwarePromptStatus) {
    if (this is StatusLegacyBiometricAuthenticationListener) onStatus(source, status)
    else onHelp(status.asLegacyHelpMessage())
}
