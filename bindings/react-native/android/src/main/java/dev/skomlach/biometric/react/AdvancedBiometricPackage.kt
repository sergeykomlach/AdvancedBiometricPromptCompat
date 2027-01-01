package dev.skomlach.biometric.react

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.module.annotations.ReactModule
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import dev.skomlach.biometric.bridge.BiometricBridge
import java.lang.ref.WeakReference

class AdvancedBiometricPackage : BaseReactPackage() {
    override fun getModule(name: String, reactContext: ReactApplicationContext) =
        if (name == AdvancedBiometricModule.NAME) AdvancedBiometricModule(reactContext) else null

    override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
        val name = AdvancedBiometricModule.NAME
        mapOf(name to ReactModuleInfo(name, AdvancedBiometricModule::class.java.name,
            false, false, false, true))
    }
}

@ReactModule(name = AdvancedBiometricModule.NAME)
class AdvancedBiometricModule(private val context: ReactApplicationContext) :
    NativeAdvancedBiometricSpec(context), LifecycleEventListener {
    private val bridge = BiometricBridge()
    private var resumed = WeakReference<android.app.Activity>(null)
    @Volatile private var invalidated = false

    override fun getName() = NAME

    override fun initialize() {
        super.initialize()
        context.addLifecycleEventListener(this)
    }

    override fun call(method: String, options: ReadableMap, promise: Promise) {
        val input = options.toHashMap()
        val owner = context.currentActivity
        UiThreadUtil.runOnUiThread {
            if (invalidated || owner !== context.currentActivity) {
                promise.resolve(Arguments.makeNativeMap(mapOf("status" to "detached")))
            } else {
                if (owner != null) resumed = WeakReference(owner)
                bridge.call(owner, method, input) { promise.resolve(Arguments.makeNativeMap(it)) }
            }
        }
    }

    override fun onHostResume() {
        val host = context.currentActivity
        resumed = WeakReference(host)
        bridge.reattach(host)
    }

    override fun onHostPause() = Unit

    override fun onHostDestroy() {
        val host = resumed.get()
        resumed.clear()
        if (host?.isChangingConfigurations == true) bridge.detachForConfigurationChange()
        else bridge.detach()
    }

    override fun invalidate() {
        invalidated = true
        context.removeLifecycleEventListener(this)
        UiThreadUtil.runOnUiThread { bridge.close() }
        super.invalidate()
    }

    companion object {
        const val NAME = "AdvancedBiometric"
    }
}
