package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.content.pm.ApplicationInfo

internal const val MIUI_FACE_SERVICE_PACKAGE = "com.miui.face"
internal const val MIUI_FACE_SERVICE_ACTION = "com.xiaomi.biometric.BiometricService"

internal fun resolveMiuiServicePackage(reflectedPackage: String?): String =
    reflectedPackage?.takeIf { it.isNotBlank() } ?: MIUI_FACE_SERVICE_PACKAGE

internal fun isTrustedMiuiFaceService(
    expectedPackage: String,
    resolvedPackage: String?,
    serviceClass: String?,
    applicationFlags: Int
): Boolean = resolvedPackage == expectedPackage && !serviceClass.isNullOrBlank() &&
    applicationFlags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

internal enum class MiuiServiceConnectionState(val canStart: Boolean = false) {
    IDLE(canStart = true), CONNECTING, CONNECTED, RELEASED
}

/**
 * MIUI framework fields are always probed directly. OEM/API-specific failures are handled by
 * the individual reflective calls, never by suppressing the entire vendor API surface.
 */
internal fun shouldReadOptionalMiuiMessageFields(): Boolean = true
