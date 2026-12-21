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

import android.hardware.biometrics.BiometricManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.storage.SharedPreferenceProvider.getPreferences
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object BiometricErrorLockoutPermanentFix {
    private const val TS_PREF = "user_unlock_device"
    private const val PENDING_RESET = "pending_provider_reset"
    // Keep the persisted key for compatibility with pending credential resets.
    private const val PENDING_RESET_ID = "pending_credential_reset"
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

    // Elapsed times are comparable only within the same boot. Legacy entries without
    // this evidence still require an explicit credential reset.
    internal fun failureStamp(): String? {
        if (Build.VERSION.SDK_INT < 35) return null
        val boot = bootCount() ?: return null
        return "$boot:${SystemClock.elapsedRealtime()}"
    }

    internal fun hasNewerCredential(stamp: String?): Boolean {
        if (Build.VERSION.SDK_INT < 35 || stamp == null) return false
        val owner = stamp.substringBefore(':').toIntOrNull() ?: return false
        val elapsed = stamp.substringAfter(':', "").toLongOrNull() ?: return false
        if (owner < 0 || elapsed < 0 || stamp != "$owner:$elapsed") return false
        val boot = bootCount() ?: return false
        if (boot < owner) return false
        val pin = try {
            AndroidContext.appContext.getSystemService(BiometricManager::class.java)
                ?.getLastAuthenticationTime(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                ?: return false
        } catch (_: RuntimeException) {
            return false
        }
        return pin in 1..SystemClock.elapsedRealtime() && (boot > owner || pin > elapsed)
    }

    /** Persists the lockout before returning. Call from a worker thread. */
    @androidx.annotation.WorkerThread
    fun setBiometricSensorPermanentlyLocked(type: BiometricType) {
        setBiometricSensorPermanentlyLocked(type) { true }
    }

    internal fun setBiometricSensorPermanentlyLocked(type: BiometricType, isActive: () -> Boolean) {
        val key = TS_PREF + "-" + type.name
        val uptimeKey = "$key-uptime"
        val stampKey = "$key-stamp"
        store.record(key, uptimeKey, stampKey, isActive = isActive, afterReset = { pendingResetId }) {
            putBoolean(key, false)
            putLong(uptimeKey, SystemClock.uptimeMillis())
            putString(stampKey, failureStamp())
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

    // A reboot never authorizes a reset. Only resume a previously confirmed credential operation.
    internal fun retryPendingCredentialReset(): Boolean = resetLock.withLock {
        if (!store.read { getBoolean(PENDING_RESET, false) }) return false
        val marker = pendingResetId
        val owner = marker?.substringBefore(':')
        val operation = marker?.substringAfter(':', "")
        val boot = bootCount()
        val previousBoot = owner?.toIntOrNull()?.takeIf { it >= 0 && it.toString() == owner }
        if (!isOperationId(operation) || (previousBoot == null && !isOperationId(owner)) ||
            (previousBoot != null && boot != null && previousBoot != boot)
        ) {
            // Retire legacy boot markers and stale credentials without touching lockout records.
            store.record(PENDING_RESET, PENDING_RESET_ID, isActive = { true }) {
                remove(PENDING_RESET)
                remove(PENDING_RESET_ID)
            }
            return true
        }
        val sameBoot = owner == processId || (boot != null && previousBoot == boot)
        resetLocked(afterBoot = !sameBoot, operationId = marker) { true }
        true
    }

    private fun isOperationId(value: String?): Boolean =
        value != null && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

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

    fun isBiometricSensorPermanentlyLocked(type: BiometricType): Boolean {
        val key = "$TS_PREF-${type.name}"
        val stamp = store.read {
            if (getBoolean(key, true)) return@read null
            getString("$key-stamp", null) ?: ""
        } ?: return false
        if (!hasNewerCredential(stamp)) return true
        // Scope the reset to this sensor and generation, including its retry metadata.
        ExecutorHelper.startOnBackground {
            store.read {
                if (getString("$key-stamp", null) != stamp) return@read
                val keys = setOf(key, "$key-uptime", "$key-stamp")
                store.clear(store.snapshot().filterKeys { it.removeSuffix(".reset") in keys })
            }
        }
        // A newer failure may have arrived during the system service call.
        return store.read { !getBoolean(key, true) && getString("$key-stamp", null) != stamp }
    }
}
