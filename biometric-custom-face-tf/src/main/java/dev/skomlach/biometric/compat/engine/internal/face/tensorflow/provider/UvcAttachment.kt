package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.PreparationCallback
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** No serial-number reads, permission prompts or device opens during discovery. */
internal data class UvcAttachment(val name: String, val vendor: Int, val product: Int) {
    companion object {
        fun find(context: Context): UvcAttachment? {
            if (!Process.is64Bit()) return null
            return try {
                val manager = context.getSystemService(UsbManager::class.java) ?: return null
                manager.deviceList.values.asSequence().filter { it.isVideoInput() }
                    .sortedWith(compareByDescending<UsbDevice> { manager.hasPermission(it) }.thenBy { it.deviceName })
                    .firstOrNull()?.let { UvcAttachment(it.deviceName, it.vendorId, it.productId) }
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    fun current(manager: UsbManager): UsbDevice? = manager.deviceList[name]?.takeIf {
        it.deviceName == name && it.vendorId == vendor && it.productId == product && it.isVideoInput()
    }
}

private fun UsbDevice.isVideoInput(): Boolean {
    var control = false
    var stream = false
    for (i in 0 until interfaceCount) {
        val usb = getInterface(i)
        if (usb.interfaceClass != UsbConstants.USB_CLASS_VIDEO) continue
        when (usb.interfaceSubclass) {
            1 -> control = true // VideoControl
            2 -> for (j in 0 until usb.endpointCount) { // VideoStreaming
                val endpoint = usb.getEndpoint(j)
                if (endpoint.direction == UsbConstants.USB_DIR_IN &&
                    (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC ||
                        endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK)) stream = true
            }
        }
    }
    return control && stream
}

internal enum class UsbCameraAccess { GRANTED, DENIED, UNAVAILABLE, CANCELLED }

/** All resources are owned by one preparation and serialized on the FaceTF worker. */
internal class UvcPermissionRequest(
    private val context: Context,
    private val target: UvcAttachment,
    private val worker: Executor,
    private val callback: PreparationCallback,
    private val deliver: (UsbCameraAccess) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val action = "${context.packageName}.FACE_USB.${UUID.randomUUID()}"
    private val cancelled = AtomicBoolean()
    private var finished = false
    private var registered = false
    private var permission: PendingIntent? = null
    private val timeout = Runnable { worker.execute { complete(UsbCameraAccess.UNAVAILABLE) } }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == action || intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val answered = intent.action == action
                worker.execute { checkAccess(answered) }
            }
        }
    }

    fun start() {
        if (checkAccess(answered = false)) return
        if (!callback.onAwaitingUserAction(USB_TIMEOUT_MS, Runnable { cancel() })) {
            complete(UsbCameraAccess.UNAVAILABLE)
            return
        }
        if (cancelled.get()) return
        try {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            // The response is only a wake-up. Never trust extras or accept a different device.
            val reply = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            permission = reply
            if (checkAccess(answered = false)) return
            val manager = checkNotNull(context.getSystemService(UsbManager::class.java))
            val device = checkNotNull(target.current(manager))
            if (cancelled.get()) return
            main.postDelayed(timeout, USB_TIMEOUT_MS)
            manager.requestPermission(device, reply)
        } catch (_: RuntimeException) {
            complete(UsbCameraAccess.UNAVAILABLE)
        }
    }

    fun cancel() {
        cancelled.set(true)
        worker.execute { complete(UsbCameraAccess.CANCELLED) }
    }

    private fun checkAccess(answered: Boolean): Boolean {
        if (finished || cancelled.get()) return true
        val result = try {
            val manager = context.getSystemService(UsbManager::class.java)
            val device = manager?.let(target::current)
            when {
                device == null -> UsbCameraAccess.UNAVAILABLE
                SensorPrivacyCheck.cameraAccess() != SensorAccess.NO_BLOCK_REPORTED -> UsbCameraAccess.DENIED
                manager.hasPermission(device) -> UsbCameraAccess.GRANTED
                answered -> UsbCameraAccess.DENIED
                else -> return false
            }
        } catch (_: RuntimeException) {
            UsbCameraAccess.UNAVAILABLE
        }
        complete(result)
        return true
    }

    private fun complete(result: UsbCameraAccess) {
        if (finished) return
        finished = true
        main.removeCallbacks(timeout)
        if (registered) runCatching { context.unregisterReceiver(receiver) }
        permission?.cancel()
        deliver(if (cancelled.get()) UsbCameraAccess.CANCELLED else result)
    }
}

private const val USB_TIMEOUT_MS = 30_000L
