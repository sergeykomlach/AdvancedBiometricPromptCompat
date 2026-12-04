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

/*
See original thread
https://forum.xda-developers.com/showthread.php?p=25572510#post25572510
*/
package dev.skomlach.biometric.compat.engine.internal.face.facelock

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import dev.skomlach.biometric.compat.engine.internal.ServiceBindingState
import dev.skomlach.biometric.compat.utils.LockType.isBiometricWeakLivelinessEnabled
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.ReflectionTools.getClassFromPkg
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executor

@SuppressLint("PrivateApi")

class FaceLock {
    protected var mFaceLockService: Any? = null
    private var mServiceConnection: ServiceConnectionWrapper? = null
    protected var mMap = HashMap<IFaceLockCallback, Any>()
    private var flInterface: Class<*>? = null
    private var flInterfaceStub: Class<*>? = null
    private var flCallbackInterface: Class<*>? = null
    private var flCallbackInterfaceStub: Class<*>? = null
    private val pkg = "com.android.facelock"
    private val serviceBindingState = ServiceBindingState()

    private val context = AndroidContext.appContext

    companion object {
        private val TAG = FaceLock::class.java.simpleName
    }

    init {
        val FACELOCK_INTERFACE = "com.android.internal.policy.IFaceLockInterface"
        val FACELOCK_CALLBACK = "com.android.internal.policy.IFaceLockCallback"

//        <permission android:name="com.google.android.gms.auth.permission.FACE_UNLOCK" android:protectionLevel="signature"/>
//        <uses-permission android:name="com.google.android.gms.auth.permission.FACE_UNLOCK"/>
//        val TRUSTEDFACE_INTERFACE = "com.android.facelock.ITrustedFaceInterface"
//        val TRUSTEDFACE_CALLBACK = "com.android.facelock.ITrustedFaceCallback"
        try {
            flInterface = getClassFromPkg(pkg, FACELOCK_INTERFACE)
            flInterfaceStub = getClassFromPkg(pkg, "$FACELOCK_INTERFACE\$Stub")
            flCallbackInterface = getClassFromPkg(pkg, FACELOCK_CALLBACK)
            flCallbackInterfaceStub = getClassFromPkg(pkg, "$FACELOCK_CALLBACK\$Stub")
        } catch (ignored: Throwable) {
//            try {
//                flInterface = getClassFromPkg(pkg, TRUSTEDFACE_INTERFACE)
//                flInterfaceStub = getClassFromPkg(pkg, "$TRUSTEDFACE_INTERFACE\$Stub")
//                flCallbackInterface = getClassFromPkg(pkg, TRUSTEDFACE_CALLBACK)
//                flCallbackInterfaceStub = getClassFromPkg(pkg, "$TRUSTEDFACE_CALLBACK\$Stub")
//            } catch (ignored2: Throwable) {
//            }
        }
        if (flCallbackInterfaceStub == null) {
            throw RuntimeException(TAG + " not supported")
        }
    }

    fun bind(connection: ServiceConnection): Boolean = bind(connection, null)

    internal fun bind(connection: ServiceConnection, callbackExecutor: Executor?): Boolean {
        d(TAG + " bind to service")
        if (serviceBindingState.isBindingActive()) return true
        try {
            if (mServiceConnection == null)
                mServiceConnection = ServiceConnectionWrapper(connection, callbackExecutor)
            val intent = Intent()
            intent.setPackage(pkg)
            val bindAccepted = context
                .bindService(intent, mServiceConnection ?: return false, Context.BIND_AUTO_CREATE)
            serviceBindingState.recordBindResult(bindAccepted)
            if (!bindAccepted) mServiceConnection = null
            return bindAccepted
        } catch (e: Throwable) {
            serviceBindingState.recordBindResult(false)
            mServiceConnection = null
            return false
        }
    }

    fun unbind() {
        d(TAG + " unbind from service")
        val connection = mServiceConnection
        mServiceConnection = null
        mFaceLockService = null
        if (serviceBindingState.consumeUnbindRequest()) {
            try {
                connection?.let {
                    context.unbindService(it)
                }
            } catch (e: IllegalArgumentException) {
                e(e, TAG + " unbind failed")
            } catch (e: SecurityException) {
                e(e, TAG + " unbind failed")
            }
        }
    }

