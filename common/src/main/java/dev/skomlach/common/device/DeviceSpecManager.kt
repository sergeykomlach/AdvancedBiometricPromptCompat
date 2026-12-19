/*
 *  Copyright (c) 2026 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

import android.os.SystemClock
import android.util.JsonReader
import dev.skomlach.common.logging.LogCat
import java.io.StringReader

object DeviceSpecManager {
    fun DeviceSpec?.getSensors(): Set<String> {
        if (this == null) return emptySet()
        return stringToArray(specs["Sensors"] ?: specs["sensors"] ?: "")
    }

    fun DeviceSpec?.getModels(): Set<String> {
        if (this == null) return emptySet()
        return stringToArray(specs["Models"] ?: specs["models"] ?: "")
    }

    //tools
    fun getDeviceSpecCompat(deviceModel: DeviceModel): DeviceSpec? {
        val timestamp = SystemClock.elapsedRealtime()
        try {
            val names = listOf(deviceModel.deviceName, DeviceModelManager.getName(deviceModel.brand, deviceModel.model))
            return DataProviders.findInCacheOrAsset<DeviceSpec>(
                "https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/common/src/main/assets/devices/specifications.json?raw=true",
                acceptCached = { it.getSensors().isNotEmpty() },
                assetKeys = names + deviceModel.model
            ) { findGsmarenaSpec(it, deviceModel) } ?: DataProviders.findInCacheOrAsset<DeviceSpec>(
                "https://github.com/nowrom/devices/blob/main/devices.json?raw=true",
                acceptCached = { it.getSensors().isNotEmpty() },
                assetKeys = names
            ) { DeviceParser.findDeviceSpecInJson(it, deviceModel) }
        } finally {
            LogCat.log("getDeviceSpecCompat time ${SystemClock.elapsedRealtime() - timestamp}ms")
        }
    }

    internal fun findGsmarenaSpec(fullJson: String, deviceModel: DeviceModel): DeviceSpec? {
        val model = deviceModel.model
        val rawName = DeviceModelManager.getName(deviceModel.brand, model)
        val brand = deviceModel.brand.trim()
        val brandPrefix = "$brand "
        val subBrand = " $brand "
        return JsonReader(StringReader(fullJson)).use { reader ->
            var nameMatch: DeviceSpec? = null
            var modelMatch: DeviceSpec? = null
            var ambiguousModel = false
            reader.beginArray()
            while (reader.hasNext()) {
                val spec = reader.readDeviceSpec()
                if (!spec.hasUsableSensorSource()) continue
                val matchesName = spec.phoneName.equals(deviceModel.deviceName, ignoreCase = true) ||
                    spec.phoneName.equals(rawName, ignoreCase = true)
                // A short model code can also occur in unrelated manufacturers' catalogues.
                if (!matchesName && spec.metadata["spec_source"] == "device_only" &&
                    (brand.isEmpty() || !(spec.phoneName.startsWith(brandPrefix, true) ||
                        spec.phoneName.contains(subBrand, true)))) continue
                val modelCodes = spec.specs["Models"] ?: spec.specs["models"]
                val matchesModel = model.isNotBlank() && modelCodes?.split(',')?.any {
                    it.trim().equals(model, ignoreCase = true)
                } == true
                if (matchesModel) {
                    if (matchesName) return@use spec
                    val previous = modelMatch
                    if (previous == null) modelMatch = spec
                    else if (!previous.phoneName.equals(spec.phoneName, ignoreCase = true)) ambiguousModel = true
                }
                if (matchesName && nameMatch == null) nameMatch = spec
            }
            when {
                ambiguousModel -> nameMatch
                modelMatch?.metadata?.get("spec_source") == "device_only" -> nameMatch ?: modelMatch
                else -> modelMatch ?: nameMatch
            }
        }
    }


// --- helpers ---

    fun removeBrandPrefixIgnoreCase(name: String, brand: String): String {
        if (brand.isBlank()) return name.trim()
        val n = name.trim()
        val b = brand.trim()
        return if (n.regionMatches(0, b, 0, b.length, ignoreCase = true)) {
            n.substring(b.length).trim()
        } else {
            n
        }
    }


    private fun stringToArray(data: String): Set<String> {
        if (data.isBlank()) return emptySet()
        return data.split(",")
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Not found", ignoreCase = true) }
            .map { capitalize(it) }
            .toSet()
    }
}
