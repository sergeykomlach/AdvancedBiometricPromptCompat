package dev.skomlach.biometric.app

import android.os.Bundle
import io.flutter.FlutterInjector
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class FlutterDemoActivity : FlutterFragmentActivity(), DemoHost {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Overlap engine library loading with host creation. The loader is process-wide and idempotent.
        FlutterInjector.instance().flutterLoader().startInitialization(applicationContext)
        super.onCreate(savedInstanceState)
        fitDemoToPane()
    }

    private var channel: MethodChannel? = null
    private val demo by lazy { MobileDemo(this) { channel?.invokeMethod("render", it.toBridgeMap()) } }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "biometric.demo").apply {
            setMethodCallHandler { call, result ->
                val value = call.arguments as? String ?: ""
                if (call.method == "prepare") {
                    demo.prepare(value) { result.success(it?.toBridgeOptions()) }
                } else result.success(demo.perform(call.method, value))
            }
        }
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        channel?.setMethodCallHandler(null)
        channel = null
        super.cleanUpFlutterEngine(flutterEngine)
    }
}
