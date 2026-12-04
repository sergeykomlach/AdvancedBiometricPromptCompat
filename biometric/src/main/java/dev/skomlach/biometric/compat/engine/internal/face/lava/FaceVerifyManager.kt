/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.compat.engine.internal.face.lava

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.IBinder
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.SettingsHelper
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val PRIZE_PACKAGE = "com.prize.faceunlock"
private const val PRIZE_SERVICE = "com.sensetime.faceunlock.service.PrizeFaceDetectService"

internal fun isTrustedPrizeFaceService(packageName: String?, className: String?, flags: Int): Boolean =
    packageName == PRIZE_PACKAGE && className == PRIZE_SERVICE &&
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

internal class FaceVerifyManager(private val context: Context) {
    companion object {
        private const val STARTUP_TIMEOUT_MS = 5_000L
        private val serviceComponent = ComponentName(PRIZE_PACKAGE, PRIZE_SERVICE)
        private val bindings = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "PrizeFaceBindings").apply { isDaemon = true }
        }
        // The vendor has one capture engine. Keep its calls serialized even across requests.
        private val vendorCalls = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(4)) { task ->
            Thread(task, "PrizeFaceVendorCalls").apply { isDaemon = true }
        }
    }

    @Volatile
    private var current: Request? = null
    private var legacyCallback: FaceUnlockCallback? = null

    @Synchronized
    internal fun startOwnedFaceVerify(callback: FaceUnlockCallback, onUnavailable: () -> Unit) {
        legacyCallback = null
        startRequest(callback, onUnavailable)
    }

    private fun startRequest(callback: FaceUnlockCallback, onUnavailable: () -> Unit) {
        retireCurrent(stopCapture = true)
        val request = Request(callback, onUnavailable)
        current = request
        ExecutorHelper.postDelayed(request.startupDeadline, STARTUP_TIMEOUT_MS)
        bindings.execute(request.bindTask)
    }

    @Synchronized
    fun stopFaceVerify() {
        legacyCallback = null
        retireCurrent(stopCapture = true)
    }

    @Synchronized
    fun unbindFaceVerifyService() {
        legacyCallback = null
        retireCurrent(stopCapture = false)
    }

    private fun retireCurrent(stopCapture: Boolean) {
        current?.let { request ->
            current = null
            request.callback = null
            request.onUnavailable = null
            ExecutorHelper.removeCallbacks(request.startupDeadline)
            request.startTask?.let(vendorCalls::remove)
            if (!bindings.remove(request.bindTask)) bindings.execute { request.close(stopCapture) }
        }
    }

    @Synchronized
    fun setFaceUnlockCallback(callback: FaceUnlockCallback?) {
        retireCurrent(stopCapture = true)
        legacyCallback = callback
    }

    @Synchronized
    fun bindFaceVerifyService() {
        val callback = legacyCallback ?: return
        if (current?.callback === callback) startFaceVerify()
        else startRequest(callback) {}
    }

    fun startFaceVerify() {
        val request = current ?: return
        request.submitVendor { if (current === request) request.restart() }
    }

    @Throws(Throwable::class)
    fun finalize() {
        stopFaceVerify()
    }

    private fun fail(request: Request) {
        val callback = synchronized(this) {
            if (current !== request) return
            request.onUnavailable.also { retireCurrent(stopCapture = true) }
        }
        callback?.invoke()
    }

    private inner class Request(
        @Volatile var callback: FaceUnlockCallback?,
        var onUnavailable: (() -> Unit)?
    ) : ServiceConnection {
        val startupDeadline = Runnable { fail(this) }
        val bindTask = Runnable { if (current === this) bind() }
        var startTask: Runnable? = null // Protected by the manager monitor.
        private var bindAttempted = false
        private var remote: IFaceVerifyService? = null // Published under the manager monitor.
        private var verificationRequested = false
        private var verificationStarted = false
        private var earlyResult: Pair<Int, String?>? = null
        private val vendorCallback = object : IFaceVerifyServiceCallback.Stub() {
            override fun sendRecognizeResult(resultId: Int, commandStr: String?) {
                synchronized(this@Request) {
                    if (!verificationRequested || current !== this@Request) return
                    if (verificationStarted) postResult(resultId, commandStr)
                    else if (earlyResult == null) earlyResult = resultId to commandStr
                }
            }
        }

        private fun postResult(code: Int, message: String?) {
            ExecutorHelper.post { if (current === this) callback?.onFaceVerifyChanged(code, message) }
        }

        fun submitVendor(task: Runnable) {
            try {
                vendorCalls.execute(task)
            } catch (_: RejectedExecutionException) {
                ExecutorHelper.post { fail(this) }
            }
        }

        private fun bind() {
            val intent = Intent().setComponent(serviceComponent)
            val accepted = runCatching {
                val resolved = context.packageManager.resolveService(intent, 0)?.serviceInfo
                if (!isTrustedPrizeFaceService(resolved?.packageName, resolved?.name,
                        resolved?.applicationInfo?.flags ?: 0) || current !== this
                ) return@runCatching false
                bindAttempted = true
                context.bindService(intent, this, Context.BIND_AUTO_CREATE)
            }.onFailure(BiometricLoggerImpl::e).getOrDefault(false)
            if (!accepted) ExecutorHelper.post { fail(this) }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(this@FaceVerifyManager) {
                if (current !== this || startTask != null) return
                val task = Runnable { startRemote(name, service) }
                startTask = task
                submitVendor(task)
            }
        }

        private fun startRemote(name: ComponentName, service: IBinder) {
            val endpoint = IFaceVerifyService.Stub.asInterface(service)
            if (name != serviceComponent || endpoint == null) {
                ExecutorHelper.post { fail(this) }
                return
            }
            synchronized(this@FaceVerifyManager) {
                if (current !== this) return
                remote = endpoint
            }
            runCatching {
                endpoint.registerCallback(vendorCallback)
                synchronized(this) {
                    if (current !== this) return
                    verificationRequested = true
                }
                endpoint.startVerify()
                synchronized(this) {
                    verificationStarted = true
                    earlyResult?.let { (code, message) -> postResult(code, message) }
                    earlyResult = null
                }
                ExecutorHelper.removeCallbacks(startupDeadline)
            }.onFailure { error ->
                BiometricLoggerImpl.e(error)
                ExecutorHelper.post { fail(this) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            ExecutorHelper.post { fail(this) }
        }

        override fun onBindingDied(name: ComponentName) {
            ExecutorHelper.post { fail(this) }
        }

        override fun onNullBinding(name: ComponentName) {
            ExecutorHelper.post { fail(this) }
        }

        fun restart() {
            val endpoint = synchronized(this@FaceVerifyManager) { remote }
            runCatching { endpoint?.startVerify() }.onFailure { error ->
                BiometricLoggerImpl.e(error)
                ExecutorHelper.post { fail(this) }
            }
        }

        fun close(stopCapture: Boolean) {
            val endpoint = synchronized(this@FaceVerifyManager) { remote.also { remote = null } }
            if (endpoint != null) submitVendor {
                if (stopCapture) runCatching { endpoint.stopVerify() }.onFailure(BiometricLoggerImpl::e)
                runCatching { endpoint.unregisterCallback(vendorCallback) }.onFailure(BiometricLoggerImpl::e)
            }
            // Local detach does not depend on the vendor acknowledging stop or unregister.
            if (bindAttempted) {
                bindAttempted = false
                runCatching { context.unbindService(this) }.onFailure(BiometricLoggerImpl::e)
            }
        }
    }

    val isFaceUnlockOn: Boolean
        get() = SettingsHelper.getInt(context, "prize_faceid_switch", 0) == 1
}
