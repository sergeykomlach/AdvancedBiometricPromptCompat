package dev.skomlach.common.device

import dev.skomlach.common.device.DeviceSpecManager.getSensors

/** Partial data must not hide a complete database/fallback sensor record. */
internal fun DeviceSpec.hasUsableSensorSource(): Boolean = when (metadata["spec_source"]) {
    "review_inline" -> getSensors().isNotEmpty()
    "device_only" -> {
        val sensors = specs["Sensors"]?.trim()
        !sensors.isNullOrEmpty() && !sensors.equals("Yes", true) &&
            !sensors.equals("Unspecified", true) && !sensors.equals("Not found", true)
    }
    else -> true
}
