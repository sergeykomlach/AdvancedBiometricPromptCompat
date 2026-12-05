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

package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dev.skomlach.biometric.compat.engine.internal.ServiceBindingState
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiServiceConnectionState.CONNECTED
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiServiceConnectionState.CONNECTING
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiServiceConnectionState.IDLE
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiServiceConnectionState.RELEASED
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.wrapper.BiometricConnect
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class BiometricClient {
    companion object {
        private const val LOG_TAG = "BiometricClient"
    }

    private val accessLock_ = ReentrantLock()
    private var mCallbackThread: HandlerThread? = null
    private var mClientLister: ClientLister? = null
    private var mConnectHandler: ConnectHandler? = null
    private var mHandler: Handler? = null
    private var mMainThread: HandlerThread? = null
    private var mReplyMessager: Messenger? = null
    private var mSendMessager: Messenger? = null
    private var mServiceCallback: ServiceCallback? = null
    private var mServiceConnectStatus = IDLE
    private var mServiceConnection: MyServiceConnection? = null
    private val serviceBindingState = ServiceBindingState()
    private var mTagInfo: String? = null
    @Volatile
    private var replayReadyLatch_: CountDownLatch? = null
    private var serviceReadyLatch_: CountDownLatch? = null
    private val context = AndroidContext.appContext

    init {
        var stringBuilder = StringBuilder()
        stringBuilder.append("BiometricMainThread_")
        stringBuilder.append(mTagInfo)
        mMainThread = HandlerThread(stringBuilder.toString())
        mMainThread?.let {
            it.start()
            mHandler = MyHandler(it.looper)
        }

        mTagInfo = context.toString()

        stringBuilder = StringBuilder()
        stringBuilder.append("BiometricClientCBThread_")
        stringBuilder.append(mTagInfo)
        mCallbackThread = HandlerThread(stringBuilder.toString())
        mCallbackThread?.let {
            it.start()
            mConnectHandler = ConnectHandler(it.looper)
        }

        mReplyMessager = Messenger(mConnectHandler)
        BiometricConnect.syncDebugLog()
        val stringBuilder2 = StringBuilder()
        stringBuilder2.append(":")
        stringBuilder2.append(mTagInfo)
        stringBuilder2.append(":BiometricClient MainThread id:")
        stringBuilder2.append(mMainThread?.id)
        stringBuilder2.append(" CallbackThread id:")
        stringBuilder2.append(mCallbackThread?.id)
        d(LOG_TAG, stringBuilder2.toString())
    }

    /* Access modifiers changed, original: protected */
    @Throws(Throwable::class)
    fun finalize() {
        val stringBuilder = StringBuilder()
        stringBuilder.append(":")
        stringBuilder.append(mTagInfo)
        stringBuilder.append(":finalize")
        d(LOG_TAG, stringBuilder.toString())
        handle_releaseService()
    }

    private fun release() {
        if (mHandler != null) {
            val stringBuilder = StringBuilder()
            stringBuilder.append(":")
            stringBuilder.append(mTagInfo)
            stringBuilder.append(":release")
            d(LOG_TAG, stringBuilder.toString())
            var handlerThread = mCallbackThread
            if (handlerThread != null) {

                mCallbackThread?.looper?.quit()

                mCallbackThread?.quit()
                mCallbackThread = null
            }
            mConnectHandler = null
            mReplyMessager = null
            handlerThread = mMainThread
            if (handlerThread != null) {
                mMainThread?.looper?.quit()

                mMainThread?.quit()
                mMainThread = null
            }
            mHandler = null
        }
    }

    fun startService(cb: ServiceCallback?) {
        accessLock_.withLock {
            val handler = mHandler ?: return
            if (!mServiceConnectStatus.canStart) return
            mServiceCallback = cb
            mServiceConnectStatus = CONNECTING
            if (!handler.sendEmptyMessage(5000)) {
                mServiceConnectStatus = IDLE
                return
            }
            sendBundle(0, Bundle().apply { putString("info", mTagInfo) })
        }
    }

    private fun removeAllMessage() {
        if (mHandler != null) {
            val stringBuilder = StringBuilder()
            val str = ":"
            stringBuilder.append(str)
            stringBuilder.append(mTagInfo)
            stringBuilder.append(":removeAllMessage")
            val stringBuilder2 = stringBuilder.toString()
            val str2 = LOG_TAG
            d(str2, stringBuilder2)
            for (arg in 5000..5003) {
                while (mHandler?.hasMessages(arg) == true) {
                    val stringBuilder3 = StringBuilder()
                    stringBuilder3.append(str)
                    stringBuilder3.append(mTagInfo)
                    stringBuilder3.append(":removeAllMessage arg：")
                    stringBuilder3.append(arg)
                    d(str2, stringBuilder3.toString())
                    mHandler?.removeMessages(arg)
                }
            }
        }
    }

    fun releaseService(cb: ServiceCallback?) {
        val stringBuilder = StringBuilder()
        stringBuilder.append(":")
        stringBuilder.append(mTagInfo)
        stringBuilder.append(":releaseService  mServiceConnectStatus:")
        stringBuilder.append(mServiceConnectStatus)
        d(LOG_TAG, stringBuilder.toString())
        removeAllMessage()
        sendCommand(2)
        mHandler?.sendEmptyMessage(5001)
    }

    fun getServiceVersion(module_id: Int, l: ClientLister?) {
        if (BiometricConnect.DEBUG_LOG) {
            val stringBuilder = StringBuilder()
            stringBuilder.append(":")
            stringBuilder.append(mTagInfo)
            stringBuilder.append(":getServiceVersion module_id:")
            stringBuilder.append(module_id)
            d(LOG_TAG, stringBuilder.toString())
        }
        mClientLister = l
        val msg = Message.obtain(mHandler)
        msg.what = 5002
        msg.arg1 = module_id
        mHandler?.sendMessage(msg)
    }

    @JvmOverloads
    fun sendCommand(cmd: Int, arg: Int = 0) = queueCommand(cmd, arg, null)

    internal fun authenticationChannel(callback: ServiceCallback): AuthenticationChannel {
        val looper = checkNotNull(mConnectHandler).looper
        val reply = Messenger(ConnectHandler(looper, callback))
        return AuthenticationChannel { command -> queueCommand(command, 0, reply) }
    }

    internal class AuthenticationChannel(private val send: (Int) -> Unit) {
        fun sendCommand(command: Int) = send(command)
    }

    private fun queueCommand(cmd: Int, arg: Int, reply: Messenger?) {
        val z = BiometricConnect.DEBUG_LOG
        val str = ":Send MSG: sendCommand cmd:"
        val str2 = ":"
        val str3 = LOG_TAG
        if (z) {
            val stringBuilder = StringBuilder()
            stringBuilder.append(str2)
            stringBuilder.append(mTagInfo)
            stringBuilder.append(str)
            stringBuilder.append(cmd)
            stringBuilder.append(",arg:")
            stringBuilder.append(arg)
            d(str3, stringBuilder.toString())
        }
        val msg = Message.obtain()
        msg.what = 1001
        msg.arg1 = cmd
        msg.arg2 = arg
        msg.replyTo = reply
        val msg_cmd = Message.obtain(mHandler, 5003)
        msg_cmd.obj = msg
        mHandler?.sendMessage(msg_cmd)
        if (BiometricConnect.DEBUG_LOG) {
            val stringBuilder2 = StringBuilder()
            stringBuilder2.append(str2)
            stringBuilder2.append(mTagInfo)
            stringBuilder2.append(str)
            stringBuilder2.append(cmd)
            stringBuilder2.append(" ok")
            d(str3, stringBuilder2.toString())
        }
    }

    fun sendBundle(key: Int, bundle: Bundle) {
        if (BiometricConnect.DEBUG_LOG) {
            val stringBuilder = StringBuilder()
            stringBuilder.append(":")
            stringBuilder.append(mTagInfo)
            stringBuilder.append(":Send MSG: sendBundle key:")
            stringBuilder.append(key)
            d(LOG_TAG, stringBuilder.toString())
        }
        val msg = Message.obtain()
        msg.what = 1002
        bundle.putInt("tag", key)
        msg.data = bundle
        val msg_cmd = Message.obtain(mHandler, 5003)
        msg_cmd.obj = msg
        mHandler?.sendMessage(msg_cmd)
    }

    @SuppressLint("WrongConstant")
    private fun handle_startService() {
        val servicePackage = resolveMiuiServicePackage(BiometricConnect.SERVICE_PACKAGE_NAME)
        val intent = Intent(MIUI_FACE_SERVICE_ACTION).setPackage(servicePackage)
        val component = try {
            val resolved = context.packageManager.resolveService(intent, 0)?.serviceInfo
            if (isTrustedMiuiFaceService(servicePackage, resolved?.packageName, resolved?.name,
                    resolved?.applicationInfo?.flags ?: 0)
            ) ComponentName(servicePackage, checkNotNull(resolved?.name)) else null
        } catch (error: RuntimeException) {
            e(error)
            null
        }

        val connection = component?.let(::MyServiceConnection)
        val ready = CountDownLatch(1)
        val accepted = accessLock_.withLock {
            if (mServiceConnectStatus != CONNECTING) return
            if (component == null || connection == null) {
                mServiceConnectStatus = IDLE
                return
            }
            mServiceConnection = connection
            serviceReadyLatch_ = ready
            val bound = try {
                context.bindService(intent.setComponent(component), connection, 65)
            } catch (error: RuntimeException) {
                e(error)
                false
            }
            serviceBindingState.recordBindResult(bound)
            if (!bound) abandonPendingConnection()
            bound
        }
        if (!accepted) return
        val connected = try {
            ready.await(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!connected) {
            accessLock_.withLock {
                if (mServiceConnection === connection && mServiceConnectStatus == CONNECTING) {
                    abandonPendingConnection()
                }
            }
        }
    }

    private fun handle_releaseService(connection: MyServiceConnection? = null) {
        val callback = accessLock_.withLock {
            if (mServiceConnectStatus == RELEASED ||
                (connection != null && mServiceConnection !== connection)) return
            val callback = mServiceCallback
            mServiceConnectStatus = RELEASED
            mServiceCallback = null
            mSendMessager = null
            serviceReadyLatch_?.countDown()
            serviceReadyLatch_ = null
            replayReadyLatch_?.countDown()
            unbindMiuiServiceIfRequested()
            release()
            callback
        }
        callback?.onBiometricServiceDisconnected()
    }

    // Called with the lock held so a competing start cannot replace the connection being retired.
    private fun abandonPendingConnection() {
        unbindMiuiServiceIfRequested()
        serviceReadyLatch_?.countDown()
        serviceReadyLatch_ = null
        mServiceConnectStatus = IDLE
    }

    private fun unbindMiuiServiceIfRequested() {
        if (!serviceBindingState.consumeUnbindRequest()) return
        val connection = mServiceConnection
        mServiceConnection = null
        try {
            connection?.let(context::unbindService)
        } catch (error: RuntimeException) {
            e(error)
        }
    }

    private fun handle_getServiceVersion(module_id: Int) {
        sendAndAwaitReply(Message.obtain(null, 1000, module_id, 0), "getServiceVersion")
    }

    private fun handle_sendService(msg: Message) {
        sendAndAwaitReply(msg, "sendService")
    }

    private fun sendAndAwaitReply(message: Message, operation: String) {
        val reply = CountDownLatch(1)
        val messenger = accessLock_.withLock {
            if (mServiceConnectStatus != CONNECTED) return@withLock null
            mSendMessager?.also {
                if (message.replyTo == null) message.replyTo = mReplyMessager
                replayReadyLatch_ = reply
            }
        }
        if (messenger == null) {
            d(LOG_TAG, ":$mTagInfo:$operation service not connected")
            return
        }
        try {
            messenger.send(message)
            if (!reply.await(2, TimeUnit.SECONDS)) {
                d(LOG_TAG, ":$mTagInfo:$operation timed out (cmd=${message.arg1}, arg=${message.arg2})")
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            e(error)
        } catch (error: Exception) {
            e(error)
        } finally {
            accessLock_.withLock {
                if (replayReadyLatch_ === reply) replayReadyLatch_ = null
            }
        }
    }

    interface ClientLister {
        fun onVersion(f: Float, f2: Float)
    }

    interface ServiceCallback {
        fun onBiometricBundleCallback(i: Int, i2: Int, bundle: Bundle)
        fun onBiometricEventCallback(i: Int, i2: Int, i3: Int, i4: Int)
        fun onBiometricEventClassLoader(bundle: Bundle)
        fun onBiometricServiceConnected()
        fun onBiometricServiceDisconnected()
    }

    private inner class ConnectHandler(
        looper: Looper,
        private val ownedCallback: ServiceCallback? = null
    ) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            val callback = accessLock_.withLock {
                if (mServiceConnectStatus != CONNECTED) return
                ownedCallback ?: mServiceCallback
            } ?: return
            val waitingReply = replayReadyLatch_
            if (msg.what == 9999) {
                waitingReply?.countDown()
                return
            }
            try {
                val bundle = msg.data
                bundle.classLoader = BiometricConnect::class.java.classLoader
                val replyExpected = !bundle.getBoolean(BiometricConnect.MSG_REPLY_NO_SEND_WAIT)
                when (msg.what) {
                    1000 -> {
                        val serviceMajor = bundle.getInt(BiometricConnect.MSG_VER_SER_MAJ)
                        val serviceMinor = bundle.getInt(BiometricConnect.MSG_VER_SER_MIN)
                        val moduleMajor = bundle.getInt(BiometricConnect.MSG_VER_MODULE_MAJ)
                        val moduleMinor = bundle.getInt(BiometricConnect.MSG_VER_MODULE_MIN)
                        mClientLister?.onVersion(serviceMajor + serviceMinor / 100f, moduleMajor + moduleMinor / 100f)
                    }
                    1001 -> if (msg.arg1 == 2) handle_releaseService()
                    1004 -> if (bundle.getBoolean("result")) {
                        callback.onBiometricEventCallback(
                            bundle.getInt(BiometricConnect.MSG_REPLY_MODULE_ID),
                            bundle.getInt("event"),
                            bundle.getInt(BiometricConnect.MSG_REPLY_ARG1),
                            bundle.getInt(BiometricConnect.MSG_REPLY_ARG2)
                        )
                    }
                    1005 -> if (bundle.getBoolean("result")) {
                        callback.onBiometricBundleCallback(
                            bundle.getInt(BiometricConnect.MSG_REPLY_MODULE_ID),
                            bundle.getInt("key"),
                            bundle
                        )
                    }
                }
                if (replyExpected) waitingReply?.countDown()
            } catch (error: RuntimeException) {
                e(error)
            }
        }

        init {
            val stringBuilder = StringBuilder()
            stringBuilder.append(":")
            stringBuilder.append(mTagInfo)
            stringBuilder.append(":ConnectHandler")
            d(LOG_TAG, stringBuilder.toString())
        }
    }

    private inner class MyHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            if (BiometricConnect.DEBUG_LOG) {
                val stringBuilder = StringBuilder()
                stringBuilder.append(":")
                stringBuilder.append(mTagInfo)
                stringBuilder.append(":handleMessage main what:")
                stringBuilder.append(msg.what)
                d(LOG_TAG, stringBuilder.toString())
            }
            when (msg.what) {
                5000 -> {
                    handle_startService()
                    return
                }

                5001 -> {
                    handle_releaseService()
                    return
                }

                5002 -> {
                    handle_getServiceVersion(msg.arg1)
                    return
                }

                5003 -> {
                    handle_sendService(msg.obj as Message)
                    return
                }

                else -> return
            }
        }
    }

    private inner class MyServiceConnection(private val component: ComponentName) : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (name != component) {
                onServiceDisconnected(name)
                return
            }
            accessLock_.withLock {
                if (mServiceConnection !== this || mServiceConnectStatus != CONNECTING ||
                    !serviceBindingState.isBindingActive()) return
                mSendMessager = Messenger(service)
                mServiceConnectStatus = CONNECTED
                val callback = mServiceCallback
                mConnectHandler?.post {
                    val connected = accessLock_.withLock {
                        mServiceConnection === this && mServiceConnectStatus == CONNECTED
                    }
                    if (connected) callback?.onBiometricServiceConnected()
                }
                serviceReadyLatch_?.countDown()
                serviceReadyLatch_ = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            accessLock_.withLock {
                if (mServiceConnection !== this) return
                if (mServiceConnectStatus == CONNECTING) {
                    abandonPendingConnection()
                    return
                }
            }
            handle_releaseService(this)
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }
}
