package dev.skomlach.biometric.compat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SoftwareBiometricResourceBrandingTest {
    // Match the brand and SDK names, but not "zk" embedded in localized words.
    private val zkBrand = """ZK(?:Finger|Teco|Android|Sensor)|(?<![\p{L}\p{M}])ZK(?![\p{L}\p{M}])"""
    private val technicalName = Regex(
        ">([^<]*(?:FaceTF|$zkBrand|WideGamut|DeviceCredential|CryptoObject|PCM|precomputed|embedding|Biometric API)[^<]*)<",
        RegexOption.IGNORE_CASE
    )

    @Test
    fun czechWordsContainingZkAreNotBrandNames() {
        for (text in listOf("Zkuste to znovu", "Nízké rozlišení", "Kvalita je nízká")) {
            assertFalse(text, technicalName.containsMatchIn("<string>$text</string>"))
        }
    }

    @Test
    fun standaloneAndCompoundBrandNamesRemainForbidden() {
        val names = listOf("ZK", "(zk)", "ZK-4500", "ZK4500", "ZKFinger10", "zkteco",
            "zkandroidcore", "ZKSensor", "FaceTF", "PCM")
        for (name in names) {
            assertTrue(name, technicalName.containsMatchIn("<string>Reader: $name.</string>"))
        }
    }

    @Test
    fun softwareBiometricStringsDoNotExposeTechnicalNames() {
        val project = if (File("settings.gradle").isFile) File(".") else File("..")
        val offenders = listOf(
            File(project, "biometric-custom-face-tf/src/main/res"),
            File(project, "biometric-zkfinger/src/main/res"),
            File(project, "biometric-custom-voice/src/main/res"),
            File(project, "biometric-custom-behavior/src/main/res"),
            File(project, "biometric/src/main/res")
        )
            .flatMap { root ->
                assertTrue("Missing resource directory $root", root.isDirectory)
                root.walkTopDown()
                    .filter { it.isFile && it.name == "strings.xml" }
                    .toList().also { assertTrue("No strings.xml under $root", it.isNotEmpty()) }
            }
            .flatMap { file ->
                technicalName
                    .findAll(file.readText())
                    .map { match ->
                        "${file.path}: ${match.groupValues[1].trim()}"
                    }
                    .toList()
            }

        assertTrue(
            "User-facing biometric strings should use generic terminology:\n${offenders.joinToString("\n")}",
            offenders.isEmpty()
        )
    }
}
