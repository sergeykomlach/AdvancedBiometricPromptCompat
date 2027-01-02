package dev.skomlach.common.translate

import android.content.pm.PackageInfo
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LocalizationUserAgentTest {
    @Before @After
    fun clearVersionCache() {
        SharedPreferenceProvider.getPreferences("ChromeUserAgentVersion").edit().clear().commit()
    }

    @Test fun anUndatedVersionIsAvailableInMemoryWithoutPersistingLocalTime() {
        val resolver = ChromeUserAgentVersion(
            downloadMetadata = { """{"releases":[{"version":"160.0.8195.19"}]}""" },
            executor = Executor { it.run() },
            serverTimeMillis = { null }
        )
        assertTrue("Chrome/160.0.0.0 " in resolver.agentForRequest(0))
        assertFalse(SharedPreferenceProvider.getPreferences("ChromeUserAgentVersion").contains("updated_at"))
    }

    @Test fun newProcessUsesLastVerifiedReleaseBeforeSendingAnyRequest() {
        var downloads = 0
        fun newInstance() = ChromeUserAgentVersion(
            downloadMetadata = {
                downloads++
                """{"releases":[{"version":"160.0.8195.19","fraction":0.005}]}"""
            },
            webViewVersion = { error("WebView must not replace a verified version") },
            executor = Executor { it.run() },
            nowMillis = { 0L },
            serverTimeMillis = { 1_900_000_000_000L }
        )

        assertTrue("Chrome/160.0.0.0 " in newInstance().agentForRequest(0))
        val cache = SharedPreferenceProvider.getPreferences("ChromeUserAgentVersion")
        assertEquals(160, cache.getInt("major", 0))
        assertTrue(cache.getLong("updated_at", 0L) > 0L)
        val restarted = newInstance()
        assertTrue("Chrome/160.0.0.0 " in restarted.agentForRequest(0))
        assertTrue(restarted.agents.all { "Chrome/160.0.0.0 " in it })
        assertEquals(1, downloads)
    }

    @Test fun allFourColdRequestsShareMetadataWithoutStarvingTheLookup() {
        val callers = Executors.newFixedThreadPool(4)
        val started = CountDownLatch(4)
        val downloads = AtomicInteger()
        val version = ChromeUserAgentVersion(
            downloadMetadata = {
                downloads.incrementAndGet()
                WebFetchDeadline.runMetadata { """{"releases":[{"version":"160.0.8195.19"}]}""" }
            },
            webViewVersion = { null }
        )
        try {
            val headers = List(4) {
                callers.submit<String?> {
                    WebFetchDeadline.run { deadline ->
                        started.countDown()
                        check(started.await(5, TimeUnit.SECONDS))
                        version.agentForRequest(deadline.remainingMillis())
                    }
                }
            }
            for (header in headers) {
                assertTrue("Chrome/160.0.0.0 " in header.get(8, TimeUnit.SECONDS).orEmpty())
            }
            assertEquals(1, downloads.get())
        } finally {
            callers.shutdownNow()
        }
    }

    @Test fun restartKeepsRemainingLifetimeAndFailedRefreshPreservesTheLastGoodValue() {
        var elapsed = 0L
        var wallTime = TimeUnit.DAYS.toMillis(10)
        val pending = ArrayDeque<Runnable>()
        var reply: String? = """{"releases":[{"version":"160.0.8195.19"}]}"""
        fun resolver() = ChromeUserAgentVersion(
            downloadMetadata = { reply },
            webViewVersion = { error("Stale Google metadata wins over WebView") },
            executor = Executor { pending.addLast(it) },
            nowMillis = { elapsed },
            serverTimeMillis = { wallTime }
        )

        val original = resolver()
        assertTrue("Chrome/159.0.0.0 " in original.agentForRequest(0))
        pending.removeFirst().run()
        assertTrue("Chrome/160.0.0.0 " in original.agentForRequest(0))
        wallTime += TimeUnit.HOURS.toMillis(23)
        val restarted = resolver()
        assertTrue("Chrome/160.0.0.0 " in restarted.agentForRequest(0))
        assertTrue(pending.isEmpty())
        elapsed += TimeUnit.HOURS.toMillis(1)
        wallTime += elapsed
        reply = null
        assertTrue("Chrome/160.0.0.0 " in restarted.agentForRequest(0))
        pending.removeFirst().run()
        assertTrue("Chrome/160.0.0.0 " in restarted.agentForRequest(0))
        assertTrue(pending.isEmpty())

        val retry = resolver()
        reply = """{"releases":[{"version":"161.0.8207.0"}]}"""
        assertTrue("Chrome/160.0.0.0 " in retry.agentForRequest(0))
        pending.removeFirst().run()
        assertTrue("Chrome/161.0.0.0 " in retry.agentForRequest(0))
    }

    @Test fun malformedCacheAndWebViewFallbackDoNotSuppressFutureLookups() {
        val cache = SharedPreferenceProvider.getPreferences("ChromeUserAgentVersion")
        cache.edit().putString("major", "160\r\nInjected: value")
            .putLong("updated_at", 1_900_000_000_000L).commit()
        val fallback = ChromeUserAgentVersion(
            downloadMetadata = { null },
            webViewVersion = { "158.0.8115.6" },
            executor = Executor { it.run() }
        )
        val agent = fallback.agentForRequest(0)
        assertTrue("Chrome/158.0.0.0 " in agent)
        assertFalse("Injected" in agent)
        val next = ChromeUserAgentVersion(
            downloadMetadata = { """{"releases":[{"version":"160.0.8195.19"}]}""" },
            executor = Executor { it.run() }
        )
        assertTrue("Chrome/160.0.0.0 " in next.agentForRequest(0))
    }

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

        version.agentForRequest(0)
        version.agentForRequest(0)
        assertEquals(1, pending.size)
        assertEquals("159", version.major)
        pending.removeFirst().run()
        assertEquals("160", version.major)

        now += TimeUnit.HOURS.toMillis(23)
        version.agentForRequest(0)
        assertTrue(pending.isEmpty())

        now += TimeUnit.HOURS.toMillis(1)
        metadata = null
        version.agentForRequest(0)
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

        version.agentForRequest(0)
        assertEquals("158", version.major)
        assertEquals(1, fallbackReads)

        metadata = """{"releases":[{"version":"161.0.8207.0"}]}"""
        version.agentForRequest(0)
        assertEquals("158", version.major)
        now += TimeUnit.MINUTES.toMillis(15)
        version.agentForRequest(0)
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
            version.agentForRequest(0)
            assertEquals("159", version.major)
        }
    }
}
