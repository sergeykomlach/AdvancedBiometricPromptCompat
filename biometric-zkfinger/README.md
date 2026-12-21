# biometric-zkfinger

Source-only integration adapter for the ZKTeco ZKFinger Android SDK. The module is discovered
through `SoftwareBiometricProvider` in the same way as `biometric-custom-face-tf`.

This repository and its Maven AAR deliberately contain **no** ZKTeco JARs, native libraries,
licence files, keys, models, samples, or documentation. The adapter compiles against the vendor's
public typed API as `compileOnly`, so a missing or unlicensed SDK is reported as unavailable rather
than copied into an app.

## Vendor SDK setup

The application developer must obtain a ZKFinger Android SDK distribution and all required
licences directly from ZKTeco. They must add the vendor JARs and ABI-matched native libraries to
their own application package according to ZKTeco's terms. Do not commit those artifacts to this
repository or publish them through this module.

For local adapter compilation, private vendor artifacts must be kept under
`biometric-zkfinger/vendor-sdk/`. Its three JARs are required to compile this direct adapter; its
ABI-matched native libraries are consumed only by the sample app's Debug variant, never by the
library (including its Debug AAR). This directory is Git-ignored
and never becomes a release or published Maven dependency. A consumer APK that omits the runtime
fails closed: the provider is unavailable and does not crash the process.

`:app:assembleSdkAbsent` builds a consumer with both optional wrappers but without their vendor
runtimes. Building these wrappers from source still requires the official compile-only SDKs.

Override the SDK root with `-PzkFingerSdkDir=<directory>` containing `libs/` and optionally
`jniLibs/`. Compilation and Dokka check all three JARs against the pinned SHA-256 inputs;
unrelated project configuration does not require them. See [build preparation](../docs/publishing/README.md).

## Optional ARM64 runtime for 16 KiB testing

The unofficial [zkfinger10_16kb fork](https://github.com/Cat1m/zkfinger10_16kb/tree/07b7daf0c0e090ef55c119414759b5c40835db54)
removes GNU RELRO protection. Use it only for isolated testing without personal data.
Keep the four separately obtained files listed in [the fork pins](zkfinger10_16kb.properties)
under `build/zkfinger10_16kb/arm64-v8a/` at the repository root. Keep the licensed
JARs in the official SDK directory. Run from the checkout root in PowerShell.

```powershell
.\gradlew.bat :biometric-zkfinger:prepareZkFinger16kRuntime "-PzkFinger16kDir=build/zkfinger10_16kb" --console=plain
```

After this task succeeds, `biometric-zkfinger/build/zkfinger16k-runtime/` contains
the verified JARs in `libs/` and the four verified libraries in `jniLibs/arm64-v8a/`.
Use the [isolated consumer](../scripts/tests/maven-consumer/ZKFINGER-16K.md) to
run the adapter with or without R8. The runtime is never included in the adapter AAR
or selected by regular builds. The standard SDK validation remains mandatory for release.

## Authentication

The manager stores enrolled templates in protected encrypted preferences and reloads them into
`ZKFingerService` for each active capture session. USB device permission is requested at runtime.

App integration:

```groovy
implementation project(":biometric-zkfinger")
```

The application must also package the separately obtained ZKFinger SDK. Adding this module alone
does not grant a ZKTeco SDK licence and intentionally does not make the scanner available.

Enrollment uses the normal `BiometricPromptCompat` software enrollment flow. The provider returns
`BiometricType.BIOMETRIC_FINGERPRINT`, so callers can keep requesting fingerprint authentication.
