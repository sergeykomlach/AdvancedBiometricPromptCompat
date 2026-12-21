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
import android.provider.Settings
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.storage.SharedPreferenceProvider.getPreferences
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object BiometricErrorLockoutPermanentFix {
    private const val TS_PREF = "user_unlock_device"
    private const val PENDING_RESET = "pending_provider_reset"
    // Keep the persisted key for compatibility with pending credential resets.
    private const val PENDING_RESET_ID = "pending_credential_reset"
    private const val BOOT_RESET_PREFIX = "boot:"
    private val preferences = getPreferences("BiometricCompat_ErrorLockoutPermanentFix")
    private val store = BiometricLockoutPreferences(preferences)
    private val resetLock = ReentrantLock()
    private val processId by lazy { UUID.randomUUID().toString() }

    internal val pendingResetId: String?
        get() = preferences.getString(PENDING_RESET_ID, null)

    private fun bootCount(): Int? = runCatching {
        Settings.Global.getInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT)
    }.getOrNull()?.takeIf { it >= 0 }

    private fun bootId(): String = bootCount()?.toString() ?: processId

    /** Persists the lockout before returning. Call from a worker thread. */
    @androidx.annotation.WorkerThread
    fun setBiometricSensorPermanentlyLocked(type: BiometricType) {
        setBiometricSensorPermanentlyLocked(type) { true }
    }

    internal fun setBiometricSensorPermanentlyLocked(type: BiometricType, isActive: () -> Boolean) {
        val key = TS_PREF + "-" + type.name
        val uptimeKey = "$key-uptime"
        store.record(key, uptimeKey, isActive = isActive, afterReset = { pendingResetId }) {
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
        resetLocked(afterBoot = false, operationId = "${bootId()}:${UUID.randomUUID()}") { true }
    }

    internal fun resetBiometricSensorPermanentlyLocked(isActive: () -> Boolean) {
        resetLock.withLock {
            resetLocked(afterBoot = false, persistPendingReset = false, isActive = isActive)
        }
    }

    // BOOT_COMPLETED may cold-start only our receiver, before the providers have been discovered.
    internal fun resetAfterBoot() = resetLock.withLock {
        resetBootLockouts()
    }

    internal fun resetIfRebooted(): Boolean = resetLock.withLock {
        val pending = store.read { getBoolean(PENDING_RESET, false) }
        if (!pending && !isRebootDetected()) return false
        val boot = bootCount()
        val marker = if (pending) pendingResetId else null
        val owner = marker?.substringBefore(':')
        val operation = marker?.substringAfter(':', "")
        val validCredential = operation != null &&
            runCatching { UUID.fromString(operation).toString() == operation }.getOrDefault(false)
        val previousBoot = owner?.toIntOrNull()
        if (validCredential && (previousBoot == null || boot == null || previousBoot == boot)) {
            // Keep later failures tied to the same operation. Only a known same boot (or
            // the original process) authorizes clearing temporary timers as well.
            val sameBoot = owner == processId || (boot != null && owner == boot.toString())
            resetLocked(afterBoot = !sameBoot, operationId = marker) { true }
        } else {
            resetBootLockouts(boot)
        }
        true
    }

    private fun resetBootLockouts(boot: Int? = bootCount()) {
        // A retry can run in another process. Keep its identity even when BOOT_COUNT is unavailable.
        val operationId = pendingResetId?.takeIf { marker ->
            val previous = marker.removePrefix(BOOT_RESET_PREFIX).substringBefore(':').toIntOrNull()
            marker.startsWith(BOOT_RESET_PREFIX) && (boot == null || previous == null || previous == boot)
        } ?: "$BOOT_RESET_PREFIX${boot ?: "unknown"}:${UUID.randomUUID()}"
        resetLocked(afterBoot = true, operationId = operationId) { true }
    }

    private fun markPending(operationId: String?, isActive: () -> Boolean, durable: Boolean) =
        store.record(PENDING_RESET, PENDING_RESET_ID, isActive = isActive, durable = durable) {
            putBoolean(PENDING_RESET, true)
            putString(PENDING_RESET_ID, operationId)
        }

    private fun resetLocked(
        afterBoot: Boolean,
        persistPendingReset: Boolean = true,
        operationId: String? = null,
        isActive: () -> Boolean
    ) {
        if (!isActive()) return
        // Publish the operation and snapshot under the same lock as new permanent failures.
        val permanentBefore = store.read {
            if (persistPendingReset && !markPending(operationId, isActive, durable = true)) return@read null
            store.snapshot(operationId)
        } ?: return
        val temporaryBefore = if (afterBoot) null else BiometricLockoutFix.snapshotDeviceLockout(operationId)
        val pendingBefore = pendingResetId
        if (!LegacyBiometric.resetSoftwarePermanentLockOutForDevice(afterBoot, isActive, operationId)) return
        if (temporaryBefore != null) BiometricLockoutFix.clearDeviceLockout(temporaryBefore, isActive)
        try {
            store.clear(permanentBefore, isActive)
        } catch (error: IllegalStateException) {
            // Retain a retry marker even if the failed commit already cleared it in memory.
            if (PENDING_RESET in permanentBefore) {
                markPending(pendingBefore, { true }, durable = false)
            }
            throw error
        }
    }

    fun isBiometricSensorPermanentlyLocked(type: BiometricType): Boolean = store.read {
        !getBoolean(TS_PREF + "-" + type.name, true)
    }
}
