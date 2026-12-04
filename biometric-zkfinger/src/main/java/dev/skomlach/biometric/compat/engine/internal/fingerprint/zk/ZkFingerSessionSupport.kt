package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import java.util.UUID

private const val ZK_PERMISSION_SUFFIX = ".dev.skomlach.biometric.zkfinger.USB_PERMISSION"
private const val ZK_ENROLLMENT_TAG_MAX_LENGTH = 64
private val ZK_ENROLLMENT_TAG_INVALID_CHARS = Regex("[^A-Za-z0-9_.-]")

internal fun resolveZkHardwareDetected(
    usbHostAvailable: Boolean,
    supportedDeviceConnected: Boolean
): Boolean {
    return usbHostAvailable && supportedDeviceConnected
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
