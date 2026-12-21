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
`biometric-zkfinger/vendor-sdk/`. Its three JARs are required to compile this direct adapter; the
sample packages the runtime only in Debug and Release. The adapter AAR remains
runtime-free in both variants. The SDK directories are Git-ignored. A consumer
without the runtime reports the provider as unavailable.

`:app:assembleSdkAbsent` exercises the wrappers without either vendor runtime.
Compiling the wrappers still requires the official compile-only SDKs.

Override the SDK root with `-PzkFingerSdkDir=<directory>` containing `libs/` and optionally
`jniLibs/`. Compilation and Dokka check all three JARs against the pinned SHA-256 inputs;
unrelated project configuration does not require them. See [build preparation](../docs/publishing/README.md).

## Debug and Release runtime

The sample APKs and the Maven test consumer's `sdkPresent` variants default to
`-PzkFingerRuntime=fork16k`. Supply the official JARs and `vendor-sdk/jniLibs/armeabi-v7a/`.
For ARM64, place the four separately obtained libraries from the
[fixed revision](https://github.com/Cat1m/zkfinger10_16kb/tree/07b7daf0c0e090ef55c119414759b5c40835db54)
in `build/zkfinger10_16kb/arm64-v8a/` at the checkout root. For a persistent location use
`-PzkFinger16kDir=<directory containing arm64-v8a>` or set it in user Gradle properties.
Relative fork paths resolve from the checkout root in both builds.

**The unofficial ARM64 libraries disable GNU RELRO.** This reduces native memory protection.
Review distribution rights before sharing any APK. The build checks the [fork hashes](zkfinger10_16kb.properties)
separately from official pins and fails on missing or changed files without fallback.

To switch both variants, set `zkFingerRuntime=official` in user Gradle properties or pass
`-PzkFingerRuntime=official` to each build. Supply both official ABIs under
`vendor-sdk/jniLibs/` and update [official pins](../scripts/vendor-sdk-checksums.properties)
after checking the new SDK. The current official ARM64 files can crash on 16 KiB devices.
Run the SDK-present Maven checks before distributing a replacement.

For other hosts, run `:biometric-zkfinger:prepareZkFingerRuntime` and include
`biometric-zkfinger/build/zkfinger-runtime/jniLibs` alongside the licensed JARs.
Use only one copy of each native library. The [isolated ARM64 probe](../scripts/tests/maven-consumer/ZKFINGER-16K.md)
still prepares a separate fork-only runtime regardless of the selected mode.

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
