package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZkFingerSdkBridgeTest {
    @Test
    fun requiresTheFullProcessRuntimeEvenWithVendorClassesPresent() {
        val libraries = setOf("zkfinger10", "zksensorcore", "slkidcap", "zkalg12")
        fun available(installed: Set<String>) = hasZkFingerLibraries("zkfinger10") {
            if (it in installed) "/lib/lib$it.so" else null
        }
        assertTrue(available(libraries))
        assertFalse(available(emptySet()))
        libraries.forEach { assertFalse(it, available(libraries - it)) }
        assertTrue(available(libraries - "zkalg12" + "zkalg"))
    }

    @Test
    fun allConfiguredVendorLibrariesMustResolve() {
        assertFalse(hasZkFingerLibraries(null) { it })
        assertFalse(hasZkFingerLibraries("a,") { it })
        assertFalse(hasZkFingerLibraries("a,b") { if (it == "b") null else it })
        assertTrue(hasZkFingerLibraries("a,b") { it })
    }

    @Test
    fun realFactoryIsUnavailableWithoutVendorClasses() {
        assertNull(ZkFingerSdkBridge.loadOrNull())
    }

    @Test
    fun degradesToUnavailableWhenConsumerDidNotPackageZkRuntime() {
        val bridge = safelyCreateZkFingerSdkBridge {
            throw NoClassDefFoundError(
                "com/zkteco/android/biometric/module/fingerprintreader/FingprintFactory"
            )
        }

        assertNull(bridge)
    }
}
