package dev.skomlach.biometric.compat.engine.internal.face

import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import com.huawei.facerecognition.FaceManager
import com.huawei.facerecognition.HuaweiFaceContext
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiLocalAuthentication
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.loadOptionalHuaweiSdk
import java.security.Signature
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HuaweiLocalAuthenticationTest {
    @Test
    fun bundledSdkDoesNotEnableTheRouteWithoutAFirmwareManager() {
        assertNull(HuaweiLocalAuthentication.load(RuntimeEnvironment.getApplication()))
    }

    @Test
    fun vendorLinkageAndPermissionFailuresDoNotExposeAnAdapter() {
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoClassDefFoundError("Missing Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoSuchMethodError("Incompatible Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw SecurityException("Not authorized by Huawei") })
    }

    @Test
    fun bundledSdkConnectsToFirmwareAndPreservesTheAuthenticationOperation() {
        val manager = object : FaceManager() {
            override fun isHardwareDetected() = true
            override fun hasEnrolledTemplates() = true
            override fun authenticate(crypto: CryptoObject?, cancel: CancellationSignal, flags: Int,
                                      callback: AuthenticationCallback, handler: Handler) {
                callback.onAuthenticationSucceeded(AuthenticationResult(crypto))
            }
        }
        val context = HuaweiFaceContext(RuntimeEnvironment.getApplication(), manager)
        val adapter = requireNotNull(HuaweiLocalAuthentication.load(context))
        assertSame(manager, adapter.manager)
        assertTrue(adapter.isHardwareDetected)
        assertTrue(adapter.hasEnrolledTemplates())

        val signature = Signature.getInstance("SHA256withRSA")
        var returned: Signature? = null
        adapter.authenticate(BiometricCryptoObject(signature = signature), CancellationSignal(),
            object : HuaweiLocalAuthentication.Callback {
                override fun onAuthenticationError(code: Int, message: CharSequence?) = error("Error $code")
                override fun onAuthenticationHelp(code: Int, message: CharSequence?) = Unit
                override fun onAuthenticationFailed() = error("Unexpected failure")
                override fun onAuthenticationSucceeded(crypto: BiometricCryptoObject) {
                    returned = crypto.signature
                }
            }, Handler(Looper.getMainLooper()))
        assertSame(signature, returned)
    }
}
