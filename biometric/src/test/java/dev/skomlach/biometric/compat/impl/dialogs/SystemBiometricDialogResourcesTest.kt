package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SystemBiometricDialogResourcesTest {
    private class TrackedContext(base: Context) : ContextWrapper(base) {
        var windowRequests = 0

        override fun getSystemService(name: String): Any? {
            if (name == Context.WINDOW_SERVICE) windowRequests++
            return super.getSystemService(name)
        }
    }

    @Test
    fun applicationPrefetchAndCacheLookupNeverRequestAWindow() {
        val app = RuntimeEnvironment.getApplication()
        val config = Configuration(app.resources.configuration).apply {
            smallestScreenWidthDp = 390
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }
        val context = TrackedContext(app.createConfigurationContext(config))
        val key = SystemBiometricDialogResources.configurationKey(context)
        SystemBiometricDialogResources.warmUp(context)
        SystemBiometricDialogResources.cached(context)
        assertEquals(0, context.windowRequests)
        assertNull(nativePromptDisplayRotation(context))
        assertTrue(key.contains("|390|true|"))
    }

    @Test
    @Config(sdk = [29, 35])
    fun themedActivityStillUsesItsDisplayAndSharesTheHostCacheKey() {
        // By default Robolectric attaches the application context to every Activity.
        val property = "robolectric.createActivityContexts"
        val previous = System.setProperty(property, "true")
        val host = try {
            Robolectric.buildActivity(Activity::class.java).setup()
        } finally {
            if (previous == null) System.clearProperty(property) else System.setProperty(property, previous)
        }
        try {
            val activity = host.get()
            val themed = TrackedContext(ContextThemeWrapper(activity, android.R.style.Theme_Material))
            assertNotNull(nativePromptDisplayRotation(themed))
            assertTrue(themed.windowRequests > 0)
            assertEquals(
                SystemBiometricDialogResources.configurationKey(activity),
                SystemBiometricDialogResources.configurationKey(themed)
            )
        } finally {
            host.pause().stop().destroy()
        }
    }
}
