plugins {
    id("com.android.application")
    id("dev.flutter.flutter-gradle-plugin")
}

apply(from = rootProject.file("../../app/src/mobile/demo.gradle"))
android {
    namespace = "dev.skomlach.biometric.app"
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "dev.skomlach.biometric.flutterdemo"
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        // Vendor AARs include more ABIs than a targeted Flutter AOT build.
        val targets = providers.gradleProperty("target-platform").orNull
        if (targets != null && providers.gradleProperty("split-per-abi").orNull != "true") {
            val abi = com.flutter.gradle.FlutterPluginConstants.PLATFORM_ARCH_MAP
            ndk.abiFilters.clear()
            ndk.abiFilters.addAll(targets.split(',').map { abi.getValue(it) })
        }
    }
}
kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}
flutter { source = "../.." }
