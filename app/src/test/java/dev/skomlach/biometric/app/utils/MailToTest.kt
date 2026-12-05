package dev.skomlach.biometric.app.utils

import android.content.pm.ApplicationInfo
import dev.skomlach.biometric.app.devtools.LogCat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailToTest {
    @Test
    fun deviceReportAttachesOnlyMatchingSystemPackages() {
        val matchingPackage = "com.example.FaceUnlock"
        assertFalse(MailTo.isBiometricServiceAttachment(matchingPackage, 0))
        assertTrue(MailTo.isBiometricServiceAttachment(matchingPackage, ApplicationInfo.FLAG_SYSTEM))
        assertTrue(MailTo.isBiometricServiceAttachment(matchingPackage, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
        assertFalse(MailTo.isBiometricServiceAttachment("com.example.ScreenLock", ApplicationInfo.FLAG_SYSTEM))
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

    @Test
    fun droppingTheBeginningOfASnapshotDoesNotExportAPartialCredentialLine() {
        val oversized = "Password: " + "x".repeat(LogCat.MAX_TEXT_LENGTH) + "\nPrompt closed"

        assertEquals("Prompt closed", MailTo.logAttachment(oversized))
    }
}
