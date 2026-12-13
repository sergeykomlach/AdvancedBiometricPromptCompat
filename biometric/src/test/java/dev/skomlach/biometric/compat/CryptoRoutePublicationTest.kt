package dev.skomlach.biometric.compat

import android.os.Looper
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.crypto.AppFlowCryptoRegistry
import dev.skomlach.biometric.compat.crypto.AppFlowCryptoStorage
import dev.skomlach.biometric.compat.crypto.AppFlowDecryption
import dev.skomlach.biometric.compat.crypto.CryptoAccessType
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
class CryptoRoutePublicationTest {
    @Test fun legacyStageCanceledAfterPreparationCannotPublishOrStartTheSensor() {
        var starts = 0
        val module = object : BiometricModule {
            override fun tag() = 4101
            override val isManagerAccessible = true
            override val isHardwarePresent = true
            override val isLockOut = false
            override val isUserAuthCanByUsedWithCrypto = false
            override val hasEnrolled = true
            @Deprecated("Unused in test") override val isBiometricEnrollChanged = false

            override fun authenticate(
                biometricCryptoObject: BiometricCryptoObject?,
                cancellationSignal: CancellationSignal?,
                listener: AuthenticationListener?,
                restartPredicate: RestartPredicate?
            ) { starts++ }
        }
        val key = "BiometricModule${module.tag()}"
        val workers = ArrayDeque<Runnable>()
        var stageActive = true
        fun prepare() {
            Core.authenticateSelected(
                purpose = BiometricCryptographyPurpose(BiometricCryptographyPurpose.DECRYPT, ByteArray(12)),
                listener = null, selectedModules = listOf(module), allowCryptoFallback = true,
                appFlowDecryption = AppFlowDecryption(ByteArray(32)),
                dispatchCryptoPreparation = workers::addLast,
                isActive = { true }, canStart = { stageActive }
            )
            workers.removeFirst().run()
        }
        AppFlowCryptoStorage.getOrCreateSalt(key)
        AppFlowCryptoRegistry.setAccessType(key, CryptoAccessType.BIOMETRIC)
        try {
            prepare()
            // The outer prompt has canceled, but Legacy has not torn down its session yet.
            stageActive = false
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, starts)
            assertEquals(CryptoAccessType.BIOMETRIC, AppFlowCryptoRegistry.getAccessType(key))
            stageActive = true
            prepare()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, starts)
            assertEquals(CryptoAccessType.APP_FLOW, AppFlowCryptoRegistry.getAccessType(key))
        } finally {
            Core.cancelAuthentication(module)
            AppFlowCryptoRegistry.clear(key)
        }
    }

    @Test fun onlyLiveHostPublishesPreparedRouteBeforeLaunch() {
        val key = "test-route"
        val main = ArrayDeque<Runnable>()
        val deadlines = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        fun prepare(accept: Boolean) {
            prepareAuthenticationCrypto(
                registryKey = key, ownsRequest = { true },
                prepare = {
                    BiometricCryptoObject(
                        cipher = Cipher.getInstance("AES/GCM/NoPadding"),
                        cryptoSecurityLevel = CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND
                    )
                },
                onTimeout = { events.add("timeout") },
                acceptOnMain = { accept },
                dispatchBackground = Runnable::run, dispatchMain = main::addLast,
                scheduleDeadline = deadlines::addLast, removeDeadline = deadlines::remove
            ) {
                it.getOrThrow()
                events.add(AppFlowCryptoRegistry.getAccessType(key).name)
            }
        }

        AppFlowCryptoRegistry.setAccessType(key, CryptoAccessType.BIOMETRIC)
        try {
            prepare(true)
            deadlines.removeFirst().run()
            main.removeFirst().run()
            assertEquals(CryptoAccessType.BIOMETRIC, AppFlowCryptoRegistry.getAccessType(key))
            prepare(false)
            main.removeFirst().run()
            assertEquals(CryptoAccessType.BIOMETRIC, AppFlowCryptoRegistry.getAccessType(key))
            assertEquals(listOf("timeout"), events)
            prepare(true)
            assertEquals(CryptoAccessType.BIOMETRIC, AppFlowCryptoRegistry.getAccessType(key))
            main.removeFirst().run()
            assertEquals(listOf("timeout", CryptoAccessType.APP_FLOW.name), events)
        } finally {
            AppFlowCryptoRegistry.clear(key)
        }
    }
}
