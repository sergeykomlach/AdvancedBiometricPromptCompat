/*
 *  Copyright (c) 2026 Sergey Komlach
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import android.content.Context
import android.hardware.usb.UsbDevice
import com.zkteco.android.biometric.core.device.ParameterHelper
import com.zkteco.android.biometric.core.device.TransportType
import com.zkteco.android.biometric.module.fingerprintreader.FingerprintCaptureListener
import com.zkteco.android.biometric.module.fingerprintreader.FingerprintSensor
import com.zkteco.android.biometric.module.fingerprintreader.ZKFingerService
import com.zkteco.android.biometric.module.fingerprintreader.exception.FingerprintException
import com.zkteco.zkfinger.FingerprintService
import com.zkteco.zkfinger.ZKFingerConfig
import dalvik.system.BaseDexClassLoader

/**
 * Source-level contract for the optional ZKTeco runtime. Its implementations remain opaque to
 * the rest of the provider, so an APK without the compile-only vendor runtime can fail closed.
 */
internal interface ZkFingerSdkBridge {
    interface Sensor

    fun hasNativeRuntime(): Boolean

    fun createSensor(context: Context, device: UsbDevice): Sensor

    fun setCaptureListener(
        sensor: Sensor,
        onExtracted: (ByteArray?) -> Unit,
        onExtractError: (Int) -> Unit
    )

    fun setExceptionListener(sensor: Sensor, onDeviceException: () -> Unit)

    fun open(sensor: Sensor, device: UsbDevice)

    fun startCapture(sensor: Sensor)

    fun stopCapture(sensor: Sensor)

    fun close(sensor: Sensor)

    fun destroy(sensor: Sensor)

    fun init(): Int

    fun free(): Int

    fun clear(): Int

    fun delete(id: String): Int

    fun verify(first: ByteArray, second: ByteArray): Int

    fun merge(first: ByteArray, second: ByteArray, third: ByteArray, merged: ByteArray): Int

    fun save(template: ByteArray, id: String): Int

    fun identify(template: ByteArray, result: ByteArray, threshold: Int, count: Int): Int

    companion object {
        fun loadOrNull(pageSize: Long, supports16k: Boolean): ZkFingerSdkBridge? =
            safelyCreateZkFingerSdkBridge(pageSize, supports16k) { DirectZkFingerSdkBridge() }
    }
}

/**
 * The only class that references ZKTeco types directly. If the consumer omits a vendor JAR or
 * runtime classes, the factory catches the linkage failure before it can escape provider loading.
 */
private class DirectZkFingerSdkBridge : ZkFingerSdkBridge {
    private companion object {
        // The vendor open(UsbDevice) overload operates on a single sensor at slot zero.
        const val CAPTURE_SLOT = 0
    }

    // JVM/ART may defer resolving method-body references. Resolve required API types while
    // still inside loadOrNull's LinkageError boundary, without starting USB/JNI work or using
    // reflective class lookup/invocation. Consumer rules retain this optional-linkage boundary.
    @Suppress("unused")
    private val requiredApiTypes = arrayOf(
        ParameterHelper::class.java,
        FingerprintSensor::class.java,
        ZKFingerService::class.java
    )

    override fun hasNativeRuntime(): Boolean = try {
        // The vendor loads the configured list from FingerprintService, on the SDK's class loader.
        val loader = FingerprintService::class.java.classLoader as? BaseDexClassLoader
        loader != null && !ZKFingerConfig.isOnlyCapture() &&
            hasZkFingerLibraries(ZKFingerConfig.getZKFingerLibName(), loader::findLibrary)
    } catch (_: LinkageError) {
        false
    } catch (_: RuntimeException) {
        false
    }

    private class DirectSensor(context: Context, parameters: Map<String, Any>) :
        FingerprintSensor(context, TransportType.USB, parameters), ZkFingerSdkBridge.Sensor {
        fun openAttachment(device: UsbDevice) {
            // open(UsbDevice) skips the initialization that configures model-specific interfaces.
            transportDevice.init()
            open(device)
        }
    }

