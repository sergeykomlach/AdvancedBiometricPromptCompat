package dev.skomlach.biometric.app

import android.os.Bundle
import com.facebook.react.BaseReactPackage
import com.facebook.react.PackageList
import com.facebook.react.ReactActivity
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.defaults.DefaultNewArchitectureEntryPoint.fabricEnabled
import com.facebook.react.defaults.DefaultReactActivityDelegate
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

class ReactDemoApplication : App(), ReactApplication {
    override val reactHost: ReactHost by lazy {
        getDefaultReactHost(
            context = applicationContext,
            packageList = PackageList(this).packages.apply { add(DemoPackage()) },
            useDevSupport = BuildConfig.DEBUG
        )
    }

    override fun onCreate() {
        super.onCreate()
        loadReactNative(this)
    }
}

class ReactDemoActivity : ReactActivity(), DemoHost {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fitDemoToPane()
    }

    internal val demo by lazy {
        MobileDemo(this) { state ->
            reactHost?.currentReactContext?.emitDeviceEvent("demoState", Arguments.makeNativeMap(state.toBridgeMap()))
        }
    }

    override fun getMainComponentName() = "BiometricDemo"
    override fun createReactActivityDelegate() =
        DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled)
}

private const val MODULE = "BiometricDemo"

private class DemoPackage : BaseReactPackage() {
    override fun getModule(name: String, reactContext: ReactApplicationContext) =
        if (name == MODULE) DemoModule(reactContext) else null

    override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
        mapOf(MODULE to ReactModuleInfo(MODULE, DemoModule::class.java.name, false, false, false, false))
    }
}

private class DemoModule(private val context: ReactApplicationContext) : ReactContextBaseJavaModule(context) {
    override fun getName() = MODULE

    @ReactMethod
    fun perform(action: String, value: String, promise: Promise) {
        val host = context.currentActivity as? ReactDemoActivity
        UiThreadUtil.runOnUiThread {
            if (host == null || host !== context.currentActivity || !context.hasActiveReactInstance()) {
                promise.resolve(false)
            } else {
                try {
                    if (action == "prepare") {
                        host.demo.prepare(value) { data ->
                            promise.resolve(data?.let { Arguments.makeNativeMap(it.toBridgeOptions()) })
                        }
                    } else promise.resolve(host.demo.perform(action, value))
                } catch (_: RuntimeException) {
                    promise.reject("demo", "Demo action unavailable")
                }
            }
        }
    }
}
