package dev.skomlach.common.device

import android.content.Context
import dev.skomlach.common.contextprovider.AndroidContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeviceCatalogueCacheTest {
    private fun cacheSlot(url: String): File {
        val urlDigest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02X".format(it) }
        return File(AndroidContext.appContext.cacheDir, "device-datasets-v2/$urlDigest.json")
    }

    @Test
    fun upgradeReplacesOnlyTheChangedDatasetInItsExistingSlot() {
        val context = AndroidContext.appContext
        val directory = File(context.cacheDir, "device-datasets-v2")
        val url = DeviceInfoManager.catalogueUrls.single { it.contains("/devices.json?") }
        val file = cacheSlot(url)
        val custom = File(directory, "$DEVICES_URL_DIGEST.json")
        val cached = """[{"brand":"Test","name":"Different profile","specs":{"sensors":"gyro"}}]"""
        val updated = cached.replace("Different profile", "Updated profile")
        val bundled = context.assets.open("devices/devices.json").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bundled).joinToString("") { "%02x".format(it) }
        try {
            directory.mkdirs()
            custom.writeText(cached)
            file.writeText(cached)
            assertEquals(bundled.toString(Charsets.UTF_8), DataProviders.getOrCacheJSON(url))
            file.writeText("${"0".repeat(64)}\n$cached")
            assertEquals(bundled.toString(Charsets.UTF_8), DataProviders.getOrCacheJSON(url))
            assertTrue(DataProviders.saveToCache(url, updated))
            assertEquals("$digest\n$updated", file.readText())
            assertEquals(updated, DataProviders.getOrCacheJSON(url))
            val updatedModel = DeviceModel("Test Updated profile", "", "Test", "Updated profile")
            assertEquals(DeviceSpec("Test Updated profile", mapOf("Sensors" to "gyro"), emptyMap()),
                DeviceSpecManager.getDeviceSpecCompat(updatedModel))
            assertFalse(DataProviders.saveToCache(url, "[]"))
            assertEquals(updated, DataProviders.getOrCacheJSON(url))
            assertEquals(cached, custom.readText())
            assertEquals(cached, DataProviders.getOrCacheJSON("https://example.test/devices.json"))
        } finally {
            file.delete()
            custom.delete()
        }
    }

    @Test
    fun concurrentCatalogueWritesPublishOneCompleteEntryPerUrl() = runBlocking {
        val url = DeviceInfoManager.catalogueUrls.single { it.contains("/devices.json?") }
        val directory = File(AndroidContext.appContext.cacheDir, "device-datasets-v2")
        val file = cacheSlot(url)
        val before = directory.listFiles().orEmpty().toSet()
        val samples = (1..6).map { """[{"brand":"Test","name":"Model $it","specs":{"sensors":"gyro"}}]""" }
        try {
            repeat(5) { iteration ->
                val payloads = samples.map { it.replace("Model", "Batch $iteration Model") }
                val writes = payloads.map { data -> async(Dispatchers.IO) { DataProviders.saveToCache(url, data) } }
                val outcomes = writes.awaitAll()
                assertTrue("Cache write results: $outcomes", outcomes.all { it })
                assertTrue(DataProviders.getOrCacheJSON(url) in payloads)
                assertEquals(before + file, directory.listFiles().orEmpty().toSet())
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun unavailableClockDefersEvenTheFirstRefreshAndAllowsRecovery() = runBlocking {
        val prefs = AndroidContext.appContext.getSharedPreferences("clock-recovery", Context.MODE_PRIVATE)
        val stamp = "timestampCacheV${DataProviders.CACHE_FORMAT_VERSION}"
        val refresh = DeviceCacheRefresh()
        var checks = 0
        val operations = listOf(suspend { checks++; true })
        assertNull(refresh.startIfDue(prefs, this, operations, now = { null }))
        assertEquals(0, checks)
        assertFalse(prefs.contains(stamp))

        val times = listOf(1_000L, 1_500L).iterator()
        refresh.startIfDue(prefs, this, operations, now = { times.next() })?.join()
        assertEquals(1, checks)
        assertEquals(1_500L, prefs.getLong(stamp, 0L))
    }

    @Test
    fun refreshStampFromPreviousBundleCannotSuppressTheFirstFreshCheck() = runBlocking {
        val prefs = AndroidContext.appContext.getSharedPreferences("catalogue-upgrade", Context.MODE_PRIVATE)
        val stamp = "timestampCacheV${DataProviders.CACHE_FORMAT_VERSION}"
        prefs.edit().putLong(stamp, 1000L).putString("checkedCatalogueRevision", "old").commit()
        val refresh = DeviceCacheRefresh()
        var checks = 0
        val operations = listOf(suspend { checks++; true })
        val scope = CoroutineScope(coroutineContext + Dispatchers.Default)
        refresh.startIfDue(prefs, scope, operations, now = { 1500L })?.join()
        assertEquals(1, checks)
        assertNull(refresh.startIfDue(prefs, scope, operations, now = { 1600L }))
    }

    @Test
    fun offlineRevisionTracksPackagedCataloguesEvenWithoutDownloads() {
        val assets = AndroidContext.appContext.assets
        val urls = DeviceInfoManager.catalogueUrls
        val names = urls.map { java.net.URI(it).path.substringAfterLast('/') }
        assertEquals(setOf("by_model.json", "specifications.json", "devices.json"), names.toSet())
        val revision = names.joinToString(":") { name ->
            val digest = MessageDigest.getInstance("SHA-256")
            assets.open("devices/$name").use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        assertEquals("$revision|-|-|-", DataProviders.catalogueCacheRevision(urls))
    }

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
