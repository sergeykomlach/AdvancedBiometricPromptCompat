package dev.skomlach.biometric.compat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class OptionalCameraManifestTest {
    @Test fun cameraPermissionDoesNotRequireCameraOrAutofocusWithoutFaceTf() {
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val features = manifest.getElementsByTagName("uses-feature")
        val android = "http://schemas.android.com/apk/res/android"
        val requirements = (0 until features.length).associate {
            val attrs = features.item(it).attributes
            attrs.getNamedItemNS(android, "name").nodeValue to attrs.getNamedItemNS(android, "required")?.nodeValue
        }
        for (name in listOf("camera", "camera.any", "camera.autofocus")) {
            assertEquals(name, "false", requirements["android.hardware.$name"])
        }
    }
}
