package dev.skomlach.common.permissionui.notification

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import dev.skomlach.common.permissionui.SettingsLauncher
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class SettingsLauncherTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun opensOnlyTheRequestedChannel() {
        val intents = mutableListOf<Intent>()
        assertTrue(SettingsLauncher.notifications(app, "finger", "") { intents.add(it) })
        val intent = intents.single()
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(app.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("finger", intent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Test fun missingChannelFallsBackToAppWithoutLeakingTheChannelId() {
        val intents = mutableListOf<Intent>()
        assertTrue(SettingsLauncher.notifications(app, "finger", "6.0") {
            intents.add(it)
            if (intents.size == 1) throw ActivityNotFoundException()
        })
        assertEquals(listOf(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
            intents.map { it.action })
        assertFalse(intents.last().hasExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Test fun oneUiAndGeneralRequestsGoDirectlyToAppSettings() {
        for ((id, version) in listOf("finger" to "6.1", null to "", "" to "6.0")) {
            val intents = mutableListOf<Intent>()
            assertTrue(SettingsLauncher.notifications(app, id, version) { intents.add(it) })
            assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intents.single().action)
            assertEquals(app.packageName, intents.single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
        }
    }

    @Test @Config(sdk = [24])
    fun preChannelsUsesLegacyPackageAndUid() {
        val intents = mutableListOf<Intent>()
        assertTrue(SettingsLauncher.notifications(app, "finger", "") { intents.add(it) })
        assertEquals("android.settings.APP_NOTIFICATION_SETTINGS", intents.single().action)
        assertEquals(app.packageName, intents.single().getStringExtra("app_package"))
        assertEquals(app.applicationInfo.uid, intents.single().getIntExtra("app_uid", -1))
    }

    @Test fun invalidLauncherStopsWithoutStartingAnotherScreen() {
        var attempts = 0
        assertFalse(SettingsLauncher.privacy {
            attempts++
            throw IllegalStateException("Launcher no longer registered")
        })
        assertEquals(1, attempts)
    }

    @Test fun privacyTriesTheSpecificScreenBeforeGeneralSettings() {
        val actions = mutableListOf<String?>()
        assertTrue(SettingsLauncher.privacy {
            actions.add(it.action)
            if (actions.size == 1) throw SecurityException()
        })
        assertEquals(listOf(Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_SETTINGS), actions)
        assertFalse(SettingsLauncher.privacy { throw ActivityNotFoundException() })
        assertFalse(SettingsLauncher.notifications(app, "finger", "") { throw SecurityException() })
    }
}
