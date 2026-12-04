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

package dev.skomlach.biometric.compat.engine.internal.face.facelock

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.IBinder
import android.os.PowerManager
import android.os.RemoteException
import android.view.View
import dev.skomlach.biometric.compat.biometricErrorWithCodeDescription
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference


class FaceLockHelper(private val faceLockInterface: FaceLockInterface) {
    private val worker = newSoftwareBiometricWorker("LegacyFaceLock")
    private val generation = AtomicLong()
    private val pendingStartup = AtomicReference<Startup?>()
    private var activeInterface = faceLockInterface
    private var mFaceLock: FaceLock? = null
    private var mFaceLockServiceRunning = false
    private var mBoundToFaceLockService = false
    private var mCallback: IFaceLockCallback? = null
    private var mServiceConnection: ServiceConnection? = null
    private val hasHardware: Boolean
    private val context = AndroidContext.appContext

    companion object {
        const val FACELOCK_UNABLE_TO_BIND = 1
        const val FACELOCK_API_NOT_FOUND = 2
        const val FACELOCK_CANNT_START = 3
        const val FACELOCK_NOT_SETUP = 4
        const val FACELOCK_CANCELED = 5
        const val FACELOCK_NO_FACE_FOUND = 6
        const val FACELOCK_FAILED_ATTEMPT = 7
        const val FACELOCK_TIMEOUT = 8
        private const val STARTUP_TIMEOUT_MS = 5_000L
        protected val TAG = FaceLockHelper::class.java.simpleName
        fun getMessage(code: Int): String {
            return when (code) {
                FACELOCK_UNABLE_TO_BIND -> "Unable to bind to FaceId"
                FACELOCK_API_NOT_FOUND -> TAG + ". not found"
                FACELOCK_CANNT_START -> "Can not start FaceId"
                FACELOCK_NOT_SETUP -> TAG + ". not set up"
                FACELOCK_CANCELED -> TAG + ". canceled"
                FACELOCK_NO_FACE_FOUND -> "No face found"
                FACELOCK_FAILED_ATTEMPT -> "Failed attempt"
                FACELOCK_TIMEOUT -> "Timeout"
                else -> biometricErrorWithCodeDescription(code)
            }
        }
    }

    init {
        mFaceLock = try {
            FaceLock()
        } catch (e: Throwable) {
            null
        }
        hasHardware = mFaceLock != null
    }

    fun faceUnlockAvailable(): Boolean {
        return hasHardware
    }


    fun destroy() = stopFaceLock()


    fun initFacelock() = initFacelock(faceLockInterface)

    @Synchronized
    internal fun initFacelock(faceLockInterface: FaceLockInterface) {
        val attempt = generation.incrementAndGet()
        val startup = Startup(attempt, faceLockInterface)
        pendingStartup.getAndSet(startup)?.let { ExecutorHelper.removeCallbacks(it.timeout) }
        ExecutorHelper.postDelayed(startup.timeout, STARTUP_TIMEOUT_MS)
        worker.execute { if (generation.get() == attempt) bind(startup) }
    }

    private fun deliver(attempt: Long, action: () -> Unit) {
        ExecutorHelper.post { if (generation.get() == attempt) action() }
    }

    private inner class Startup(val attempt: Long, val client: FaceLockInterface) {
        val timeout = Runnable {
            val retiredGeneration = synchronized(this@FaceLockHelper) {
                if (!pendingStartup.compareAndSet(this, null)) return@Runnable
                generation.incrementAndGet()
            }
            worker.execute { if (generation.get() == retiredGeneration) closeFaceLock() }
            if (generation.get() == retiredGeneration) client.onError(FACELOCK_UNABLE_TO_BIND, getMessage(FACELOCK_UNABLE_TO_BIND))
        }

        fun finish(action: () -> Unit): Boolean {
            if (!pendingStartup.compareAndSet(this, null)) return false
            ExecutorHelper.removeCallbacks(timeout)
            deliver(attempt, action)
            return true
        }

        fun fail(code: Int): Boolean = finish { client.onError(code, getMessage(code)) }
    }

