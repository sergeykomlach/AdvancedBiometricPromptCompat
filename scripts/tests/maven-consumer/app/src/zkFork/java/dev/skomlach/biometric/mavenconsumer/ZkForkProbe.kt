package dev.skomlach.biometric.mavenconsumer

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import com.zkteco.android.biometric.module.fingerprintreader.ZKFingerService
import dev.skomlach.biometric.compat.custom.SoftwareBiometricProvider
import java.util.ServiceLoader

/** Explicit ADB smoke test. Never opens the USB reader or creates a biometric template. */
class ZkForkProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val results = Bundle()
        val outcome = runCatching {
            val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
            results.putLong("pageSize", pageSize)
            check(pageSize == 16384L) { "Expected 16 KiB pages" }
            val provider = ServiceLoader.load(SoftwareBiometricProvider::class.java).single()
            // Identify the published provider without keeping its class alive through a test reference.
            val moduleId = provider.moduleId
            check(moduleId == 1_962_625_682)
            results.putInt("moduleId", moduleId)
            results.putString("provider", provider.javaClass.name)
            for (name in listOf("zkalg12", "zkfinger10", "slkidcap", "zksensorcore")) {
                System.loadLibrary(name)
                results.putBoolean(name, true)
            }
            val status = ZKFingerService.init()
            results.putInt("init", status)
            check(status == 0) { "SDK initialization failed" }
            val cleanup = ZKFingerService.free()
            results.putInt("free", cleanup)
            check(cleanup == 0) { "SDK cleanup failed" }
        }
        outcome.exceptionOrNull()?.let { results.putString("failure", it.toString()) }
        finish(if (outcome.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, results)
    }
}
