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
        assertNull(ZkFingerSdkBridge.loadOrNull(4096L, false))
        assertNull(ZkFingerSdkBridge.loadOrNull(16384L, true))
    }

    @Test
    fun incompatiblePagesNeverResolveVendorTypesEvenForCleanup() {
        fun attempted(pageSize: Long, supports16k: Boolean): Boolean {
            var entered = false
            assertNull(safelyCreateZkFingerSdkBridge(pageSize, supports16k) {
                entered = true
                throw NoClassDefFoundError("Missing vendor SDK")
            })
            return entered
        }
        assertTrue(attempted(4096L, false))
        assertTrue(attempted(4096L, true))
        assertFalse(attempted(16384L, false))
        assertTrue(attempted(16384L, true))
        assertFalse(attempted(-1L, true))
        assertFalse(attempted(65536L, true))
    }

    @Test
    fun degradesToUnavailableWhenConsumerDidNotPackageZkRuntime() {
        val bridge = safelyCreateZkFingerSdkBridge(4096L, false) {
            throw NoClassDefFoundError(
                "com/zkteco/android/biometric/module/fingerprintreader/FingprintFactory"
            )
        }

        assertNull(bridge)
    }
}
