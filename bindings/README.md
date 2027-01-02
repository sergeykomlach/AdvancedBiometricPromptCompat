# Android bindings

The [Flutter plugin](flutter/README.md) and [React Native TurboModule](react-native/README.md)
use the same Android library, `dev.skomlach:biometric-bridge`. It depends on
`biometric-ktx` and the existing compat engine. No Flutter or React runtime is
required by the native libraries. Android only, minSdk 24, Java 17.
Use the same Android toolchain as the main project (compileSdk 36.1, AGP 8.13.2).

## Resolving Android libraries

Both `0.1.0-rc.1` packages request `dev.skomlach:biometric-bridge:2.4.rc-57`
automatically. Configure `google()` and `mavenCentral()`. Before the Maven release,
use the [local candidate](../docs/publishing/README.md#maven-artifact-consumer-explicit-release-validation)
or substitute the Android libraries as shown below. An included project takes
precedence over Maven. To override the Maven version for the bridge and every
selected provider, set `advancedBiometricVersion` in Android's `gradle.properties`.

For a composite build, add this to the host's Android `settings.gradle`.

```groovy
includeBuild('/absolute/path/AdvancedBiometricPromptCompat') {
    dependencySubstitution {
        ['biometric-bridge', 'biometric-ktx', 'biometric', 'common',
         'biometric-custom-face-tf', 'biometric-custom-voice',
         'biometric-custom-behavior', 'biometric-zkfinger', 'biometric-sherpa-onnx'].each { id ->
            substitute module("dev.skomlach:${id}") using project(":${id}")
        }
    }
}
```

Use [advancedBiometricProviders](#optional-android-providers) to enable optional
modules. Existing app-level dependencies are still supported.

## Runnable Android examples

The [host generator](integration/create-hosts.ps1) creates **new** Flutter and
React Native Android apps from upstream templates. It connects the Flutter path
dependency and installs the React Native package from an npm archive.
Use a new destination, PowerShell 7.3+, Flutter 3.50.4, Node 22, JDK 17 and 21,
Gradle 9.6.0 on PATH and the SDKs in the [CI workflow](../.github/workflows/mobile-bindings.yml).
On Windows choose a short new destination to avoid CMake's object path limit
in React Native Codegen. From the checkout root, run

```powershell
.\gradlew.bat -I scripts/tests/stage-mobile-debug.init.gradle :stageMobileDebug --no-configure-on-demand --console=plain
$dest = Join-Path $env:TEMP 'bio'
.\bindings\integration\create-hosts.ps1 -Destination $dest
Push-Location "$dest/fl"
flutter pub get
gradle -p android :app:assembleDebug -Ptarget-platform=android-arm64 --console=plain
Pop-Location
$wrapper = (Resolve-Path ./gradlew.bat).Path
Push-Location "$dest/package/template"
npm install --before=2026-03-01 --ignore-scripts --no-audit --no-fund
node node_modules/react-native/cli.js bundle --platform android --entry-file index.js --dev true --max-workers 2 --bundle-output android/app/src/main/assets/index.android.bundle --assets-dest android/app/src/main/res
& $wrapper -p android :app:assembleDebug -PreactNativeArchitectures=arm64-v8a --console=plain
Pop-Location
```

For standalone R8 checks use `:stageMobileRelease`, pass `-Variant release`
to the generator, and assemble `:app:assembleRelease` on both hosts. Use
`-Pshrink=true` for Flutter. The RN release build bundles JS itself. The
FaceTF AAR supplies ML Kit and WorkManager constructor rules. The RN binding
supplies the native inspector rule for the tested RN 0.82 integration.

The default samples use the isolated Debug Maven repository in `build/mobile-debug`.
Use the Flutter APK under `fl/build/app/outputs/apk/debug` and the React Native
APK under `package/template/android/app/build/outputs/apk/debug`. The packaged
JS bundle runs without a Metro server. The npm date bounds dependencies of the
0.82.1 test template only.

To exercise all five optional providers add `-PmobileVendorSdks=true` to staging
and `-VendorSdks` to generation. Supply the SDK files below first. Add `-Probe`
to generate the automatic device test instead of the interactive example.
Use an unlocked ARM64 test phone with a registered system fingerprint and
no app-owned profiles. Run each test app separately without touching the sensor.
Capture one process-scoped log per app until `ABPCQA done`, then run
`node bindings/integration/verify-logs.mjs --vendor flutter.log rn.log`
(omit `--vendor` for the standard three modules). These probes log capability
flags in debug builds. Keep the logs on the test system.

## Optional Android providers

For either plugin, set `advancedBiometricProviders` in `android/gradle.properties`
and rebuild. The default adds no optional modules. The packages contain the
selector and need no checkout for Maven dependencies.

```properties
advancedBiometricProviders=face,voice,behavior
```

The supported keys are `face`, `voice`, `behavior`, `sherpa` and `zkfinger`.
Behavior is [experimental and supplemental](../docs/security/behavior-production-security.md).
It cannot authenticate a user on its own. Unknown keys fail the build.
Selecting Sherpa or ZKFinger installs the adapter. Supply the matching SDK and
model or JNI files in the host app, following the [Sherpa](../biometric-sherpa-onnx/README.md)
and [ZKFinger](../biometric-zkfinger/README.md) instructions.

### Existing checkout and verified vendor runtime setup

For app-level wiring with checksum verification use a matching trusted checkout.
Setting `advancedBiometricRoot` delegates provider selection to the app script
below. Keep the version override in this mode when using Maven.

```properties
advancedBiometricRoot=/absolute/path/AdvancedBiometricPromptCompat
advancedBiometricVersion=2.4.rc-57
advancedBiometricProviders=face,voice,behavior,sherpa,zkfinger
```

Apply [providers.gradle](android/providers.gradle) once at the end of the
application module's build script. Skip manual declarations for these providers.

```kotlin
apply(from = rootProject.file(providers.gradleProperty("advancedBiometricRoot").get() + "/bindings/android/providers.gradle"))
```

```groovy
apply from: rootProject.file(providers.gradleProperty("advancedBiometricRoot").get() + "/bindings/android/providers.gradle")
```

Supply a matching repository
containing each selected module. `face` uses TensorFlow, `voice` the built-in
voice module and `behavior` the native input views described below. `sherpa`
and `zkfinger` require separately licensed SDKs. Supply `sherpaOnnxSdkDir`
and `zkFingerSdkDir` relative to the Android root or use the two modules'
`vendor-sdk` directories. Keep the pinned Sherpa AAR in `libs` plus the model
and NOTICE.txt in `assets/sherpa-onnx`. ZKFinger uses the pinned jars in
`libs` and official ARMv7 libraries in `jniLibs`. The checkout script and generated
vendor hosts default to [official ARM64 with GNU RELRO](../biometric-zkfinger/README.md#debug-and-release-runtime)
for 4 KiB devices. ZKFinger stays unavailable on 16 KiB until you build separately with
`-PzkFingerRuntime=fork16k` and supply the four pinned ARM64 files.
**This unofficial runtime disables GNU RELRO.**
Review [licensing and page size requirements](../docs/publishing/README.md) before distribution.
Neither mobile package redistributes vendor binaries.

## Typed API

Both clients expose `biometrics.authenticate()`, `biometrics.capabilities()`,
`biometrics.enroll()` and `biometrics.cancel()`. Omit options to keep Android
defaults. React Native uses `BiometricOptions` with the selector constants below.
Flutter uses `BiometricOptions` with `BiometricModality`, `BiometricProvider`,
`BiometricApiMode`, `ConfirmationPolicy`, `MinimumStrength` and `BehaviorMode`.
Only `AuthenticationSuccess` (Flutter) or `status === 'success'` from
`authenticate` (React Native) indicates authentication. Typed enrollment
calls `setupAuthorized` and produces `EnrollmentSuccess` or `enrolled`.
Invalid responses throw. Existing methods and string-valued requests remain available.

## Shared contract

Call `authenticate()` to let Android select an available route. Omit any option
to retain its default. Both packages export the same constants. For example,
set only `type` to `BiometricType.face` to allow either hardware or software face
providers. Add `provider: BiometricProviderType.software` to require software.

| Option | Exported group and members | Android default |
| --- | --- | --- |
| type | `BiometricType` · any, fingerprint, face, iris, voice, palmprint, heartRate, behavior | any |
| provider | `BiometricProviderType` · combined, hardware, software | combined |
| api | `BiometricApi` · auto, biometric, legacy | auto |
| confirmation | `BiometricConfirmation` · any, all | any |
| strength | `BiometricStrength` · compat, class2, class3 | compat |
| behaviorMode | `BehaviorAuthMode` · explicit, passive | explicit |

Device credentials (`allowDeviceCredential`) and `confirmationRequired` default
to `false`. Supply up to four localized `fallbacks` in selection order. Each
label, `title`, `subtitle`, `description` or `voicePhrase` can contain up to 1024
UTF-16 units. Existing Android enum strings still work. Unknown keys, unknown
values, explicit nulls sent to Android, wrong types and blank labels fail with
`invalidRequest`.

`capabilities` returns the engine's selector snapshot for type, provider, api
and confirmation. Check `available`, `readyForUsage`, `readyForEnroll` and
`routes`. This is advisory, independent of per-prompt strength and permissions.
During cold start, `initializing` means discovery is pending. Check again later.
The system may be unable to report a specific modality.
An enrollment success does not authorize a login.
`authenticate` returns a map with `status` and, when available, `factors`
containing Android type and failure reason names. Success factors also carry
`source`. Use `AuthenticationSource.deviceCredential`, `.systemBiometric`,
`.legacyHardware` or `.softwareBiometric` to distinguish what completed the
operation. For legacy responses Dart returns `.unknown` and TypeScript allows
`undefined`. Neither proves biometric verification. A `fallback` result carries a
zero-based `index`. Only `success` for that authentication is a positive match.
Other states include `canceled`, `error`, `busy`, `detached`, `unsupportedHost`,
`hostUnavailable`, `invalidRequest` and `timeout`. Handle transport errors separately.

One call can be pending in each engine. `cancel` cancels that engine's current
operation and reports `canceled` after native completion or `idle` if none is pending.
Another cancel during teardown returns `busy`. A permanent host detach or engine
shutdown cancels pending work.

During an Android configuration change, keep the existing Future or Promise.
The same runtime can reconnect an interactive request to the same retained
Activity store for up to 60 seconds. At most one pending result is delivered.
A different owner or a timeout cancels the request. Do not automatically launch
again after reattachment. Cancel on sign-out or account change and check the
original account and operation again before acting on a successful result.
Activity identity alone cannot establish either. A new process cannot recover
the old request. See [host lifetime](../docs/compose-and-bridges.md#folding-moving-between-displays-and-destruction).

The underlying Android engine retains its own concurrency and trust checks.
Explicit Android strength excludes software, credential fallback and enrollment.
Behavior remains supplemental under the native policy. Neither package exports
samples, templates, keys, Cipher objects, vendor messages or stack traces.

## Authorizing enrollment

Verify the account owner before **every** enrollment, including replacement of
an existing FaceTF profile. FaceTF does not request the device screen lock.
Use `setupAuthorized()` as in both examples. Without native authorization the
result is `authorizationRequired` and no prompt starts.

Implement `dev.skomlach.biometric.bridge.BiometricEnrollmentAuthorizer` on the
host Activity. After successful account reauthentication, have your own account
service issue a short-lived, single-use grant for this account and selector.
For example, adapt this method to the application's session store.

```kotlin
override fun authorizeBiometricEnrollment(request: BiometricAuthRequest): Boolean =
    session.consumeEnrollmentGrant(request)
```

Consume the grant synchronously in memory on the main thread. Reject expired
grants and account changes. Cancel pending requests on sign-out. Never accept
a Dart or JS flag as proof. With this interface both enrollment methods require
approval. Without it the original `setup()` remains available for integrations
that perform their own authorization. Never retry denial using `setup()`.

## Native input views

To use the existing typing or signature provider, implement
`dev.skomlach.biometric.bridge.BiometricBridgeHost` on the host FragmentActivity.
Bind real Android views from a Flutter PlatformView or React Native view manager.
Hold the views only while mounted and release them when removed. For example,
inside an Activity that owns a mounted signature container:

```kotlin
override fun configureBiometricPrompt(builder: BiometricPromptCompat.Builder, setup: Boolean) {
    builder.setBehaviorSignatureContainer(signatureContainer)
    builder.setBehaviorTypingView(typingField)
}
```

Use this hook to enforce application policy on the native side. It runs after
the cross-platform options. Keep high-value operations and verification of
hardware-bound keys native. A Dart or JS result alone cannot protect a key.
The examples demonstrate UI state only. No iOS or browser implementation is included.
