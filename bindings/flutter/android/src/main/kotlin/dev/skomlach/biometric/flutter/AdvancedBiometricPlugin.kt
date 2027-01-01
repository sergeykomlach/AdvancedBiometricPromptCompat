package dev.skomlach.biometric.flutter

import android.app.Activity
import dev.skomlach.biometric.bridge.BiometricBridge
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

class AdvancedBiometricPlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {
    private var host: Activity? = null
    private var bridge: BiometricBridge? = null
    private var channel: MethodChannel? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        bridge = BiometricBridge()
        channel = MethodChannel(binding.binaryMessenger, "dev.skomlach.biometric/compat").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val current = bridge ?: return result.error("detached", null, null)
        val options = call.arguments as? Map<*, *> ?: return result.error("invalidRequest", null, null)
        current.call(host, call.method, options, result::success)
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        host = binding.activity
        bridge?.reattach(binding.activity)
    }

    override fun onDetachedFromActivity() {
        host = null
        bridge?.detach()
    }

    override fun onDetachedFromActivityForConfigChanges() {
        host = null
        bridge?.detachForConfigurationChange()
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) =
        onAttachedToActivity(binding)

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        host = null
        bridge?.close()
        bridge = null
    }
}
