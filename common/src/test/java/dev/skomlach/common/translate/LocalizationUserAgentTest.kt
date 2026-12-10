package dev.skomlach.common.translate

import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LocalizationUserAgentTest {
    @Test fun readingProfilesBeforeMetadataRefreshUsesTheBundledVersion() {
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { versionName = "158.0.8115.6" })

        val agents = LocalizationHelper.agents
        assertEquals(3, agents.toSet().size)
        assertTrue(agents.all { "Chrome/159.0.0.0 " in it })
    }

    @Test fun remoteVersionWinsAndConcurrentRefreshesShareTheDownload() {
        val pending = ArrayDeque<Runnable>()
        var now = 0L
        var metadata: String? = """{"releases":[{"version":"160.0.8195.19"}]}"""
        val version = ChromeUserAgentVersion(
            downloadMetadata = { metadata },
            webViewVersion = { error("WebView must not be read with a verified remote version") },
            executor = Executor { pending.addLast(it) },
            nowMillis = { now }
        )

        version.refreshIfDue()
        version.refreshIfDue()
        assertEquals(1, pending.size)
        assertEquals("159", version.major)
        pending.removeFirst().run()
        assertEquals("160", version.major)

        now += TimeUnit.HOURS.toMillis(23)
        version.refreshIfDue()
        assertTrue(pending.isEmpty())

        now += TimeUnit.HOURS.toMillis(1)
        metadata = null
        version.refreshIfDue()
        pending.removeFirst().run()
        assertEquals("160", version.major)
    }

    @Test fun invalidMetadataUsesWebViewUntilTheNextSuccessfulRefresh() {
        var now = 0L
        var metadata = """{"releases":[{"version":"160.0.8195.19\r\nUnexpected: header"}]}"""
        var fallbackReads = 0
        val version = ChromeUserAgentVersion(
            downloadMetadata = { metadata },
            webViewVersion = {
                fallbackReads++
                "158.0.8115.6"
            },
            executor = Executor { it.run() },
            nowMillis = { now }
        )

        version.refreshIfDue()
        assertEquals("158", version.major)
        assertEquals(1, fallbackReads)

        metadata = """{"releases":[{"version":"161.0.8207.0"}]}"""
        version.refreshIfDue()
        assertEquals("158", version.major)
        now += TimeUnit.MINUTES.toMillis(15)
        version.refreshIfDue()
        assertEquals("161", version.major)
        assertEquals(1, fallbackReads)
    }

    @Test fun unavailableMetadataAndMissingOrMalformedWebViewUseTheBundledVersion() {
        for (installedVersion in listOf(null, "158.0.8115.6\r\nUnexpected: header")) {
            val version = ChromeUserAgentVersion(
                downloadMetadata = { "not a JSON document" },
                webViewVersion = { installedVersion },
                executor = Executor { it.run() },
                nowMillis = { 0L }
            )
            version.refreshIfDue()
            assertEquals("159", version.major)
        }
    }
}
