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

package dev.skomlach.common.device

import dev.skomlach.common.network.TrustedTimeProvider
import android.os.SystemClock
import android.os.Build
import androidx.annotation.RestrictTo
import androidx.core.content.edit
import dev.skomlach.common.device.DeviceSpecManager.getSensors
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.network.LibraryNetworkPolicy
import dev.skomlach.common.storage.SharedPreferenceProvider.getPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit


object DeviceInfoManager {
    private val cacheRefresh = DeviceCacheRefresh()
    val PREF_NAME = "BiometricCompat_DeviceInfo"
    const val OUTDATE_TIME_DAYS = 30L
    const val OUTDATE_TIME_CACHE_DAYS = 7L
    const val OUTDATE_TIME_DAYS_FILES = OUTDATE_TIME_DAYS - OUTDATE_TIME_CACHE_DAYS
    private const val CATALOGUE_REVISION_KEY = "catalogueCacheRevision"
    internal val catalogueUrls = listOf(
        "https://github.com/androidtrackers/certified-android-devices/blob/master/by_model.json?raw=true",
        "https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/common/src/main/assets/devices/specifications.json?raw=true",
        "https://github.com/nowrom/devices/blob/main/devices.json?raw=true"
    )

    private var running = false
    private val listeners = mutableListOf<OnDeviceInfoListener>()
    private val snapshots = DeviceInfoSnapshots(
        catalogueRevision = { DataProviders.catalogueCacheRevision(catalogueUrls) },
        readCache = ::readCachedDeviceInfo
    ) { revision, previous ->
        val emulator = if (previous == null) runCatching { detectEmulatorKind }.getOrNull() else previous.emulatorKind
        getCurrentDeviceInfo(emulator).also { setCachedDeviceInfo(it, revision) }
    }

    @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    val deviceInfoUpdates = snapshots.updates

    fun getDeviceInfo(listener: OnDeviceInfoListener?) {
        synchronized(listeners) {
            listener?.let { listeners.add(it) }
            if (running) return
            running = true
        }
        ExecutorHelper.startOnBackground {
            var deviceInfo: DeviceInfo? = null
            try {
                TrustedTimeProvider.initialize()
                deviceInfo = snapshots.get()
            } catch (e: Exception) {
                LogCat.logException(e, "DeviceInfoManager")
            } finally {
                notifyListeners(deviceInfo)
            }
            try {
                checkCache()
            } catch (e: Exception) {
                LogCat.logException(e, "DeviceInfoManager cache refresh")
            }
        }
    }

    private fun notifyListeners(deviceInfo: DeviceInfo?) {
        ExecutorHelper.post {
            val listToNotify = synchronized(listeners) {
                val copy = listeners.toList()
                listeners.clear()
                running = false
                copy
            }

            listToNotify.forEach { listener ->
                try {
                    listener.onReady(deviceInfo)
                } catch (e: Exception) {
                    LogCat.logException(e, "DeviceInfoManager listener")
                }
            }
        }
    }

    private fun checkCache() {
        if (!LibraryNetworkPolicy.deviceDatasetRefreshEnabled) return
        val sharedPreferences = getPreferences(PREF_NAME)
        val refreshes = catalogueUrls.map { url -> suspend { DataProviders.checkCacheAwaited(url) } }
        cacheRefresh.startIfDue(sharedPreferences, ExecutorHelper.scope, refreshes, onCompleted = {
            snapshots.get()
        })
    }

    private fun readCachedDeviceInfo(revision: String): DeviceInfo? {
        try {
            val sharedPreferences = getPreferences(PREF_NAME)
            val checked = sharedPreferences.getLong("timestamp", 0)
            val now = TrustedTimeProvider.currentTimeOrNull() ?: return null
            if (sharedPreferences.getString(CATALOGUE_REVISION_KEY, null) != revision ||
                now - checked !in 0..TimeUnit.DAYS.toMillis(OUTDATE_TIME_DAYS)
            ) return null
            val model = sharedPreferences.getString("model", null) ?: return null
            val sensors = sharedPreferences.getStringSet("sensors", null)?.toSet().orEmpty()
            val emulatorKind = sharedPreferences.getString("emulatorKind", null)
                ?.let { runCatching { EmulatorKind.valueOf(it) }.getOrNull() }
            return DeviceSensorMetadata.complete(Build.MANUFACTURER, Build.MODEL,
                DeviceInfo(model, fixModelAsAnsi(model), sensors, checked, emulatorKind))
        } catch (e: Exception) {
            LogCat.logException(e, "DeviceInfoManager cached device")
            return null
        }
    }

    private fun getCurrentDeviceInfo(emulatorKind: EmulatorKind?): DeviceInfo {
        var ts = SystemClock.elapsedRealtime()
        val deviceModel = DeviceModelManager.refreshDeviceModel()
        LogCat.log("DeviceInfoManager: ts=${SystemClock.elapsedRealtime() - ts}; deviceModel=$deviceModel")
        ts = SystemClock.elapsedRealtime()
        val deviceSpec = DeviceSpecManager.getDeviceSpecCompat(deviceModel)
        LogCat.log("DeviceInfoManager: ts=${SystemClock.elapsedRealtime() - ts}; deviceSpec=$deviceSpec")
        ts = SystemClock.elapsedRealtime()
        val deviceName = deviceSpec?.phoneName ?: deviceModel.deviceName

        return DeviceInfo(
            deviceName,
            fixModelAsAnsi(deviceName),
            deviceSpec.getSensors(),
            TrustedTimeProvider.currentTimeOrNull() ?: 0L,
            emulatorKind
        ).let { DeviceSensorMetadata.complete(Build.MANUFACTURER, Build.MODEL, it) }.also {
            LogCat.log("DeviceInfoManager: ts=${SystemClock.elapsedRealtime() - ts}; DeviceInfo=$it")
        }
    }

    private fun setCachedDeviceInfo(deviceInfo: DeviceInfo, revision: String) {
        if (deviceInfo.timeStamp == 0L) return
        try {
            getPreferences(PREF_NAME).edit {
                putStringSet("sensors", deviceInfo.sensors)
                    .putString("model", deviceInfo.model)
                    .putString("emulatorKind", deviceInfo.emulatorKind?.name)
                    .putLong("timestamp", deviceInfo.timeStamp)
                    .putString(CATALOGUE_REVISION_KEY, revision)
            }
        } catch (e: Throwable) {
            LogCat.logException(e)
        }
    }


    interface OnDeviceInfoListener {
        fun onReady(deviceInfo: DeviceInfo?)
    }
}

/** Serializes initial reads and refreshes so a cached snapshot cannot win over a rebuilt one. */
internal class DeviceInfoSnapshots(
    private val catalogueRevision: () -> String,
    private val readCache: (revision: String) -> DeviceInfo?,
    private val resolve: (revision: String, previous: DeviceInfo?) -> DeviceInfo
) {
    private val current = MutableStateFlow<DeviceInfo?>(null)
    val updates = current.asStateFlow()

    @Synchronized
    fun get(): DeviceInfo {
        val revision = catalogueRevision()
        return (readCache(revision) ?: resolve(revision, current.value)).also { current.value = it }
    }
}
