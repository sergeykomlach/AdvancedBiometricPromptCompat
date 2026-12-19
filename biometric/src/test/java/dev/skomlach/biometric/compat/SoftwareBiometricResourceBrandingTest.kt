package dev.skomlach.biometric.compat

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SoftwareBiometricResourceBrandingTest {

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
                Regex(
                    ">([^<]*(FaceTF|ZK|WideGamut|DeviceCredential|CryptoObject|PCM|precomputed|embedding|Biometric API)[^<]*)<",
                    RegexOption.IGNORE_CASE
                )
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
