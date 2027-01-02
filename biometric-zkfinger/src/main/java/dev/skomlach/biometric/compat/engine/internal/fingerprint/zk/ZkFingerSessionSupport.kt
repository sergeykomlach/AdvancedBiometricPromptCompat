package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import java.util.UUID

private const val ZK_PERMISSION_SUFFIX = ".dev.skomlach.biometric.zkfinger.USB_PERMISSION"
internal const val ZK_ENROLLMENT_TAG_MAX_LENGTH = 64
private val ZK_ENROLLMENT_TAG_INVALID_CHARS = Regex("[^A-Za-z0-9_.-]")

// Preserve the original JVM signature for Java clients of this Kotlin-internal helper.
internal fun resolveZkHardwareDetected(
    usbHostAvailable: Boolean,
    supportedDeviceConnected: Boolean
): Boolean = usbHostAvailable && supportedDeviceConnected

/** A missing policy API leaves USB host enumeration authoritative. A denied read is unavailable. */
@JvmSynthetic
internal inline fun <T> readZkUsbDevices(
    usbHostAvailable: () -> Boolean,
    dataSignalingEnabled: () -> Boolean?,
    enumerate: () -> Map<String, T>
): Map<String, T> = try {
    if (!usbHostAvailable() || dataSignalingEnabled() == false) emptyMap() else enumerate()
} catch (_: RuntimeException) {
    // USB services can refuse enumeration or disappear while an attachment is being queried.
    emptyMap()
}

internal fun <T> selectZkFingerAttachment(
    supported: Sequence<T>,
    index: Int,
    productId: (T) -> Int
): T? {
    val first = supported.firstOrNull() ?: return null
    val selectedProduct = productId(first)
    // The vendor SDK previously applied the index within the first supported product's list.
    return supported.filter { productId(it) == selectedProduct }.elementAtOrNull(index)
}

// Legacy lookup only. Never use this transformation for a new enrollment or removal.
internal fun sanitizeZkEnrollmentTag(tag: String?): String? {
    val sanitized = tag
        ?.trim()
        ?.replace(ZK_ENROLLMENT_TAG_INVALID_CHARS, "_")
        ?.take(ZK_ENROLLMENT_TAG_MAX_LENGTH)
    return sanitized?.takeIf { it.isNotBlank() }
}

internal fun readConnectedZkLockout(connected: Boolean, readLockout: () -> Int?): Int? =
    if (connected) readLockout() else null

internal fun resolveZkPermissionAction(packageName: String, requestId: UUID): String =
    "$packageName$ZK_PERMISSION_SUFFIX.$requestId"
