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
package dev.skomlach.biometric.compat.auth

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.auth.helpers.AuthPromptHost
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import dev.skomlach.biometric.compat.auth.helpers.CoroutineAuthPromptCallback
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext

fun FragmentActivity.startSetupBiometricAuthentication(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    return startSetupBiometricAuthenticationInternal(
        AuthPromptHost(this),
        biometricAuthRequestData,
        callback
    )
}

suspend fun FragmentActivity.setupWithBiometrics(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
): Set<AuthenticationResult> {
    coroutineContext.ensureActive()
    val authPrompt = buildBiometricAuthPrompt(
        AuthPromptHost(this),
        biometricAuthRequestData
    )

    return authPrompt.awaitSetup()
}

fun Fragment.startSetupBiometricAuthentication(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    return startSetupBiometricAuthenticationInternal(
        AuthPromptHost(this),
        biometricAuthRequestData,
        callback
    )
}

suspend fun Fragment.setupWithBiometrics(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
): Set<AuthenticationResult> {
    coroutineContext.ensureActive()
    val authPrompt = buildBiometricAuthPrompt(
        AuthPromptHost(this),
        biometricAuthRequestData
    )

    return authPrompt.awaitSetup()
}

fun FragmentActivity.startBiometricAuthentication(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    return startBiometricAuthenticationInternal(
        AuthPromptHost(this),
        biometricAuthRequestData,
        callback
    )
}

suspend fun FragmentActivity.authenticateWithBiometrics(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
): Set<AuthenticationResult> {
    coroutineContext.ensureActive()
    val authPrompt = buildBiometricAuthPrompt(
        AuthPromptHost(this),
        biometricAuthRequestData
    )

    return authPrompt.awaitAuthentication()
}

fun Fragment.startBiometricAuthentication(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    return startBiometricAuthenticationInternal(
        AuthPromptHost(this),
        biometricAuthRequestData,
        callback
    )
}

suspend fun Fragment.authenticateWithBiometrics(
    biometricAuthRequestData: BiometricAuthRequestData = BiometricAuthRequestData(),
): Set<AuthenticationResult> {
    coroutineContext.ensureActive()
    val authPrompt = buildBiometricAuthPrompt(
        AuthPromptHost(this),
        biometricAuthRequestData
    )

    return authPrompt.awaitAuthentication()
}

/** A custom action was selected. No authentication was granted. */
class CustomFallbackSelectedException(val optionIndex: Int) : Exception()

/** Use a fresh prompt per operation. Cancellation cancels its owned authentication flow. */
suspend fun BiometricPromptCompat.awaitAuthentication(): Set<AuthenticationResult> =
    awaitAuthenticationResult(::authenticate, ::cancelAuthentication)

suspend fun BiometricPromptCompat.awaitSetup(): Set<AuthenticationResult> =
    awaitAuthenticationResult({ setupBiometric(it) }, ::cancelAuthentication)

internal suspend fun awaitAuthenticationResult(
    start: (BiometricPromptCompat.AuthenticationCallback) -> Unit,
    cancel: () -> Unit
): Set<AuthenticationResult> = suspendCancellableCoroutine { continuation ->
    if (!continuation.isActive) return@suspendCancellableCoroutine
    start(CoroutineAuthPromptCallback(continuation))
    // Starting claims the flow. Registration also runs immediately if cancellation raced it.
    continuation.invokeOnCancellation { cancel() }
}

private fun startSetupBiometricAuthenticationInternal(
    host: AuthPromptHost,
    biometricAuthRequestData: BiometricAuthRequestData,
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    val prompt = buildBiometricAuthPrompt(
        host,
        biometricAuthRequestData
    )

    prompt.setupBiometric(callback)
    return prompt
}

private fun startBiometricAuthenticationInternal(
    host: AuthPromptHost,
    biometricAuthRequestData: BiometricAuthRequestData,
    callback: BiometricPromptCompat.AuthenticationCallback
): BiometricPromptCompat {
    val prompt = buildBiometricAuthPrompt(
        host,
        biometricAuthRequestData
    )

    prompt.authenticate(callback)
    return prompt
}

/** Configure all compat providers without changing the binary contract of BiometricAuthRequestData. */
fun FragmentActivity.biometricPrompt(
    request: BiometricAuthRequestData = BiometricAuthRequestData(),
    configure: BiometricPromptCompat.Builder.() -> Unit = {}
): BiometricPromptCompat = buildBiometricAuthPrompt(AuthPromptHost(this), request, configure)

private fun buildBiometricAuthPrompt(
    host: AuthPromptHost,
    biometricAuthRequestData: BiometricAuthRequestData,
    configure: BiometricPromptCompat.Builder.() -> Unit = {}
): BiometricPromptCompat = (host.activity ?: host.fragment?.requireActivity()
    ?: throw IllegalArgumentException("BiometricPromptCompat require valid Activity or Fragment reference"))
    .biometricPromptBuilder(biometricAuthRequestData, configure)
    .build()

internal fun FragmentActivity.biometricPromptBuilder(
    biometricAuthRequestData: BiometricAuthRequestData,
    configure: BiometricPromptCompat.Builder.() -> Unit
): BiometricPromptCompat.Builder = BiometricPromptCompat.Builder(biometricAuthRequestData.biometricAuthRequest, this)
    .apply {
        biometricAuthRequestData.title?.let { setTitle(it) }
        biometricAuthRequestData.subtitle?.let { setSubtitle(it) }
        biometricAuthRequestData.description?.let { setDescription(it) }
        biometricAuthRequestData.negativeButton?.let { setNegativeButtonText(it) }
        biometricAuthRequestData.cryptographyPurpose?.let {
            setCryptographyPurpose(it)
        }
        setDeviceCredentialFallbackAllowed(biometricAuthRequestData.allowDeviceCredentialsFallback)
        if (biometricAuthRequestData.enableSilent) {
            enableSilentAuth(biometricAuthRequestData.authWindow)
        }
    }
    .apply(configure)
