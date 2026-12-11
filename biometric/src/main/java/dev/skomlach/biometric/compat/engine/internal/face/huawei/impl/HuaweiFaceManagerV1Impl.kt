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

package dev.skomlach.biometric.compat.engine.internal.face.huawei.impl

import android.os.CancellationSignal
import android.view.Surface
import com.huawei.facerecognition.FaceRecognizeManager
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class HuaweiFaceManagerV1Impl : HuaweiFaceManagerV1() {

    companion object {
        private const val FACE_AUTH_VERSION_V1 = 1
        private const val HUAWEI_OP_FAIL = -1
        private const val HUAWEI_OP_SUCCESS = 0
        private const val TAG = "HuaweiFaceManagerV1Impl"
        private const val TYPE_AUTH = FaceRecognizeManager.TYPE_CALLBACK_AUTH
        private const val SDK_START_TIMEOUT_MS = 5_000L
        private val sdkWorker = ThreadPoolExecutor(0, 1, 5L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "BiometricCompat-HuaweiFace").apply { isDaemon = true }
        }
        private val sdkWork = HuaweiFaceSdkWork(sdkWorker::execute, sdkWorker::remove,
            { ExecutorHelper.postDelayed(it, SDK_START_TIMEOUT_MS) }, ExecutorHelper::removeCallbacks)
    }

    init {
        HuaweiFaceRecognizeManager.createInstance()
    }

    override fun authenticate(callback: AuthenticatorCallback?, surface: Surface?) {
        if (callback != null) authenticateOwned(callback, surface, CancellationSignal())
    }

    internal fun authenticateOwned(
        callback: AuthenticatorCallback,
        surface: Surface?,
        owner: CancellationSignal,
        onSdkStart: () -> Unit = {}
    ) {
        val frManager = HuaweiFaceRecognizeManager.instance
        val vendor = HuaweiFaceRecognizeManager.fRManager
        val unavailable = HuaweiFaceRecognizeManager.HUAWEI_FACE_AUTH_ERROR_HW_UNAVAILABLE
        if (frManager == null || vendor == null) {
            ExecutorHelper.post { if (!owner.isCanceled) callback.onAuthenticationError(unavailable) }
            return
        }
        sdkWork.start(owner, { owner.isCanceled }) {
            val requestId = frManager.beginAuthentication(callback)
            HuaweiFaceSdkWork.Operation(
                start = {
                    if (frManager.isAuthenticationActive(requestId)) {
                        runCatching {
                            check(vendor.init() == HUAWEI_OP_SUCCESS) { "Huawei face SDK initialization failed" }
                            if (frManager.isAuthenticationActive(requestId)) {
                                onSdkStart()
                                vendor.authenticate(requestId, TYPE_AUTH, surface)
                            }
                        }.onFailure { error ->
                            e(error, TAG)
                            frManager.failAuthentication(requestId, unavailable)
                        }
                    }
                },
                retire = { frManager.cancelAuthentication(requestId) != null },
                stop = { cancelCapture ->
                    runCatching {
                        try {
                            if (cancelCapture) vendor.cancelAuthenticate(requestId)
                        } finally {
                            vendor.release()
                        }
                    }.onFailure { e(it, TAG) }
                },
                onStartTimeout = {
                    // A wedged SDK cannot start another capture just by submitting a retry.
                    if (!owner.isCanceled) callback.onAuthenticationError(unavailable)
                }
            )
        }
    }

    internal fun cancelOwned(owner: CancellationSignal) = sdkWork.cancel(owner)

    override fun cancel(): Int {
        if (HuaweiFaceRecognizeManager.instance == null) return HUAWEI_OP_FAIL
        sdkWork.cancel()
        return HUAWEI_OP_SUCCESS
    }

    override val version: Int
        get() = FACE_AUTH_VERSION_V1
    override val isHardwareDetected: Boolean
        get() = try {
            try {
                HuaweiFaceRecognizeManager.fRManager?.faceRecognitionAbility?.isFaceRecognitionSupport == true
            } catch (e: Throwable) {
                HuaweiFaceRecognizeManager.fRManager?.let {
                    return (it.hardwareSupportType and 1) !== 0
                }
                false
            }
        } catch (ignore: Throwable) {
            false
        }

    override fun hasEnrolledTemplates(): Boolean {
        return getEnrolledTemplates()?.isNotEmpty() == true
    }

    override fun getEnrolledTemplates(): IntArray? {
        return try {
            HuaweiFaceRecognizeManager.fRManager?.getEnrolledFaceIDs()
        } catch (ignore: Throwable) {
            null
        }
    }
}