    private fun bind(startup: Startup) {
        val attempt = startup.attempt
        val faceLockInterface = startup.client
        closeFaceLock()
        if (generation.get() != attempt) return
        activeInterface = faceLockInterface

        d(TAG + ".initFacelock")
        try {
            val callback = object : IFaceLockCallback {

                var screenLock: PowerManager.WakeLock? = null

                @Throws(RemoteException::class)
                override fun unlock() = handle {
                    d(TAG + ".IFaceIdCallback.unlock")
                    closeFaceLock()
                    d(TAG + ".IFaceIdCallback.exec onAuthorized")
                    deliver(attempt) { faceLockInterface.onAuthorized() }
                }

                @Throws(RemoteException::class)
                override fun cancel() = handle {
                    d(TAG + ".IFaceIdCallback.cancel")
                    if (mBoundToFaceLockService) {
                        d(TAG + ".timeout")
                        if (screenLock?.isHeld == true) {
                            screenLock?.release()
                        }
                        closeFaceLock()
                        deliver(attempt) { faceLockInterface.onError(FACELOCK_TIMEOUT, getMessage(FACELOCK_TIMEOUT)) }
                    }
                }

                @Throws(RemoteException::class)
                override fun reportFailedAttempt() = handle {
                    d(TAG + ".IFaceIdCallback.reportFailedAttempt")
                    deliver(attempt) { faceLockInterface.onError(FACELOCK_FAILED_ATTEMPT, getMessage(FACELOCK_FAILED_ATTEMPT)) }
                }

                @Throws(RemoteException::class)
                override fun exposeFallback() = handle {
                    d(TAG + ".IFaceIdCallback.exposeFallback")
                }

                override fun pokeWakelock(millis: Int) = handle {
                    d(TAG + ".IFaceIdCallback.pokeWakelock1")
                    try {
                        val pm =
                            context.getSystemService(Context.POWER_SERVICE) as PowerManager?
                        screenLock = pm
                            ?.newWakeLock(
                                PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.SCREEN_DIM_WAKE_LOCK,
                                javaClass.name
                            )
                        if (screenLock?.isHeld == true) {
                            screenLock?.release()
                        }
                        screenLock?.acquire(millis.toLong())

                    } catch (e: Throwable) {
                        e(e, TAG)
                    }
                }

                @Throws(RemoteException::class)
                override fun pokeWakelock() = handle {
                    d(TAG + ".IFaceIdCallback.pokeWakelock2")
                    try {
                        val pm =
                            context.getSystemService(Context.POWER_SERVICE) as PowerManager?
                        screenLock = pm
                            ?.newWakeLock(
                                PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.SCREEN_DIM_WAKE_LOCK,
                                javaClass.name
                            )
                        if (screenLock?.isHeld == true) {
                            screenLock?.release()
                        }
                        screenLock?.acquire(25000L)

                    } catch (e: Throwable) {
                        e(e, TAG)
                    }
                }

                private fun handle(action: () -> Unit) {
                    worker.execute { if (generation.get() == attempt && mCallback === this) action() }
                }
            }
            mCallback = callback
            mServiceConnection = object : ServiceConnection {
                override fun onServiceDisconnected(name: ComponentName) {
                    if (mServiceConnection !== this || generation.get() != attempt) return
                    d(TAG + ".ServiceConnection.onServiceDisconnected")
                    mFaceLockServiceRunning = false
                    if (!startup.fail(FACELOCK_UNABLE_TO_BIND)) {
                        deliver(attempt) { faceLockInterface.onDisconnected() }
                    }
                    closeFaceLock()
                }

                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (mServiceConnection !== this || generation.get() != attempt) return
                    d(TAG + ".ServiceConnection.onServiceConnected")
                    mBoundToFaceLockService = true
                    try {
                        mFaceLock?.registerCallback(callback)
                    } catch (error: Exception) {
                        e((error as? InvocationTargetException)?.targetException ?: error, TAG)
                        startup.fail(FACELOCK_UNABLE_TO_BIND)
                        closeFaceLock()
                        return
                    }
                    if (mServiceConnection === this) startup.finish { faceLockInterface.onConnected() }
                }
            }
            if (mFaceLock?.bind(checkNotNull(mServiceConnection), worker) != true) {
                startup.fail(FACELOCK_UNABLE_TO_BIND)
                closeFaceLock()
            }
        } catch (e: Exception) {
            e(e, TAG + "Caught exception creating FaceId: $e")
            startup.fail(FACELOCK_API_NOT_FOUND)
            closeFaceLock()
        }
    }

    // Tells the FaceId service to stop displaying its UI and stop recognition

    @Synchronized
    fun stopFaceLock() {
        val attempt = generation.incrementAndGet()
        pendingStartup.getAndSet(null)?.let { ExecutorHelper.removeCallbacks(it.timeout) }
        worker.execute { if (generation.get() == attempt) closeFaceLock() }
    }

    private fun closeFaceLock() {

        d(TAG + ".stopFaceLock")
        val callback = mCallback
        mCallback = null
        mServiceConnection = null
        activeInterface = faceLockInterface
        if (mFaceLockServiceRunning) {
            try {
                d(TAG + ".Stopping FaceId")
                mFaceLock?.stopUi()
            } catch (e: Exception) {
                e(e, TAG + "Caught exception stopping FaceId: $e")
            }
            mFaceLockServiceRunning = false
        }
        if (callback != null) {
            try { mFaceLock?.unregisterCallback(callback) } catch (e: Exception) { e(e, TAG) }
        }
        mFaceLock?.unbind()
        if (mBoundToFaceLockService) {
            d(TAG + ".FaceId.unbind()")
        }
        mBoundToFaceLockService = false

    }

    // Tells the FaceId service to start displaying its UI and perform recognition
    private fun startFaceAuth(attempt: Long, token: IBinder?, rect: Rect) {
        d(TAG + ".startFaceLock")
        val callbacks = activeInterface
        val callback = mCallback ?: return
        if (!mFaceLockServiceRunning) {
            try {
                d(TAG + ".Starting FaceId")
                d(TAG + " rect: $rect")
                mFaceLock?.startUi(
                    token,
                    rect.left, rect.top,
                    rect.width(), rect.height()
                )
            } catch (e: Exception) {
                e(e, TAG + ("Caught exception starting FaceId: " + e.message))
                if (mCallback === callback) deliver(attempt) {
                    callbacks.onError(FACELOCK_CANNT_START, getMessage(FACELOCK_CANNT_START))
                }
                return
            }
            mFaceLockServiceRunning = true
        } else {
            e(TAG + ".startFaceLock() attempted while running")
        }
    }


    fun startFaceLockWithUi(view: View?) {
        if (view == null) return
        val attempt = generation.get()
        val rect = Rect()
        view.getGlobalVisibleRect(rect)
        val token = view.windowToken
        worker.execute { if (generation.get() == attempt) startFaceAuth(attempt, token, rect) }
    }
}