    @Throws(
        RemoteException::class,
        IllegalArgumentException::class,
        IllegalAccessException::class,
        InvocationTargetException::class,
        NoSuchMethodException::class
    )
    fun startUi(token: IBinder?, x: Int, y: Int, width: Int, height: Int) {
        d(TAG + " startUi")
        try {
            val method = flInterface?.getMethod("start")
            method?.invoke(mFaceLockService)
            return
        } catch (ignore: Throwable) {
        }
        //newer API
        try {
            val method = flInterface?.getMethod(
                "startUi",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            method?.invoke(
                mFaceLockService,
                token,
                x,
                y,
                width,
                height,
                isBiometricWeakLivelinessEnabled(context)
            )
            return
        } catch (ignore: Throwable) {
        }
        try {
            //older API's
            val method = flInterface?.getMethod(
                "startUi",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method?.invoke(mFaceLockService, token, x, y, width, height)
        } catch (ignore: Throwable) {
        }
    }

    @Throws(
        RemoteException::class,
        IllegalArgumentException::class,
        IllegalAccessException::class,
        InvocationTargetException::class,
        NoSuchMethodException::class
    )
    fun stopUi() {
        d(TAG + " stopUi")
        try {
            flInterface?.getMethod("stop")?.invoke(mFaceLockService)
            return
        } catch (ignore: Throwable) {
        }
        try {
            flInterface?.getMethod("stopUi")?.invoke(mFaceLockService)
        } catch (ignore: Throwable) {
        }
    }

    @Throws(
        NoSuchMethodException::class,
        ClassNotFoundException::class,
        IllegalArgumentException::class,
        IllegalAccessException::class,
        InvocationTargetException::class,
        InstantiationException::class
    )
    fun registerCallback(cb: IFaceLockCallback) {
        d(TAG + " registerCallback")
        val c = getClassFromPkg(pkg, flCallbackInterface?.name + "\$Stub\$Proxy")
            .getDeclaredConstructor(IBinder::class.java)
        val isAccessible = c.isAccessible
        try {
            if (!isAccessible) c.isAccessible = true
            val callbacks = c.newInstance(CallBackBinder(cb))
            flInterface?.getMethod("registerCallback", flCallbackInterface)
                ?.invoke(mFaceLockService, callbacks)
            mMap[cb] = callbacks
        } finally {
            if (!isAccessible) c.isAccessible = false
        }
    }

    @Throws(
        RemoteException::class,
        IllegalArgumentException::class,
        IllegalAccessException::class,
        InvocationTargetException::class,
        NoSuchMethodException::class
    )
    fun unregisterCallback(cb: IFaceLockCallback) {
        d(TAG + " unregisterCallback")
        val callback = mMap.remove(cb) ?: return
        val service = mFaceLockService ?: return
        flInterface?.getMethod("unregisterCallback", flCallbackInterface)
            ?.invoke(service, callback)
    }

    private inner class ServiceConnectionWrapper(
        private val mServiceConnection: ServiceConnection,
        private val callbackExecutor: Executor?
    ) :
        ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            forward { forwardConnected(name, service) }
        }

        private fun forwardConnected(name: ComponentName, service: IBinder) {
            if (this@FaceLock.mServiceConnection !== this) return
            d(TAG + " service connected to $name")
            try {
                mFaceLockService = checkNotNull(flInterfaceStub?.getMethod("asInterface", IBinder::class.java)
                    ?.invoke(null, service)) { "FaceLock binder proxy is unavailable" }
            } catch (error: Exception) {
                e(error, TAG)
                forwardDisconnected(name)
                return
            }
            mServiceConnection.onServiceConnected(name, service)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            forward { forwardDisconnected(name) }
        }

        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

        private fun forwardDisconnected(name: ComponentName) {
            if (this@FaceLock.mServiceConnection !== this) return
            d(TAG + " service disconnected from $name")
            mFaceLockService = null
            mServiceConnection.onServiceDisconnected(name)
        }

        private fun forward(action: () -> Unit) {
            val task = Runnable(action)
            if (callbackExecutor == null) task.run() else callbackExecutor.execute(task)
        }
    }

    private inner class CallBackBinder(private val mCallback: IFaceLockCallback) : Binder() {
        private val events = HashMap<Int, FaceLockCallbackEvent>()
        private val descriptor = checkNotNull(flCallbackInterface).name

        @Throws(RemoteException::class)
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            val event = events[code] ?: return super.onTransact(code, data, reply, flags)
            data.enforceInterface(descriptor)
            val callback = event.capture(mCallback) { data.readInt() }
            ExecutorHelper.post {
                try {
                    callback()
                } catch (error: Exception) {
                    e(error, TAG)
                } catch (error: LinkageError) {
                    e(error, TAG)
                }
            }
            reply?.writeNoException()
            return true
        }

        init {
            attachInterface(null, descriptor)
            for (event in FaceLockCallbackEvent.entries) {
                try {
                    // Resolve only the two known vendor AIDL variants, never local callback methods.
                    if (event == FaceLockCallbackEvent.TIMED_WAKE) {
                        flCallbackInterface?.getMethod("pokeWakelock", Int::class.javaPrimitiveType)
                    } else if (event == FaceLockCallbackEvent.WAKE) {
                        try {
                            flCallbackInterface?.getMethod("pokeWakelock", Int::class.javaPrimitiveType)
                            continue
                        } catch (_: NoSuchMethodException) {
                            flCallbackInterface?.getMethod("pokeWakelock")
                        }
                    }
                    val field = checkNotNull(flCallbackInterfaceStub)
                        .getDeclaredField("TRANSACTION_" + event.wireName)
                    val wasAccessible = field.isAccessible
                    try {
                        field.isAccessible = true
                        events[field.getInt(null)] = event
                    } finally {
                        field.isAccessible = wasAccessible
                    }
                } catch (_: NoSuchFieldException) {
                    // Optional callbacks differ between vendor versions.
                } catch (_: NoSuchMethodException) {
                    // The alternate wake-lock signature is handled by the other event.
                } catch (error: Exception) {
                    e(error, TAG)
                } catch (error: LinkageError) {
                    e(error, TAG)
                }
            }
        }
    }
}
