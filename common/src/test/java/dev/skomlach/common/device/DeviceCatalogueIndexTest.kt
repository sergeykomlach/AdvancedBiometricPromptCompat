package dev.skomlach.common.device

import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeviceCatalogueIndexTest {
    @Test fun everyPackagedCatalogueHasAnIndexBoundToItsContent() {
        val assets = AndroidContext.appContext.assets
        val names = listOf("by_model.json", "specifications.json", "devices.json")
        for (name in names) {
            val source = assets.open("devices/$name").use { it.readBytes() }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            java.io.DataInputStream(assets.open("biometric-catalogues/$name.idx")).use { input ->
                assertEquals(source.size, input.readInt())
                val indexedDigest = ByteArray(32).also(input::readFully)
                digest.update(input.readBytes())
                assertTrue(name, digest.digest(source).contentEquals(indexedDigest))
            }
        }
    }

    @Test fun mismatchedAssetAndDamagedIndexRequireFullLookup() {
        val assets = AndroidContext.appContext.assets
        val bytes = assets.open("biometric-catalogues/devices.json.idx").use { it.readBytes() }
        val data = assets.open("devices/devices.json").use { it.readBytes() }
        fun candidates() = DeviceCatalogueIndex.select(bytes, data.inputStream(), false, listOf("TVB A20"))
        assertTrue(requireNotNull(candidates()).contains("A20"))
        data[0] = ' '.code.toByte()
        assertNull(candidates())
        data[0] = '['.code.toByte()
        bytes[bytes.lastIndex] = bytes.last().inc()
        assertNull(candidates())
    }

    @Test fun certifiedNameAndBothSpecificationSourcesUseShortlists() {
        val assets = AndroidContext.appContext.assets
        fun shortlist(name: String, vararg keys: String): String {
            val json = requireNotNull(DeviceCatalogueIndex.candidates(assets, name, keys.toList()))
            assertTrue("$name should only return candidates", json.length < 100_000)
            return json
        }

        val models = shortlist("by_model.json", "Pixel Tablet")
        assertEquals("Google Pixel Tablet", DeviceModelManager.findCertifiedDeviceName(models, "Google", "Pixel Tablet"))
        assertNull(DeviceModelManager.findCertifiedDeviceName(models, "Google", "pixel tablet"))

        val specs = "specifications.json"
        val byCode = DeviceModel("Unknown", "Unknown", "Google", "ga06157-eu")
        val byName = DeviceModel("GOOGLE PIXEL TABLET", "Google Pixel Tablet", "Google", "unlisted")
        val matched = DeviceSpecManager.findGsmarenaSpec(shortlist(specs, byCode.model), byCode)
        assertEquals("Google Pixel Tablet", matched?.phoneName)
        assertEquals(matched, DeviceSpecManager.findGsmarenaSpec(shortlist(specs, byName.deviceName), byName))
        assertEquals(matched, DeviceSpecManager.getDeviceSpecCompat(byName))

        val alternate = DeviceModel("TVB A20", "TVB A20", "TVB", "A20")
        val secondary = shortlist("devices.json", alternate.deviceName)
        assertEquals("TVB A20", DeviceParser.findDeviceSpecInJson(secondary, alternate)?.phoneName)
        val absent = DeviceModel("Missing", "Missing", "Unknown", "No-Such-Model")
        assertNull(DeviceSpecManager.findGsmarenaSpec(shortlist(specs, absent.deviceName, absent.model), absent))
    }
}
