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

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import dev.skomlach.common.logging.LogCat
import java.io.StringReader


//Fix for case when DeviceName contains non-ANSI symbols
//Example: Motorola Edge 軽 7
fun fixModelAsAnsi(ua: String): String {
    if (ua.isEmpty()) return ""

    val result = StringBuilder(ua.length)
    var lastWasSpace = false

    for (c in ua) {
        val isValid = c in '\u0020'..'\u007e'

        if (isValid) {
            val isCurrentSpace = (c == ' ')
            if (!(isCurrentSpace && lastWasSpace)) {
                result.append(c)
                lastWasSpace = isCurrentSpace
            }
        } else {
            if (!lastWasSpace) {
                result.append('?')
                lastWasSpace = true
            }
        }
    }
    return if (result.isEmpty()) "Unknown"
    else
        result.toString().replace("\\s+".toRegex(), " ").trim()
}

fun extractJsonFragment(text: String, startIndex: Int, openChar: Char, closeChar: Char): String? {
    var balance = 0
    var foundStart = false
    var quoted = false
    var escaped = false
    for (i in startIndex until text.length) {
        val char = text[i]
        if (quoted) {
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == '"') quoted = false
        } else if (char == '"') {
            quoted = true
        } else if (char == openChar) {
            balance++
            foundStart = true
        } else if (char == closeChar) {
            balance--
        }
        if (foundStart && balance == 0) {
            return text.substring(startIndex, i + 1)
        }
    }
    return null
}

object DeviceParser {
    private val adapter by lazy { Gson().getAdapter(Device::class.java) }

    fun findDeviceSpecInJson(
        fullJson: String,
        deviceModel: DeviceModel
    ): DeviceSpec? {
        val rawDeviceName = DeviceModelManager.getName(deviceModel.brand, deviceModel.model)
        return try {
            JsonReader(StringReader(fullJson)).use { reader ->
                var fallback: DeviceSpec? = null
                reader.beginArray()
                while (reader.hasNext()) {
                    val record = adapter.read(reader) ?: continue
                    val name = record.name?.takeIf { it.isNotBlank() } ?: continue
                    val normalizedName = DeviceModelManager.getName(record.brand.orEmpty(), name)
                    if (normalizedName.equals(deviceModel.deviceName, ignoreCase = true) ||
                        normalizedName.equals(rawDeviceName, ignoreCase = true)
                    ) {
                        val sensors = record.specs?.sensors
                        val spec = DeviceSpec(normalizedName,
                            sensors?.let { mapOf("Sensors" to it) }.orEmpty(), emptyMap())
                        if (!sensors.isNullOrBlank() && !sensors.trim().equals("Not found", ignoreCase = true)) {
                            return@use spec
                        }
                        if (fallback == null) fallback = spec
                    }
                }
                fallback
            }
        } catch (e: Exception) {
            LogCat.logError("Device specification lookup failed: ${e.javaClass.simpleName}")
            null
        }
    }
}

@Keep
data class Device(
    val brand: String? = null,
    val name: String? = null,
    val specs: Specs? = null
)

@Keep
data class Specs(
    val sensors: String? = null,

    )
