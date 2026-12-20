package dev.skomlach.biometric.compat

import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.provider.Settings
import android.security.keystore.StrongBoxUnavailableException
import androidx.startup.AppInitializer
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.skomlach.biometric.compat.crypto.KeyFailure
import dev.skomlach.biometric.compat.crypto.keyFailure
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.contextprovider.AndroidContextInitializer
import dev.skomlach.common.misc.LocaleHelper
import dev.skomlach.common.permissionui.SettingsLauncher
import org.junit.Assert.*
import org.junit.Test

class LibraryCompatibilityTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun startupAndResourcesSurviveRepeatedAttach() {
        val app = context.applicationContext
        assertTrue(AppInitializer.getInstance(app).isEagerlyInitialized(AndroidContextInitializer::class.java))
        assertSame(app, AndroidContext.appInstance)
        val assets = app.assets
        repeat(2) { LocaleHelper.onAttach(app) }
        assets.open("devices/THIRD_PARTY_NOTICES.md").use { assertTrue(it.read() >= 0) }
    }

    @Test fun unavailablePrivacyScreenFallsBackOnce() {
        val actions = mutableListOf<String?>()
        assertTrue(SettingsLauncher.privacy {
            actions.add(it.action)
            if (it.action == Settings.ACTION_PRIVACY_SETTINGS) throw ActivityNotFoundException()
        })
        assertEquals(listOf(Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_SETTINGS), actions)
    }

    @Test @SdkSuppress(minSdkVersion = 28)
    fun wrappedStrongBoxOutagePreservesTheFailureType() {
        val error = java.security.ProviderException(StrongBoxUnavailableException())
        assertEquals(KeyFailure.STRONGBOX_UNAVAILABLE, keyFailure(error))
    }

    @Suppress("DEPRECATION")
    @Test fun packagedLibraryDoesNotRequireAutofocus() {
        val features = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_CONFIGURATIONS)
            .reqFeatures.orEmpty()
        for (name in listOf(PackageManager.FEATURE_CAMERA, PackageManager.FEATURE_CAMERA_AUTOFOCUS)) {
            val feature = features.single { it.name == name }
            assertEquals(0, feature.flags and android.content.pm.FeatureInfo.FLAG_REQUIRED)
        }
    }
}
