/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project: https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

package dev.skomlach.common.permissions

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build.VERSION
import android.os.Process
import android.provider.Settings
import androidx.collection.LruCache
import androidx.core.app.AppOpsManagerCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import dev.skomlach.common.logging.LogCat.logError
import dev.skomlach.common.logging.LogCat.logException
import dev.skomlach.common.misc.Utils

class PermissionUtils internal constructor() {

    companion object {
        private val permissionDefinitions = LruCache<String, PermissionInfo>(32)

        @JvmField
        var INSTANCE = PermissionUtils()
    }

    /**
     * Checks all given permissions have been granted.
     *
     * @param grantResults results
     * @return returns true if all permissions have been granted.
     */
    fun verifyPermissions(vararg grantResults: Int): Boolean {
        if (grantResults.isEmpty()) {
            return false
        }
        for (result: Int in grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) {
                return false
            }
        }
        return true
    }

    fun isEnabledDontKeepActivities(context: Context): Boolean {
        try {
            return Settings.System.getInt(
                appContext.contentResolver,
                Settings.System.ALWAYS_FINISH_ACTIVITIES,
                0
            ) != 0 || (Settings.Global.getInt(
                appContext.contentResolver,
                Settings.Global.ALWAYS_FINISH_ACTIVITIES,
                0
            ) != 0)
        } catch (e: Throwable) {
            logException(e)
        }
        return false
    }

    /**
     * Returns true if the Activity or Fragment has access to all given permissions.
     *
     * @param permissions permission list
     * @return returns true if the Activity or Fragment has access to all given permissions.
     */
    fun hasSelfPermissions(permissions: List<String>): Boolean {
        return hasSelfPermissions(*permissions.toTypedArray())
    }

    fun hasSelfPermissions(vararg permissions: String): Boolean {
        for (permission: String in permissions) {
            //always granted for Android 12+
            if (Utils.isAtLeastT &&
                (permission == Manifest.permission.WRITE_EXTERNAL_STORAGE ||
                    permission == Manifest.permission.READ_EXTERNAL_STORAGE)
            )
                continue
            if (permission != Manifest.permission.SYSTEM_ALERT_WINDOW &&
                permission != Manifest.permission.PACKAGE_USAGE_STATS &&
                !isPermissionExistsInTheSystem(permission)
            ) {
                continue
            }
            if (!isPermissionGranted(permission)) {
                return false
            }
        }
        return true
    }

    private fun isPermissionExistsInTheSystem(permission: String): Boolean {
        return try {
            getPermissionDefinition(permission)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (error: Exception) {
            logException(error)
            true // On an unexpected lookup failure still require the actual grant.
        }
    }

    private fun getPermissionDefinition(permission: String): PermissionInfo =
        permissionDefinitions.get(permission) ?: appContext.packageManager.getPermissionInfo(permission, 0)
            .also { permissionDefinitions.put(permission, it) }

    /**
     * Determine whether the app has the given permission *as a manifest/runtime permission*.
     *
     * IMPORTANT:
     * - For NORMAL permissions we rely on ContextCompat.checkSelfPermission().
     * - For DANGEROUS runtime permissions we rely ONLY on the runtime grant state.
     *   (Do NOT mix in AppOps here, otherwise privacy toggles / device policy may incorrectly look like
     *   "permission not granted".)
     * - For APPOP-only permissions (protection flag APPOP) we rely on AppOps.
     */
    private fun isPermissionGranted(permission: String): Boolean {
        // Default fallback
        fun runtimeGranted(): Boolean = ContextCompat.checkSelfPermission(
            appContext,
            permission
        ) == PermissionChecker.PERMISSION_GRANTED

        try {
            // Read every time. Revocation can precede any watcher notification.
            val specialOp = when (permission) {
                Manifest.permission.SYSTEM_ALERT_WINDOW -> AppOpCompatConstants.OPSTR_SYSTEM_ALERT_WINDOW
                Manifest.permission.PACKAGE_USAGE_STATS -> AppOpCompatConstants.OPSTR_GET_USAGE_STATS
                else -> null
            }
            val permissionToOp = specialOp ?: AppOpCompatConstants.getAppOpFromPermission(permission)

            // No associated app-op => treat as normal permission.
            if (permissionToOp.isNullOrEmpty()) {
                val granted = runtimeGranted()
                logError("PermissionUtils.isPermissionGranted - normal permission - $permission - $granted")
                return granted
            }

            // APPOP-only permission: check AppOps (maybe denied even if no runtime prompt exists).
            if (specialOp != null || isAppOpPermission(permission)) {
                return when (getAppOpModeCompat(permissionToOp)) {
                    AppOpsManager.MODE_ALLOWED -> true
                    AppOpsManager.MODE_DEFAULT -> when (permission) {
                        Manifest.permission.SYSTEM_ALERT_WINDOW -> Settings.canDrawOverlays(appContext)
                        Manifest.permission.PACKAGE_USAGE_STATS -> runtimeGranted()
                        else -> false
                    }
                    else -> false
                }
            }

            // Dangerous/runtime permission: rely ONLY on runtime grant state.
            // AppOps for CAMERA/MIC/LOCATION may be impacted by privacy toggles, enterprise policy, OEM managers, etc.
            val granted = runtimeGranted()
            logError("PermissionUtils.isPermissionGranted - dangerous permission - $permission - $permissionToOp - $granted")
            return granted
        } catch (error: Exception) {
            logException(error)
            return false
        }
    }

    /**
     * Returns the current AppOps mode for the provided op name (e.g. "android:camera").
     *
     * This is intentionally separated from isPermissionGranted() so callers can explicitly decide
     * whether they want to interpret AppOps as "operationally blocked" (privacy toggle / policy / OEM),
     * rather than "permission not granted".
     */
    internal fun getAppOpModeCompat(appOp: String): Int {
        return appOpPermissionsCheck(
            appOp,
            Process.myUid(),
            appContext.packageName
        )
    }

    private fun isAppOpPermission(manifestPermission: String): Boolean {
        try {
            val info = getPermissionDefinition(manifestPermission)
            logError("PermissionUtils.isAppOpPermission - $manifestPermission $info")
            //https://developer.android.com/reference/android/content/pm/PermissionInfo.html#getProtection()
            return if (VERSION.SDK_INT >= 28) {
                (info.protection and PermissionInfo.PROTECTION_FLAG_APPOP) != 0 || (info.protectionLevel and PermissionInfo.PROTECTION_FLAG_APPOP) != 0
            } else {
                VERSION.SDK_INT >= 21 && (info.protectionLevel and PermissionInfo.PROTECTION_FLAG_APPOP) != 0
            }
        } catch (e: Throwable) {
            logException(e)
        }
        return false
    }

    fun getPermissions(targetPermissionsKes: List<String?>): HashMap<String, String> {
        if (targetPermissionsKes.isEmpty()) {
            throw RuntimeException("Provide at least one permission string")
        }
        val permissionsList = HashMap<String, String>()
        try {
            val manifestPermissions = appContext.packageManager.getPackageInfo(
                appContext.packageName,
                PackageManager.GET_PERMISSIONS
            ).requestedPermissions ?: emptyArray()
            for (manifestPermission: String in manifestPermissions) try {
                if (!targetPermissionsKes.contains(manifestPermission)) continue
                val info = appContext.packageManager.getPermissionInfo(
                    manifestPermission,
                    PackageManager.GET_META_DATA
                )
                logError("PermissionUtils.getPermissions: " + manifestPermission + " " + (if (VERSION.SDK_INT >= 28) info.protection else info.protectionLevel))
                //https://developer.android.com/reference/android/content/pm/PermissionInfo.html#getProtection()
                if (VERSION.SDK_INT >= 28) {
                    if (info.protection == PermissionInfo.PROTECTION_NORMAL || info.protectionLevel == PermissionInfo.PROTECTION_NORMAL) continue
                } else if (info.protectionLevel == PermissionInfo.PROTECTION_NORMAL) continue
                if (hasSelfPermissions(manifestPermission)) {
                    continue
                }
                val permName = info.loadLabel(appContext.packageManager).toString()
                permissionsList[manifestPermission] = permName
            } catch (_: Throwable) {
            }
        } catch (e: Throwable) {
            logException(e)
        }
        return permissionsList
    }

    //Notification permissions
    val isAllowedNotificationsPermission: Boolean
        get() = if (Utils.isAtLeastT)
            hasSelfPermissions("android.permission.POST_NOTIFICATIONS") && NotificationManagerCompat.from(
                appContext
            ).areNotificationsEnabled()
        else
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()

    //Notification channel permissions
    fun isAllowedNotificationsChannelPermission(channelId: String?): Boolean {
        if (VERSION.SDK_INT < 26) {
            return true
        }
        return try {
            val notificationManager = appContext.getSystemService(
                NotificationManager::class.java
            )

            val notificationChannel =
                notificationManager.getNotificationChannel(channelId) ?: return true

            if (notificationChannel.importance == NotificationManager.IMPORTANCE_NONE) return false
            val groupId = notificationChannel.group
            VERSION.SDK_INT < 28 || groupId == null ||
                notificationManager.getNotificationChannelGroup(groupId)?.isBlocked != true
        } catch (e: Throwable) {
            logException(e)
            false
        }
    }

    val isAllowedOverlayPermission: Boolean
        get() = isPermissionGranted(Manifest.permission.SYSTEM_ALERT_WINDOW)

    val isAllowedPermissionForUsageStat: Boolean
        get() = isPermissionGranted(Manifest.permission.PACKAGE_USAGE_STATS)

    fun appOpPermissionsCheck(opCode: String, uid: Int, pkg: String): Int {
        return try {
            val manager =
                appContext.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            manager.checkOpNoThrow(opCode, uid, pkg)
        } catch (e: Exception) {
            AppOpsManagerCompat.checkOrNoteProxyOp(
                appContext,
                Process.myUid(),
                opCode,
                appContext.packageName
            )
        }
    }
}
