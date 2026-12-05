package dev.skomlach.biometric.app

import android.app.Application
import android.content.pm.ApplicationInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class)
class AppNetworkSecurityConfigTest {
    @Test
    fun mergedAppConfigurationDeniesCleartextTraffic() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(app.applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0)
        val cleartextPolicies = mutableListOf<Boolean>()
        app.resources.getXml(R.xml.network_security_config).use { config ->
            while (config.next() != XmlPullParser.END_DOCUMENT) {
                if (config.eventType == XmlPullParser.START_TAG && config.name == "base-config") {
                    cleartextPolicies += config.getAttributeBooleanValue(null, "cleartextTrafficPermitted", true)
                }
            }
        }
        assertTrue(cleartextPolicies == listOf(false))
    }
}
