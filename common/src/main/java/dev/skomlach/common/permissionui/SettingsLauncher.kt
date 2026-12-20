package dev.skomlach.common.permissionui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RestrictTo
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.permissionui.notification.shouldIncludeNotificationChannelId

/** Package visibility may hide an activity from queries even when Android can launch it. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object SettingsLauncher {
    fun privacy(launch: (Intent) -> Unit): Boolean =
        launchFirst(launch, Intent(Settings.ACTION_PRIVACY_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    internal fun notifications(
        context: Context,
        channelId: String?,
        oneUiVersion: String,
        launch: (Intent) -> Unit
    ): Boolean {
        val pkg = context.packageName
        val channel = if (Build.VERSION.SDK_INT >= 26 && !channelId.isNullOrBlank() &&
            shouldIncludeNotificationChannelId(oneUiVersion)
        ) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        } else null
        // API 24–25 OEM settings accept the same action with the legacy extras below.
        @SuppressLint("InlinedApi")
        val app = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra("app_package", pkg)
            .putExtra("app_uid", context.applicationInfo.uid)
        if (Build.VERSION.SDK_INT >= 26) app.putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
        return launchFirst(
            launch, channel, app,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)),
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        )
    }

    private fun launchFirst(launch: (Intent) -> Unit, vararg screens: Intent?): Boolean {
        for (screen in screens) {
            if (screen == null) continue
            try {
                launch(screen)
                return true
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            } catch (error: RuntimeException) {
                // A detached launcher cannot safely accept another attempt.
                LogCat.logException(error)
                return false
            }
        }
        return false
    }
}
