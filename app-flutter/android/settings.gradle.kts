pluginManagement {
    val sdk = java.util.Properties().apply {
        file("local.properties").inputStream().use { load(it) }
    }.getProperty("flutter.sdk") ?: error("Set flutter.sdk in local.properties")
    includeBuild("$sdk/packages/flutter_tools/gradle")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("dev.flutter.flutter-plugin-loader") version "1.0.0"
    id("com.android.application") version "9.3.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}
dependencyResolutionManagement {
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
}
include(":app")
