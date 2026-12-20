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
    private const val PENDING_CREDENTIAL_RESET = "pending_credential_reset"
    private val preferences = getPreferences("BiometricCompat_ErrorLockoutPermanentFix")
    private val store = BiometricLockoutPreferences(preferences)
    private val resetLock = ReentrantLock()
    private val processId by lazy { UUID.randomUUID().toString() }

    internal val pendingCredentialReset: String?
        get() = preferences.getString(PENDING_CREDENTIAL_RESET, null)

    private fun bootId(): String {
        val boot = runCatching {
            Settings.Global.getInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT)
        }.getOrNull()
        return boot?.takeIf { it >= 0 }?.toString() ?: processId
    }

    fun setBiometricSensorPermanentlyLocked(type: BiometricType) {
        setBiometricSensorPermanentlyLocked(type) { true }
    }

    internal fun setBiometricSensorPermanentlyLocked(type: BiometricType, isActive: () -> Boolean) {
        val key = TS_PREF + "-" + type.name
        val uptimeKey = "$key-uptime"
        store.record(key, uptimeKey, isActive = isActive, afterReset = { pendingCredentialReset }) {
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
        resetLocked(afterBoot = false, credentialId = "${bootId()}:${UUID.randomUUID()}") { true }
    }

    internal fun resetBiometricSensorPermanentlyLocked(isActive: () -> Boolean) {
        resetLock.withLock {
            resetLocked(afterBoot = false, persistPendingReset = false, isActive = isActive)
        }
    }

    // BOOT_COMPLETED may cold-start only our receiver, before the providers have been discovered.
    internal fun resetAfterBoot() = resetLock.withLock {
        resetLocked(afterBoot = true) { true }
    }

    internal fun resetIfRebooted(): Boolean = resetLock.withLock {
        val pending = store.read { getBoolean(PENDING_RESET, false) }
        if (!pending && !isRebootDetected()) return false
        // Legacy markers and credentials from an earlier boot must preserve temporary timers.
        val credentialId = if (pending) pendingCredentialReset?.takeIf { marker ->
            val operation = marker.substringAfter(':', "")
            marker.substringBefore(':') == bootId() &&
                runCatching { UUID.fromString(operation).toString() == operation }.getOrDefault(false)
        } else null
        resetLocked(afterBoot = credentialId == null, credentialId = credentialId) { true }
        true
    }

    private fun markPending(credentialId: String?, isActive: () -> Boolean, durable: Boolean) =
        store.record(PENDING_RESET, PENDING_CREDENTIAL_RESET, isActive = isActive, durable = durable) {
            putBoolean(PENDING_RESET, true)
            putString(PENDING_CREDENTIAL_RESET, credentialId)
        }

    private fun resetLocked(
        afterBoot: Boolean,
        persistPendingReset: Boolean = true,
        credentialId: String? = null,
        isActive: () -> Boolean
    ) {
        if (!isActive()) return
        // Publish the operation and snapshot under the same lock as new permanent failures.
        val permanentBefore = store.read {
            if (persistPendingReset && !markPending(credentialId, isActive, durable = true)) return@read null
            store.snapshot(credentialId)
        } ?: return
        val temporaryBefore = if (afterBoot) null else BiometricLockoutFix.snapshotDeviceLockout(credentialId)
        val pendingBefore = pendingCredentialReset
        if (!LegacyBiometric.resetSoftwarePermanentLockOutForDevice(afterBoot, isActive, credentialId)) return
        if (temporaryBefore != null) BiometricLockoutFix.clearDeviceLockout(temporaryBefore, isActive)
        try {
            store.clear(permanentBefore, isActive, durable = true)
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
