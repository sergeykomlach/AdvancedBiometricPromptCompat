package dev.skomlach.biometric.app.devtools

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticScanBudgetTest {
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun onlyFrameworkFilesWithinTheDepthBudgetAreReportedWithoutTheirPaths() {
        val root = temp.newFolder("framework").canonicalFile
        root.resolve("vendor").mkdir()
        root.resolve("vendor/recognition.jar").createNewFile()
        root.resolve("vendor/private.txt").createNewFile()
        root.resolve("one/two/three").mkdirs()
        root.resolve("one/two/three/private.apk").createNewFile()
        val scan = DiagnosticScan({}, { false })
        val text = checkNotNull(scan.collect(mapOf("system" to root)) { _, label ->
            scan.append(label, "android.hardware.face.Face")
        })
        assertTrue(text.contains("system / recognition.jar"))
        assertFalse(text.contains("private"))
        assertFalse(text.contains(root.path))
        assertTrue(text.contains("incomplete"))
    }

    @Test fun escapingSymlinksAreSkipped() {
        val root = temp.newFolder("framework").canonicalFile
        val outside = temp.newFile("outside.jar")
        try {
            java.nio.file.Files.createSymbolicLink(root.resolve("alias.jar").toPath(), outside.toPath())
        } catch (error: java.nio.file.FileSystemException) {
            org.junit.Assume.assumeNoException("Host cannot create symbolic links", error)
        }
        val result = DiagnosticScan({}, { false }).collect(mapOf("system" to root)) { _, _ ->
            org.junit.Assert.fail("Link escaped the framework root")
        }
        org.junit.Assert.assertNull(result)
    }

    @Test fun expirationAndOutputCapRemainBoundedAndCancellationPropagates() {
        val roots = mapOf("vendor" to temp.newFile("framework.jar").canonicalFile)
        val scan = DiagnosticScan({}, { false })
        val text = checkNotNull(scan.collect(roots) { _, label ->
            repeat(5000) { scan.append(label, "Biometric") }
        })
        assertTrue(text.toByteArray().size <= 32 * 1024)
        assertTrue(text.contains("incomplete"))
        assertTrue(DiagnosticScan({}, { true }).collect(roots)!!.contains("incomplete"))
        assertThrows(CancellationException::class.java) {
            DiagnosticScan({ throw CancellationException() }, { false }).collect(roots)
        }
    }

    @Test fun exactFileLimitSucceedsAndArchiveAndDexShareOneBudget() {
        val budget = DiagnosticScanBudget(8)
        val output = ByteArrayOutputStream()

        budget.copy(ByteArray(4).inputStream(), output, 4) {}
        budget.copy(ByteArray(4).inputStream(), output, 4) {}

        val failure = assertThrows(DiagnosticScanLimit::class.java) {
            budget.copy(ByteArray(1).inputStream(), output, 4) {}
        }
        assertTrue(failure.total)
        assertEquals(8, output.size())
    }

    @Test fun anOversizedEntryDoesNotWritePastItsLimit() {
        val output = ByteArrayOutputStream()
        val failure = assertThrows(DiagnosticScanLimit::class.java) {
            DiagnosticScanBudget(20).copy(ByteArray(7).inputStream(), output, 6) {}
        }
        assertFalse(failure.total)
        assertTrue(output.size() <= 6)
    }

    @Test fun cancellationBetweenReadsDoesNotWriteAnotherBlock() {
        val output = ByteArrayOutputStream()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            DiagnosticScanBudget(100_000).copy(ByteArray(70_000).inputStream(), output, 100_000) {
                if (++checks == 4) throw CancellationException()
            }
        }
        assertEquals(32 * 1024, output.size())
    }
}
