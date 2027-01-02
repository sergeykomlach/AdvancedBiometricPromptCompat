package dev.skomlach.biometric.app.utils

import dev.skomlach.biometric.app.devtools.LogCat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class MailToTest {
    @Test fun reportCleanupNeverRenewsUndatedOrFutureArchives() {
        val created = 1_900_000_000_000L
        assertEquals(1L, MailTo.archiveRemainingMillis(created, created + 3_599_999L))
        assertEquals(0L, MailTo.archiveRemainingMillis(created, created + 3_600_000L))
        assertEquals(0L, MailTo.archiveRemainingMillis(created, created - 1))
        assertEquals(0L, MailTo.archiveRemainingMillis(created, null))
        assertEquals(0L, MailTo.archiveRemainingMillis(0L, created))
    }

    @Test
    fun siblingDemosPreserveTheOriginalAuthorityAndShareOnlyTheirOwnReports() {
        assertEquals("dev.skomlach.biometric.fileprovider", MailTo.reportAuthority("dev.skomlach.biometric.app"))
        for (id in listOf("dev.skomlach.biometric.flutterdemo", "dev.skomlach.biometric.reactdemo")) {
            assertEquals("$id.fileprovider", MailTo.reportAuthority(id))
        }
    }

    @Test
    fun eachArchiveContainsOnlyItsOwnTextReport() {
        for ((report, name) in listOf(MailTo.Report.DEVICE to "deviceapi.log", MailTo.Report.LOGS to "biometric.log")) {
            val bytes = ByteArrayOutputStream()
            val text = "com.example.FaceUnlock\nБіометрія"
            report.writeTo(bytes, text)
            ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                assertEquals(name, zip.nextEntry.name)
                assertEquals(text, zip.readBytes().decodeToString())
                assertNull(zip.nextEntry)
            }
        }
    }

    @Test
    fun exportsCapturedDiagnosticsWithCredentialLinesRedacted() {
        val captured = """
            Start biometric prompt
            Authorization: Bearer fake-authorization
            {"refresh_token":"fake-token"}
            PIN fallback cancelled
        """.trimIndent()

        assertEquals(
            "Start biometric prompt\n[Redacted]\n[Redacted]\nPIN fallback cancelled",
            MailTo.logAttachment(captured)
        )
    }

    @Test fun legacyKeyDiagnosticsNeverLeaveTheDevice() {
        val captured = "KeyName=fake-id\nkeyAlias: fake-id\nApp-flow session is not unlocked for key: fake-id"
        assertEquals("[Redacted]\n[Redacted]\n[Redacted]", MailTo.logAttachment(captured))
    }

    @Test
    fun droppingTheBeginningOfASnapshotDoesNotExportAPartialCredentialLine() {
        val oversized = "Password: " + "x".repeat(LogCat.MAX_TEXT_LENGTH) + "\nPrompt closed"

        assertEquals("Prompt closed", MailTo.logAttachment(oversized))
    }
}
