package dev.skomlach.biometric.app.devtools

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticScanBudgetTest {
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
