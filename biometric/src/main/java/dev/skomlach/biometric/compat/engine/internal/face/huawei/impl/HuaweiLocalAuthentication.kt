package dev.skomlach.biometric.compat.engine.internal.face.huawei.impl

import android.content.Context
import android.os.CancellationSignal
import android.os.Handler
import com.huawei.facerecognition.FaceManager
import com.huawei.facerecognition.HwFaceManagerFactory
import dev.skomlach.biometric.compat.BiometricCryptoObject

internal interface HuaweiLocalAuthentication {
    val manager: Any
    val isHardwareDetected: Boolean
    fun hasEnrolledTemplates(): Boolean
    fun authenticate(
        crypto: BiometricCryptoObject?,
        cancellationSignal: CancellationSignal,
        callback: Callback,
        handler: Handler
    )

    interface Callback {
        fun onAuthenticationError(code: Int, message: CharSequence?)
        fun onAuthenticationHelp(code: Int, message: CharSequence?)
        fun onAuthenticationSucceeded(crypto: BiometricCryptoObject)
        fun onAuthenticationFailed()
    }

    companion object {
        fun load(context: Context): HuaweiLocalAuthentication? =
            loadOptionalHuaweiSdk { HuaweiSdkAdapter.connect(context) }
    }
}

internal fun <Manager> loadOptionalHuaweiSdk(connect: () -> Manager?): Manager? = try {
    connect()
} catch (_: LinkageError) {
    null
} catch (_: RuntimeException) {
    null
}

/** Keep SDK types and its callback superclass out of the core module's route class. */
private class HuaweiSdkAdapter(override val manager: FaceManager) : HuaweiLocalAuthentication {
    override val isHardwareDetected: Boolean
        get() = manager.isHardwareDetected

    override fun hasEnrolledTemplates(): Boolean = manager.hasEnrolledTemplates()

    override fun authenticate(
        crypto: BiometricCryptoObject?,
        cancellationSignal: CancellationSignal,
        callback: HuaweiLocalAuthentication.Callback,
        handler: Handler
    ) {
        val sdkCrypto = when {
            crypto?.cipher != null -> FaceManager.CryptoObject(crypto.cipher)
            crypto?.mac != null -> FaceManager.CryptoObject(crypto.mac)
            crypto?.signature != null -> FaceManager.CryptoObject(crypto.signature)
            else -> null
        }
        manager.authenticate(sdkCrypto, cancellationSignal, 0, object : FaceManager.AuthenticationCallback() {
            override fun onAuthenticationError(code: Int, message: CharSequence?) =
                callback.onAuthenticationError(code, message)

            override fun onAuthenticationHelp(code: Int, message: CharSequence?) =
                callback.onAuthenticationHelp(code, message)

            override fun onAuthenticationSucceeded(result: FaceManager.AuthenticationResult?) {
                val returnedCrypto = result?.cryptoObject
                callback.onAuthenticationSucceeded(
                    BiometricCryptoObject(returnedCrypto?.signature, returnedCrypto?.cipher, returnedCrypto?.mac)
                )
            }

            override fun onAuthenticationFailed() = callback.onAuthenticationFailed()
        }, handler)
    }

    companion object {
        fun connect(context: Context): HuaweiLocalAuthentication? =
            HwFaceManagerFactory.getFaceManager(context)?.let(::HuaweiSdkAdapter)
    }
}
