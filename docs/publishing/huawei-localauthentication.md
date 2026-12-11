# Optional Huawei LocalAuthentication

The Huawei framework face route is available on supported firmware independently of the
LocalAuthentication SDK. To enable the SDK-backed `FACE_HUAWEI3D` route, the consuming Android
application can resolve Huawei's SDK directly from Huawei Maven and integrate it under the
[LocalAuthentication terms](https://developer.huawei.com/consumer/en/doc/Security-Guides/introduction-0000001051219741/).

Map the SDK coordinate exclusively to Huawei's Maven repository in the application's
`settings.gradle.kts`.

```kotlin
dependencyResolutionManagement {
    repositories {
        // Keep the application's existing repositories here.
        exclusiveContent {
            forRepository { maven("https://developer.huawei.com/repo/") }
            filter { includeModule("com.huawei.security", "localauthentication") }
        }
    }
}
```

Add the SDK to the consuming app's `build.gradle.kts`.

```kotlin
dependencies {
    implementation("com.huawei.security:localauthentication:1.1.1")
}
```

Huawei's [integration guide](https://developer.huawei.com/consumer/en/doc/Security-Guides/androidstudio-process-0000001051659724/)
uses 1.1.1. The adapter uses the factory, capability checks and authentication callbacks
that predate the additional capability API in 1.1.1. See the
[version history](https://developer.huawei.com/consumer/en/doc/Security-Guides/version-change-history-0000001083541932/)
and [permissions](https://developer.huawei.com/consumer/en/doc/Security-Guides/add-permissions-0000001129797541/).
Follow Huawei's app registration, permission and supported-device requirements. For the
SDK-backed route on EMUI 10.0, the consuming app must obtain the Android camera runtime permission
before starting authentication. Huawei requires the framework face recognition permission in
the merged manifest and may require additional app setup on supported firmware. Include Huawei's
[SDK disclosure](https://developer.huawei.com/consumer/en/doc/Security-Guides/sdk-data-security-0000001130052095/)
in the privacy information for apps that opt in.

The `biometric-huawei-sdk-stubs` project supplies private compile-time declarations. It has no
Maven publication. The `biometric` and `biometric-api` artifacts supply no Huawei SDK implementation.
