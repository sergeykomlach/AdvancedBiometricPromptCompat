package dev.skomlach.common.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeviceCatalogueLookupTest {
    private val device = DeviceModel("Brand Phone", "Brand Phone", "Brand", "Model-123")

    @Test
    fun certifiedNameUsesTheExactModelKeyAndPrefersTheMatchingBrand() {
        val catalogue = """{
            "Alt Model-123": [{"brand":"Brand", "name":"Wrong"}],
            "Model-123" : [
                {"brand":"Other", "name":"Namesake"},
                {"brand":"brand", "name":"Phone [Edition]"}
            ]
        }"""
        assertEquals("brand Phone [Edition]", DeviceModelManager.findCertifiedDeviceName(catalogue, "Brand", "Model-123"))
        assertNull(DeviceModelManager.findCertifiedDeviceName(catalogue, "Brand", "123"))
    }

    @Test
    fun deviceSpecMatchesTheModelEvenWhenFieldsAreReordered() {
        val catalogue = """[
            {"phone_name":"Brand Phone", "Features":{"Sensors":"Fingerprint (rear-mounted)"}},
            {"Features":{"Models":"MODEL-123", "Sensors":"Fingerprint (under display)"},
             "_metadata":{"label":"İ \" }"}, "phone_name":"Brand Phone Regional Edition"}
        ]"""

        val spec = DeviceSpecManager.findGsmarenaSpec(catalogue, device)
        assertEquals("Brand Phone Regional Edition", spec?.phoneName)
        assertEquals("Fingerprint (under display)", spec?.specs?.get("Sensors"))
    }

    @Test
    fun ambiguousHardwareModelUsesTheMatchingDeviceName() {
        val catalogue = """[
            {"phone_name":"Other Phone", "Features":{"Models":"Model-123", "Sensors":"Fingerprint (rear-mounted)"}},
            {"phone_name":"Brand Phone", "Features":{"Models":"MODEL-123", "Sensors":"Fingerprint (under display)"}}
        ]"""

        assertEquals("Brand Phone", DeviceSpecManager.findGsmarenaSpec(catalogue, device)?.phoneName)
        assertNull(DeviceSpecManager.findGsmarenaSpec(catalogue, device.copy(deviceName = "Unknown")))
    }

    @Test
    fun supplementalCodesCannotOverrideAnExistingNameOrMatchAnotherBrand() {
        val card = """{"phone_name":"Brand New", "Features":{"Sensors":"Fingerprint"},
            "Misc":{"Models":"Model-123"},"_metadata":{"spec_source":"device_only"}}"""
        val review = """{"phone_name":"Brand Phone","Features":{"Sensors":"Accelerometer"}}"""
        for (catalogue in listOf("[$card,$review]", "[$review,$card]")) {
            assertEquals("Brand Phone", DeviceSpecManager.findGsmarenaSpec(catalogue, device)?.phoneName)
            assertEquals("Brand New", DeviceSpecManager.findGsmarenaSpec(
                catalogue, device.copy(deviceName = "Brand New"))?.phoneName)
        }
        assertNull(DeviceSpecManager.findGsmarenaSpec("[$card]", device.copy(brand = "Other")))
        assertEquals("Brand New", DeviceSpecManager.findGsmarenaSpec("[$card]", device)?.phoneName)
    }

    @Test
    fun genericDeviceOnlySensorTextLeavesOtherSourcesAvailable() {
        for (sensors in listOf("Yes", "Unspecified", "", "Not found")) {
            val catalogue = """[{"phone_name":"Brand Phone","Features":{"Sensors":"$sensors"},
                "Misc":{"Models":"Model-123"},"_metadata":{"spec_source":"device_only"}}]"""
            assertNull(DeviceSpecManager.findGsmarenaSpec(catalogue, device))
        }
    }

    @Test
    fun alternateDevicesCatalogueContinuesPastAnUnrelatedTextMatchAndAnEmptyRecord() {
        val catalogue = """[
            {"brand":"Other", "name":"Other Phone", "specs":{"cpu":"Model-123 }"}},
            {"brand":"Brand", "name":"Phone", "specs":{"sensors":"Not found"}},
            {"name":"Phone", "specs":{"sensors":"Fingerprint (side-mounted)"}, "brand":"Brand"}
        ]"""

        val spec = DeviceParser.findDeviceSpecInJson(catalogue, device)
        assertEquals("Fingerprint (side-mounted)", spec?.specs?.get("Sensors"))
    }

    @Test
    fun alternateCatalogueRetainsAnExistingRecordWithoutSensorData() {
        val catalogue = """[{"brand":"Brand", "name":"Phone"}]"""
        val spec = DeviceParser.findDeviceSpecInJson(catalogue, device)

        assertEquals(DeviceSpec("Brand Phone", emptyMap(), emptyMap()), spec)
    }

    @Test
    fun jsonFragmentIgnoresBracketsAndEscapedQuotesInsideStrings() {
        val objectText = """{"name":"Quoted \" } [ edition", "data": {"version":1}}"""
        assertEquals(objectText, extractJsonFragment("prefix$objectText trailing", 6, '{', '}'))
    }
}
