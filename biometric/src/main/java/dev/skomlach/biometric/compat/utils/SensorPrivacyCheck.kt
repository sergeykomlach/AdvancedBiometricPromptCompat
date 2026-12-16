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

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.Process
import android.os.UserManager
import androidx.annotation.RestrictTo
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import java.util.concurrent.atomic.AtomicInteger

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal enum class SensorAccess(val blocked: Boolean = false) {
    NO_BLOCK_REPORTED, UNKNOWN, PERMISSION_REQUIRED, FOREGROUND_REQUIRED, BUSY, UNAVAILABLE,
    POLICY(true), APP_OP_DENIED(true), DISABLED(true), MUTED(true), SILENCED(true);

    val unavailable: Boolean
        get() = blocked || this == UNAVAILABLE

    val preventsCapture: Boolean
        get() = unavailable || this == PERMISSION_REQUIRED || this == FOREGROUND_REQUIRED
}

/** Passive queries never note an operation. Neither check opens a camera or starts recording. */
object SensorPrivacyCheck {
    const val CHECK_TIMEOUT = 500L

    private val selfCamUse = AtomicInteger(0)
    fun notifySelfCameraOpened() = selfCamUse.incrementAndGet()
    fun notifySelfCameraClosed() {
        selfCamUse.updateAndGet { count -> (count - 1).coerceAtLeast(0) }
    }

    fun isCameraInUse(): Boolean = selfCamUse.get() == 0 && cameraServiceAccess() == SensorAccess.BUSY

    fun isCameraBlocked(): Boolean = cameraAccess().blocked || cameraServiceAccess() == SensorAccess.DISABLED

    // A disconnected camera can reappear. Don't cache the absence or call it a privacy toggle.
    @JvmSynthetic
    internal fun isCameraUnavailable(includeBusy: Boolean = false): Boolean {
        val access = cameraAvailability(includeBusy)
        return access.unavailable || access == SensorAccess.BUSY
    }

    @JvmSynthetic
    internal fun cameraAvailability(includeBusy: Boolean = false): SensorAccess {
        val access = cameraAccess()
        if (access.blocked) return access
        val service = cameraServiceAccess()
        return when {
            service == SensorAccess.DISABLED -> service
            includeBusy && service == SensorAccess.BUSY && selfCamUse.get() == 0 -> service
            access.preventsCapture -> access
            service == SensorAccess.UNAVAILABLE -> service
            else -> access
        }
    }

    @JvmSynthetic
    internal fun cameraAccess(): SensorAccess {
        if (read { appContext.getSystemService(DevicePolicyManager::class.java)?.getCameraDisabled(null) } == true) {
            return SensorAccess.POLICY
        }
        return appAccess(Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA)
    }

    /** Recheck an already admitted capture without re-enumerating camera hardware. */
    @JvmSynthetic
    @JvmName("isCameraCaptureBlocked")
    internal fun isCameraCaptureBlocked(): Boolean = cameraAccess().preventsCapture

    @JvmSynthetic
    @JvmName("isMicrophoneBlocked")
    internal fun isMicrophoneBlocked(): Boolean = microphoneAccess().blocked

    /** Concurrent capture can silence just this recorder even when the global microphone is on. */
    @JvmSynthetic
    @JvmName("isRecordingBlocked")
    internal fun isRecordingBlocked(recorder: AudioRecord?): Boolean = microphoneAccess(recorder).preventsCapture

    @JvmSynthetic
    internal fun microphoneAccess(recorder: AudioRecord? = null): SensorAccess {
        if (read { appContext.getSystemService(AudioManager::class.java)?.isMicrophoneMute } == true) {
            return SensorAccess.MUTED
        }
        val restricted = read {
            val users = appContext.getSystemService(UserManager::class.java) ?: return@read false
            users.hasUserRestriction(UserManager.DISALLOW_UNMUTE_MICROPHONE) &&
                    (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !users.isManagedProfile)
        }
        if (restricted == true) return SensorAccess.POLICY

        if (recorder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            read { recorder.activeRecordingConfiguration?.isClientSilenced } == true
        ) return SensorAccess.SILENCED

        // AudioService can mask a privacy-toggle mute from isMicrophoneMute.
        return appAccess(Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO)
    }

