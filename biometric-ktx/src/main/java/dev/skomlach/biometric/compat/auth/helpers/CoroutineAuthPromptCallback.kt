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

package dev.skomlach.biometric.compat.auth.helpers

import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.auth.AuthPromptCanceledException
import dev.skomlach.biometric.compat.auth.AuthPromptErrorException
import kotlinx.coroutines.CancellableContinuation
import dev.skomlach.biometric.compat.auth.CustomFallbackSelectedException
import java.util.concurrent.atomic.AtomicBoolean

/** Exactly one terminal event may settle the coroutine, including synchronous callbacks. */
internal class CoroutineAuthPromptCallback(
    private val continuation: CancellableContinuation<Set<AuthenticationResult>>
) : BiometricPromptCompat.AuthenticationCallback() {
    private val completed = AtomicBoolean()

    private fun finish(result: Result<Set<AuthenticationResult>>) {
        if (completed.compareAndSet(false, true)) continuation.resumeWith(result)
    }

    override fun onFailed(canceled: Set<AuthenticationResult>) =
        finish(Result.failure(AuthPromptErrorException(canceled)))

    override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
        super.onSucceeded(confirmed)
        finish(Result.success(confirmed))
    }

    override fun onCanceled(canceled: Set<AuthenticationResult>) =
        finish(Result.failure(AuthPromptCanceledException(canceled)))

    override fun onUIClosed() {
        if (!completed.get()) onCanceled(emptySet())
    }

    override fun onCustomFallbackSelected(optionIndex: Int) =
        finish(Result.failure(CustomFallbackSelectedException(optionIndex)))
}
