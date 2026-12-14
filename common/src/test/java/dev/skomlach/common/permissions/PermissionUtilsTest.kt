package dev.skomlach.common.permissions

import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.os.Process
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PermissionUtilsTest {
    private val context get() = AndroidContext.appContext
    private val permissions = PermissionUtils.INSTANCE

    @Test
    fun revokedSpecialPermissionsTakeEffectWithoutWaitingForWatchers() {
        val ops = shadowOf(context.getSystemService(AppOpsManager::class.java))
        fun setMode(mode: Int) {
            for (op in listOf(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, AppOpsManager.OPSTR_GET_USAGE_STATS)) {
                ops.setMode(op, Process.myUid(), context.packageName, mode)
            }
        }
        setMode(AppOpsManager.MODE_ALLOWED)
        assertTrue(permissions.isAllowedOverlayPermission)
        assertTrue(permissions.isAllowedPermissionForUsageStat)
        setMode(AppOpsManager.MODE_IGNORED)
        assertFalse(permissions.isAllowedOverlayPermission)
        assertFalse(permissions.isAllowedPermissionForUsageStat)
        setMode(AppOpsManager.MODE_ALLOWED)
        assertTrue(permissions.isAllowedOverlayPermission)
        assertTrue(permissions.isAllowedPermissionForUsageStat)
    }

    @Test
    fun onlyDefaultOverlayModeUsesThePlatformFallback() {
        val ops = shadowOf(context.getSystemService(AppOpsManager::class.java))
        fun setMode(mode: Int) {
            ops.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), context.packageName, mode)
        }
        setMode(AppOpsManager.MODE_DEFAULT)
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(permissions.isAllowedOverlayPermission)
        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(permissions.isAllowedOverlayPermission)
        setMode(AppOpsManager.MODE_IGNORED)
        assertFalse(permissions.isAllowedOverlayPermission)
    }

    @Test
    fun channelRequiresBothUnblockedGroupAndPositiveImportance() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val blocked = NotificationChannelGroup("blocked", "blocked")
        NotificationChannelGroup::class.java.getMethod("setBlocked", Boolean::class.javaPrimitiveType)
            .invoke(blocked, true)
        manager.createNotificationChannelGroup(blocked)
        manager.createNotificationChannelGroup(NotificationChannelGroup("open", "open"))
        fun allowed(groupId: String?, importance: Int): Boolean {
            val id = "channel-$groupId-$importance"
            manager.createNotificationChannel(NotificationChannel(id, id, importance).apply { group = groupId })
            return permissions.isAllowedNotificationsChannelPermission(id)
        }
        assertFalse(allowed("blocked", NotificationManager.IMPORTANCE_DEFAULT))
        assertFalse(allowed("blocked", NotificationManager.IMPORTANCE_NONE))
        for (group in listOf("open", null)) {
            assertTrue(allowed(group, NotificationManager.IMPORTANCE_DEFAULT))
            assertFalse(allowed(group, NotificationManager.IMPORTANCE_NONE))
        }
    }
}
