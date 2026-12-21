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

package dev.skomlach.biometric.compat.utils

import dev.skomlach.common.network.TrustedTimeProvider
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.common.storage.SharedPreferenceProvider
import java.util.concurrent.TimeUnit

object BiometricLockoutFix {
    //LockOut behavior emulated, because for example Meizu API allow to enroll fingerprint unlimited times
    private const val TS_PREF = "timestamp_"
    private val timeout = TimeUnit.SECONDS.toMillis(31)
    private val store = BiometricLockoutPreferences(
        SharedPreferenceProvider.getPreferences("BiometricCompat_Storage")
    )

    @androidx.annotation.WorkerThread
    fun reset() {
        store.clear(store.snapshot())
        LegacyBiometric.resetSoftwareLockOut()
    }

    internal fun snapshotDeviceLockout(resetId: String?): Map<String, Any?> = store.snapshot(resetId)

    internal fun clearDeviceLockout(snapshot: Map<String, Any?>, isActive: () -> Boolean) {
        store.clear(snapshot, isActive)
    }

    /** Persists the lockout before returning. Call from a worker thread. */
    @androidx.annotation.WorkerThread
    fun lockout(biometricType: BiometricType) {
        lockout(biometricType) { true }
    }

    internal fun lockout(biometricType: BiometricType, isActive: () -> Boolean) {
        val key = TS_PREF + "-" + biometricType.name
        store.record(key, "$key.timer", isActive = isActive,
            afterReset = { BiometricErrorLockoutPermanentFix.pendingResetId }) {
            TrustedTimeProvider.putTimer(this, key, timeout, storeStart = true)
        }
    }

    fun isLockOut(biometricType: BiometricType): Boolean = store.read {
        val key = TS_PREF + "-" + biometricType.name
        val timestamp = getLong(key, 0L)
        if (timestamp <= 0) return@read false
        if (TrustedTimeProvider.timerActive(this, key, timestamp, timeout)) return@read true
        // Expiry is already established. A later read can repeat this cleanup.
        store.record(key, "$key.timer", isActive = { true }, durable = false) {
            remove(key)
            remove("$key.timer")
        }
        false
    }

}
