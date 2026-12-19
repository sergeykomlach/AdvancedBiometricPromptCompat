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

import android.os.SystemClock
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.common.storage.SharedPreferenceProvider.getPreferences
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object BiometricErrorLockoutPermanentFix {
    private const val TS_PREF = "user_unlock_device"
    private const val PENDING_RESET = "pending_provider_reset"
    private val store = BiometricLockoutPreferences(getPreferences("BiometricCompat_ErrorLockoutPermanentFix"))
    private val resetLock = ReentrantLock()

    fun setBiometricSensorPermanentlyLocked(type: BiometricType) {
        setBiometricSensorPermanentlyLocked(type) { true }
    }

    internal fun setBiometricSensorPermanentlyLocked(type: BiometricType, isActive: () -> Boolean) {
        val key = TS_PREF + "-" + type.name
        val uptimeKey = "$key-uptime"
        store.record(key, uptimeKey, isActive = isActive) {
            putBoolean(key, false)
            putLong(uptimeKey, SystemClock.uptimeMillis())
        }
    }

    fun isRebootDetected(): Boolean {
        val uptime = SystemClock.uptimeMillis()
        return store.read {
            all.any { (key, value) -> key.endsWith("-uptime") && value is Long && uptime < value }
        }
    }

    fun resetBiometricSensorPermanentlyLocked() = resetLock.withLock {
        resetLocked(afterBoot = false) { true }
    }

    internal fun resetBiometricSensorPermanentlyLocked(isActive: () -> Boolean) {
        resetLock.withLock {
            resetLocked(afterBoot = false, persistPendingReset = false, isActive)
        }
    }

    // BOOT_COMPLETED may cold-start only our receiver, before the providers have been discovered.
    internal fun resetAfterBoot() = resetLock.withLock {
        resetLocked(afterBoot = true) { true }
    }

    internal fun resetIfRebooted(): Boolean = resetLock.withLock {
        val needsReset = store.read { getBoolean(PENDING_RESET, false) } || isRebootDetected()
        if (!needsReset) return false
        resetLocked(afterBoot = true) { true }
        true
    }

    private fun resetLocked(
        afterBoot: Boolean,
        persistPendingReset: Boolean = true,
        isActive: () -> Boolean
    ) {
        if (!isActive()) return
        val temporaryBefore = if (afterBoot) null else BiometricLockoutFix.snapshotDeviceLockout()
        val permanentBefore = store.snapshot().toMutableMap()
        // Boot recovery is durable. A prompt-owned reset must not leave a new retry marker after cancellation.
        if (persistPendingReset) {
            if (!store.record(PENDING_RESET, isActive = isActive, durable = true) { putBoolean(PENDING_RESET, true) }) return
            permanentBefore[PENDING_RESET] = store.snapshot()[PENDING_RESET]
        }
        if (!LegacyBiometric.resetSoftwarePermanentLockOutForDevice(afterBoot, isActive)) return
        if (temporaryBefore != null) BiometricLockoutFix.clearDeviceLockout(temporaryBefore, isActive)
        try {
            store.clear(permanentBefore, isActive, durable = true)
        } catch (error: IllegalStateException) {
            // Retain a retry marker even if the failed commit already cleared it in memory.
            if (PENDING_RESET in permanentBefore) {
                store.record(PENDING_RESET, isActive = { true }) { putBoolean(PENDING_RESET, true) }
            }
            throw error
        }
    }

    fun isBiometricSensorPermanentlyLocked(type: BiometricType): Boolean = store.read {
        !getBoolean(TS_PREF + "-" + type.name, true)
    }
}
