package dev.skomlach.common.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class BoundedWebResponseTest {
    @org.junit.Test(expected = java.net.SocketTimeoutException::class)
    fun responseStillRequiresADeadlineWhenBytesKeepArriving() {
        val input = object : java.io.InputStream() {
            override fun read(): Int = 'x'.code
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                bytes[offset] = 'x'.code.toByte()
                return 1
            }
        }
        var checks = 0
        BoundedWebResponse.readUtf8(input) {
            if (++checks == 4) throw java.net.SocketTimeoutException("Test deadline")
        }
    }

    @Test
    fun acceptsTenMiBWithoutTruncatingTheLastByte() {
        val bytes = ByteArray(10 * 1024 * 1024) { 'a'.code.toByte() }
        bytes[bytes.lastIndex] = 'z'.code.toByte()
        assertEquals(String(bytes, Charsets.UTF_8), BoundedWebResponse.readUtf8(ByteArrayInputStream(bytes)))
    }

    @Test
    fun rejectsOneByteOverTenMiBWithoutReadingTheRest() {
        val input = ByteArrayInputStream(ByteArray(10 * 1024 * 1024 + 100))
        assertNull(BoundedWebResponse.readUtf8(input))
        assertEquals(99, input.available())
    }

    @Test
    fun smallerLimitAcceptsExactlyThatSizeAndRejectsAnExtraByte() {
        assertEquals("data", BoundedWebResponse.readUtf8(ByteArrayInputStream("data".toByteArray()), maxBytes = 4))
        val input = ByteArrayInputStream("data extra".toByteArray())
        assertNull(BoundedWebResponse.readUtf8(input, maxBytes = 4))
        assertEquals(5, input.available())
    }

    @Test
    fun decodesUtf8AcrossShortReadsAndAcceptsEmptyResponses() {
        val text = "Український переклад"
        val input = object : ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 1))
        }
        assertEquals(text, BoundedWebResponse.readUtf8(input))
        assertEquals("", BoundedWebResponse.readUtf8(ByteArrayInputStream(byteArrayOf())))
    }
}
