package dev.skomlach.biometric.compat.engine.internal.face

import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiLocalAuthentication
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.loadOptionalHuaweiSdk
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HuaweiLocalAuthenticationTest {
    @Test
    fun sdkAbsentLeavesTheOptionalAdapterUnavailable() {
        assertNull(HuaweiLocalAuthentication.load(RuntimeEnvironment.getApplication()))
    }

    @Test
    fun vendorLinkageAndPermissionFailuresDoNotExposeAnAdapter() {
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoClassDefFoundError("Missing Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoSuchMethodError("Incompatible Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw SecurityException("Not authorized by Huawei") })
    }

    @Test
    fun availableVendorManagerIsPreserved() {
        val manager = Any()
        assertSame(manager, loadOptionalHuaweiSdk { manager })
    }
}
