package dev.skomlach.common.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

class NetworkApiCopyTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun copiesFileSnapshotWithoutMovingInputCursor() {
        val data = byteArrayOf(1, 2, 3, 4)
        val source = files.newFile().apply { writeBytes(data) }
        val target = files.newFile()

        source.inputStream().use { input ->
            assertEquals(1, input.read())
            target.outputStream().use { output -> NetworkApi.fastCopy(input, output) }
            assertEquals(2, input.read())
        }

        assertArrayEquals(data, target.readBytes())
    }

    @Test(timeout = 5000)
    fun failsIfSourceShrinksAfterMeasuringItsSize() {
        val source = files.newFile().apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val target = files.newFile()

        source.inputStream().use { input ->
            object : FileOutputStream(target) {
                override fun getChannel(): FileChannel {
                    RandomAccessFile(source, "rw").use { it.setLength(2) }
                    return super.getChannel()
                }
            }.use { output ->
                assertThrows(EOFException::class.java) { NetworkApi.fastCopy(input, output) }
            }
        }

        assertArrayEquals(byteArrayOf(1, 2), target.readBytes())
    }

    @Test
    fun makesProgressAfterAnEmptyBulkRead() {
        val data = byteArrayOf(1, 2, 3)
        val delegate = ByteArrayInputStream(data)
        val input = object : InputStream() {
            private var returnedEmpty = false

            override fun read(): Int = delegate.read()

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (returnedEmpty) return delegate.read(bytes, offset, length)
                returnedEmpty = true
                return 0
            }
        }
        val output = ByteArrayOutputStream()

        NetworkApi.fastCopy(input, output)

        assertArrayEquals(data, output.toByteArray())
    }
}