    private fun cameraServiceAccess(): SensorAccess {
        val manager = read { appContext.getSystemService(CameraManager::class.java) } ?: return SensorAccess.UNKNOWN
        return try {
            val ids = manager.cameraIdList
            if (ids.isEmpty()) return SensorAccess.UNAVAILABLE
            // A broken or disconnected auxiliary camera must not veto a working front camera.
            var failure: SensorAccess? = null
            for (id in ids) {
                val status = try {
                    manager.getCameraCharacteristics(id)
                    // The provider validates the actual lens and receives any open-time errors.
                    return SensorAccess.NO_BLOCK_REPORTED
                } catch (error: CameraAccessException) {
                    error.access()
                } catch (_: IllegalArgumentException) {
                    // An external camera can disappear after cameraIdList was read.
                    SensorAccess.UNAVAILABLE
                } catch (_: RuntimeException) {
                    SensorAccess.UNKNOWN
                }
                failure = if (failure == null || failure == status) status else SensorAccess.UNKNOWN
            }
            failure ?: SensorAccess.UNKNOWN
        } catch (e: CameraAccessException) {
            e.access()
        } catch (_: RuntimeException) {
            SensorAccess.UNKNOWN
        }
    }

    private fun CameraAccessException.access(): SensorAccess = when (reason) {
        CameraAccessException.CAMERA_DISABLED -> SensorAccess.DISABLED
        CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE -> SensorAccess.BUSY
        CameraAccessException.CAMERA_DISCONNECTED -> SensorAccess.UNAVAILABLE
        else -> SensorAccess.UNKNOWN
    }

    private fun appAccess(permission: String, op: String): SensorAccess {
        val context = read { appContext } ?: return SensorAccess.UNKNOWN
        if (read { context.packageManager.isPermissionRevokedByPolicy(permission, context.packageName) } == true) {
            return SensorAccess.POLICY
        }
        // An unrequested runtime permission often has an ignored AppOp. Keep the first prompt reachable.
        val granted = read { context.checkSelfPermission(permission) } ?: return SensorAccess.UNKNOWN
        if (granted != PackageManager.PERMISSION_GRANTED) return SensorAccess.PERMISSION_REQUIRED
        val ops = read { context.getSystemService(AppOpsManager::class.java) } ?: return SensorAccess.UNKNOWN
        val uid = Process.myUid()
        val pkg = context.packageName
        // Re-read on every pass, including immediately before capture. A probe must not
        // record a sensor use in AppOps or trigger the system privacy reminder.
        val mode = read {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                ops.checkOpNoThrow(op, uid, pkg, context.attributionTag)
            } else {
                ops.checkOpNoThrow(op, uid, pkg)
            }
        }
        if (mode == AppOpsManager.MODE_IGNORED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // A foreground-only grant evaluated while backgrounded is not a sensor mute.
            val raw = read {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    ops.checkOpRawNoThrow(op, uid, pkg, context.attributionTag)
                } else {
                    @Suppress("DEPRECATION")
                    ops.unsafeCheckOpRawNoThrow(op, uid, pkg)
                }
            }
            if (raw == AppOpsManager.MODE_FOREGROUND) return SensorAccess.FOREGROUND_REQUIRED
        }
        return when (mode) {
            AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> SensorAccess.APP_OP_DENIED
            AppOpsManager.MODE_ALLOWED -> SensorAccess.NO_BLOCK_REPORTED
            else -> SensorAccess.UNKNOWN
        }
    }

    // OEM services may independently fail. Never turn an unreadable setting into a permission grant.
    private inline fun <T> read(query: () -> T): T? = try {
        query()
    } catch (_: RuntimeException) {
        null
    }
}
