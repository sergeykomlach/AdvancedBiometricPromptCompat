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

package dev.skomlach.biometric.compat.utils.notification

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.Utils
import dev.skomlach.common.permissions.PermissionUtils
import dev.skomlach.common.translate.LocalizationHelper


object BiometricNotificationManager {

    const val CHANNEL_ID = "biometric"
    private val schedule = BiometricNotificationSchedule(
        ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks
    )

    @SuppressLint("StaticFieldLeak")
    private val notificationCompat = NotificationManagerCompat.from(appContext)


    fun initNotificationsPreferences() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                var notificationChannel = notificationCompat.getNotificationChannel(CHANNEL_ID)
                if (notificationChannel == null) {
                    notificationChannel = NotificationChannel(
                        CHANNEL_ID,
                        LocalizationHelper.getLocalizedString(
                            appContext,
                            R.string.biometriccompat_channel_id
                        ),
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                    notificationChannel.setShowBadge(false)
                    notificationCompat.createNotificationChannel(notificationChannel)
                }
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
        }
    }

    fun showNotification(builder: BiometricPromptCompat.Builder) = showNotification(builder) { true }

    internal fun showNotification(
        builder: BiometricPromptCompat.Builder,
        isActive: () -> Boolean
    ) {
        BiometricLoggerImpl.d("BiometricNotificationManager", "showNotification")
        if (!isActive()) return
        initNotificationsPreferences()
        dismissAll()
        val types = runCatching { builder.getAllAvailableTypes() }.getOrElse {
            BiometricLoggerImpl.e(it)
            return
        }
        val repeatDelay = if (builder.getMultiWindowSupport().isInMultiWindow) {
            appContext.resources.getInteger(android.R.integer.config_longAnimTime).toLong()
        } else null
        schedule.start(types, repeatDelay, isActive) { type ->
            try {
                val clickIntent = Intent()
                val notif = NotificationCompat.Builder(appContext, CHANNEL_ID)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setLocalOnly(true)
                    .setContentTitle(builder.getTitle())
                    .setContentText(builder.getDescription())
                    .setDeleteIntent(
                        PendingIntent.getBroadcast(
                            appContext,
                            2,
                            clickIntent,
                            //Targeting U+ (version 34 and above) disallows creating or retrieving
                            // a PendingIntent with FLAG_MUTABLE, an implicit Intent within and
                            // without FLAG_NO_CREATE and FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT for
                            // security reasons. To retrieve an already existing PendingIntent,
                            // use FLAG_NO_CREATE, however, to create a new PendingIntent with an implicit Intent use FLAG_IMMUTABLE.
                            if (Utils.isAtLeastS) PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_CANCEL_CURRENT
                        )
                    )
                    .setSmallIcon(type.iconId).build()

                if (canPostNotification()) {
                    try {
                        notificationCompat.notify(type.hashCode(), notif)
                        BiometricLoggerImpl.d("BiometricNotificationManager", "Notification posted")
                    } catch (e: SecurityException) {
                        BiometricLoggerImpl.e(e)
                    }
                } else
                    BiometricLoggerImpl.d(
                        "BiometricNotificationManager",
                        "Notifications not allowed"
                    )
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
        }
    }

    fun dismissAll() {
        schedule.cancelAll()

        try {
            for (type in BiometricType.entries) {
                try {
                    notificationCompat.cancel(type.hashCode())
                } catch (e: Throwable) {
                    BiometricLoggerImpl.e(e)
                }
            }
        } catch (e: Throwable) {
            BiometricLoggerImpl.e(e)
        }
    }

    fun dismiss(type: BiometricType?) {
        if (type == null) return
        schedule.cancel(type)
        try {
            notificationCompat.cancel(type.hashCode())
        } catch (e: Throwable) {
            BiometricLoggerImpl.e(e)
        }
    }

    private fun canPostNotification(): Boolean {
        return PermissionUtils.INSTANCE.isAllowedNotificationsPermission &&
                PermissionUtils.INSTANCE.isAllowedNotificationsChannelPermission(CHANNEL_ID)
    }
}

/** Both the initial post and the multi-window repeat belong to the same request. */
internal class BiometricNotificationSchedule(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit
) {
    private var pending: Runnable? = null
    private val remaining = mutableSetOf<BiometricType>()

    @Synchronized
    fun start(
        types: Set<BiometricType>,
        repeatDelay: Long?,
        isActive: () -> Boolean,
        publish: (BiometricType) -> Unit
    ) {
        cancelAll()
        if (types.isEmpty()) return
        remaining.addAll(types)
        val task = object : Runnable {
            private var repeat = repeatDelay != null

            override fun run() {
                synchronized(this@BiometricNotificationSchedule) {
                    if (pending !== this) return
                    for (type in remaining.toList()) {
                        if (pending !== this) return
                        if (!isActive()) {
                            cancelAll()
                            return
                        }
                        if (type in remaining) publish(type)
                    }
                    if (pending !== this) return
                    if (!repeat) cancelAll()
                    repeat = false
                }
            }
        }
        pending = task
        post(task, 0L)
        if (repeatDelay != null) post(task, repeatDelay)
    }

    @Synchronized
    fun cancel(type: BiometricType) {
        if (remaining.remove(type) && remaining.isEmpty()) cancelAll()
    }

    @Synchronized
    fun cancelAll() {
        val task = pending ?: return
        pending = null
        remaining.clear()
        remove(task)
    }
}
