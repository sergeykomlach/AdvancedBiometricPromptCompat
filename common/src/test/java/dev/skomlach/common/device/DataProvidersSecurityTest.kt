package dev.skomlach.common.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DataProvidersSecurityTest {
    @Test
    fun extractFileNameFromUrlRemovesPathTraversalSegments() {
        val fileName = DataProviders.extractFileNameFromUrl(
            "https://example.com/devices.json?filename=..%2F..%2Fsecret.json"
        )

        assertFalse(fileName.contains("/"))
        assertFalse(fileName.contains("\\"))
        assertFalse(fileName.startsWith("."))
        assertTrue(fileName.endsWith("secret.json"))
    }

    @Test
    fun decodesLiteralPercentInFilenameOnce() {
        assertEquals("coverage_100_.json", DataProviders.extractFileNameFromUrl(
            "https://example.com/catalogue?filename=coverage_100%25.json"
        ))
    }

    @Test
    fun splitsParametersBeforeDecodingDelimiters() {
        assertEquals("phone_edition_pro.json", DataProviders.extractFileNameFromUrl(
            "https://example.com/catalogue?filename=phone%26edition%3Dpro.json&name=ignored.json"
        ))
    }

    @Test
    fun invalidUriExceptionContainsNoSourceOrParserCause() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            DataProviders.extractFileNameFromUrl("https://example.com/devices.json?token=private%")
        }

        assertEquals("Invalid device dataset URL", error.message)
        assertNull(error.cause)
    }

    @Test
    fun sanitizeCacheFileNameFallsBackForEmptyUnsafeName() {
        val fileName = DataProviders.sanitizeCacheFileName("../", "https://example.com/data")

        assertTrue(fileName.startsWith("cache_"))
        assertTrue(fileName.endsWith(".json"))
    }
}