    override fun createSensor(context: Context, device: UsbDevice): ZkFingerSdkBridge.Sensor {
        val parameters = hashMapOf<String, Any>(
            ParameterHelper.PARAM_KEY_VID to device.vendorId,
            ParameterHelper.PARAM_KEY_PID to device.productId
        )
        return DirectSensor(context, parameters)
    }

    override fun setCaptureListener(
        sensor: ZkFingerSdkBridge.Sensor,
        onExtracted: (ByteArray?) -> Unit,
        onExtractError: (Int) -> Unit
    ) {
        sensor.requireDirect().setFingerprintCaptureListener(
            CAPTURE_SLOT,
            object : FingerprintCaptureListener {
                override fun captureOK(image: ByteArray?) = Unit

                override fun captureError(error: FingerprintException?) = Unit

                override fun extractOK(template: ByteArray?) {
                    onExtracted(template)
                }

                override fun extractError(errorCode: Int) {
                    onExtractError(errorCode)
                }
            }
        )
    }

    override fun setExceptionListener(
        sensor: ZkFingerSdkBridge.Sensor,
        onDeviceException: () -> Unit
    ) {
        sensor.requireDirect().SetFingerprintExceptionListener { onDeviceException() }
    }

    override fun open(sensor: ZkFingerSdkBridge.Sensor, device: UsbDevice) {
        sensor.requireDirect().openAttachment(device)
    }

    override fun startCapture(sensor: ZkFingerSdkBridge.Sensor) {
        sensor.requireDirect().startCapture(CAPTURE_SLOT)
    }

    override fun stopCapture(sensor: ZkFingerSdkBridge.Sensor) {
        sensor.requireDirect().stopCapture(CAPTURE_SLOT)
    }

    override fun close(sensor: ZkFingerSdkBridge.Sensor) {
        sensor.requireDirect().close(CAPTURE_SLOT)
    }

    override fun destroy(sensor: ZkFingerSdkBridge.Sensor) {
        sensor.requireDirect().destroy()
    }

    override fun init(): Int = ZKFingerService.init()

    override fun free(): Int = ZKFingerService.free()

    override fun clear(): Int = ZKFingerService.clear()

    override fun delete(id: String): Int = ZKFingerService.del(id)

    override fun verify(first: ByteArray, second: ByteArray): Int = ZKFingerService.verify(
        ZkTemplate.checked(first), ZkTemplate.checked(second)
    )

    override fun merge(
        first: ByteArray,
        second: ByteArray,
        third: ByteArray,
        merged: ByteArray
    ): Int {
        require(merged.size == ZkTemplate.CAPACITY)
        return ZKFingerService.merge(
            ZkTemplate.checked(first), ZkTemplate.checked(second), ZkTemplate.checked(third), merged
        )
    }

    override fun save(template: ByteArray, id: String): Int = ZKFingerService.save(ZkTemplate.checked(template), id)

    override fun identify(
        template: ByteArray,
        result: ByteArray,
        threshold: Int,
        count: Int
    ): Int = ZKFingerService.identify(ZkTemplate.checked(template), result, threshold, count)

    private fun ZkFingerSdkBridge.Sensor.requireDirect(): DirectSensor =
        (this as? DirectSensor) ?: error("ZKFinger sensor belongs to another SDK bridge")
}

/** Resolve the USB SDK for this process ABI, including its alternative algorithm library. */
internal fun hasZkFingerLibraries(configured: String?, find: (String) -> String?): Boolean =
    !configured.isNullOrBlank() &&
        configured.split(',').all { it.isNotBlank() && find(it) != null } &&
        find("zksensorcore") != null && find("slkidcap") != null &&
        (find("zkalg12") != null || find("zkalg") != null)

internal fun safelyCreateZkFingerSdkBridge(
    pageSize: Long,
    supports16k: Boolean,
    create: () -> ZkFingerSdkBridge
): ZkFingerSdkBridge? = try {
    // Even a cleanup call can trigger vendor JNI initialization. Gate construction itself.
    if (pageSize == 4096L || (pageSize == 16384L && supports16k)) create() else null
} catch (_: LinkageError) {
    null
}
