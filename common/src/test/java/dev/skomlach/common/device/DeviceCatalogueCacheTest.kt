package dev.skomlach.common.device

import android.content.Context
import dev.skomlach.common.contextprovider.AndroidContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeviceCatalogueCacheTest {
    @Test
    fun invalidUrlIsACacheMissAndDoesNotStartRefresh() {
        val malformed = "https://example.test/devices.json?variant=%"

        assertNull(DataProviders.getOrCacheJSON(malformed))
        assertFalse(runBlocking { DataProviders.checkCacheAwaited(malformed) })
    }

    @Test
    fun knownCataloguesRejectWrongRootsAndUnusableRecords() {
        assertFalse(isUsableCatalogue("by_model.json", "[]"))
        assertFalse(isUsableCatalogue("by_model.json", """{"model":[{}]}"""))
        assertTrue(isUsableCatalogue("by_model.json", """{"model":[{"brand":"Test","name":"Phone"}]}"""))
        assertFalse(isUsableCatalogue("devices.json", """[{"brand":"Test","name":null}]"""))
        assertFalse(isUsableCatalogue("devices.json", """[{"brand":"Test","name":"Phone"}]"""))
        assertTrue(isUsableCatalogue("devices.json", """[{"brand":"Test","name":"Phone","specs":{"sensors":"gyro"}}]"""))
        assertFalse(isUsableCatalogue("specifications.json", """[{"phone_name":" "}]"""))
        assertFalse(isUsableCatalogue("specifications.json", """[{"phone_name":"Phone","Comms":{"Sensors":"gyro"}}] null"""))
        assertTrue(isUsableCatalogue("specifications.json", """[{"phone_name":"Phone","Comms":{"Sensors":"gyro"}}]"""))
    }

    @Test
    fun unusableCacheAndUsableCacheMissBothFallBackToBundledCatalogue() {
        val context = AndroidContext.appContext
        val name = "devices.json"
        val cache = File(context.cacheDir, "device-datasets-v2/$DEVICES_URL_DIGEST.json")
        val url = "https://example.test/$name"
        val bundled = context.assets.open("devices/$name").bufferedReader().use { it.readText() }

        try {
            cache.parentFile!!.mkdirs()
            cache.writeText("[]")
            assertEquals(bundled, DataProviders.getOrCacheJSON(url))
            val cached = """[{"brand":"Test","name":"Different profile","specs":{"sensors":"gyro"}}]"""
            cache.writeText(cached)
            assertEquals(cached, DataProviders.getOrCacheJSON(url))
            assertEquals("bundled", DataProviders.findInCacheOrAsset(url) {
                if (it == bundled) "bundled" else null
            })
        } finally {
            cache.delete()
        }
    }

    @Test
    fun diskCacheBelongsToExactUrlAndDoesNotReuseAmbiguousLegacyBasenames() {
        val context = AndroidContext.appContext
        val cache = File(context.cacheDir, "device-datasets-v2/$DEVICES_URL_DIGEST.json")
        val legacy = File(context.cacheDir, "devices.json")
        val bundled = context.assets.open("devices/devices.json").bufferedReader().use { it.readText() }
        val url = "https://example.test/devices.json"
        val cached = """[{"brand":"Test","name":"URL-scoped profile","specs":{"sensors":"gyro"}}]"""

        try {
            legacy.writeText(cached)
            assertEquals(bundled, DataProviders.getOrCacheJSON(url))
            cache.parentFile!!.mkdirs()
            cache.writeText(cached)
            assertEquals(cached, DataProviders.getOrCacheJSON(url))
            assertEquals(bundled, DataProviders.getOrCacheJSON("https://other.test/devices.json"))
            assertEquals(bundled, DataProviders.getOrCacheJSON("$url?variant=2"))
        } finally {
            cache.delete()
            legacy.delete()
        }
    }

    @Test
    fun legacyCheckTimestampDoesNotSuppressRefreshOfTheNewCache() = runBlocking {
        val preferences = AndroidContext.appContext.getSharedPreferences("dataset-cache-upgrade", Context.MODE_PRIVATE)
        val now = 1_800_000_000_000L
        preferences.edit().putLong("timestampCache", now - 1).apply()
        val refresh = DeviceCacheRefresh()
        val result = mutableListOf<String>()

        refresh.startIfDue(preferences, this, listOf(suspend { result += "offline"; false })) { now }?.join()
        refresh.startIfDue(preferences, this, listOf(suspend { result += "downloaded"; true })) { now }?.join()
        val fresh = refresh.startIfDue(preferences, this, listOf(suspend { result += "duplicate"; true })) { now }

        assertEquals(listOf("offline", "downloaded"), result)
        assertNull(fresh)
        assertEquals(now - 1, preferences.getLong("timestampCache", 0L))
    }

    private companion object {
        // SHA-256 of https://example.test/devices.json used by the disk fixtures.
        const val DEVICES_URL_DIGEST = "165AE4EDBF727ABC53EEFCC546CAD22F682E16EC72137B553FA942172138C5B2"
    }
}
