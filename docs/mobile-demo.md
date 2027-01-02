# Android demo apps for Compose, Flutter and React Native

[app-compose](../app-compose), [app-flutter](../app-flutter) and
[app-react](../app-react) install alongside the [XML demo](../app), each with
its own profiles, preferences and reports. Each host uses its public launcher
or binding for authentication and cancellation. The sample-only Android code in
[app/src/mobile](../app/src/mobile) shares request discovery and the existing
Android screens for enrollment, signature verification, crypto and reports.
No key, cipher or signature sample goes through the Dart or JavaScript bridge.

## Prepare the Android dependencies

Use JDK 21 with JDK 17 available to Gradle toolchains and Android SDK 36.1.
Install the [vendor inputs](../bindings/README.md#existing-checkout-and-verified-vendor-runtime-setup)
for both Sherpa ONNX and ZKFinger locally. The apps include Face TF, Voice,
Behavior, Sherpa ONNX and ZKFinger. Their SDKs and models stay out of Git.

All four full demos default to the [official ZKFinger runtime](../biometric-zkfinger/README.md#debug-and-release-runtime)
with GNU RELRO on 4 KiB. The default build skips ZKFinger on 16 KiB.
For a separate large-page build, pass `-PzkFingerRuntime=fork16k` to each host Gradle
command and `--zk-runtime fork16k` to the APK verifier. Place the four ARM64 files in
`build/zkfinger10_16kb/arm64-v8a/` or set `zkFinger16kDir` to the parent of `arm64-v8a`.
The ARMv7 files and JARs still come from the vendor. **The fork disables GNU RELRO on ARM64.**
Missing or mismatched files fail verification without switching runtimes.

## Matching XML and Compose builds

Use `-PdemoProfile=all` on all four Android hosts for local QA. It enables a
diagnostic containing only software module IDs and the selected voice enrollment
route. The XML QA release uses the debug key, a separate application ID ending
in `.app.qa` and its own FileProvider. Without the property, the normal XML
distribution still omits the local Sherpa runtime. Never combine the QA profile
with distribution signing.

`-PdemoProfile=portable` selects FaceTF, VoiceAuth and Behavior without vendor
SDKs. Omit `-PmobileVendorSdks=true` when staging that profile. With the full
profile, Sherpa takes precedence when ready. A VOICE button alone does not
identify the selected provider.
The demo profile takes precedence over `advancedBiometricProviders` from the
Gradle user home. External apps can still select individual providers.



Run from the root project. The full dashboard uses `biometric-compose` and the
five local provider projects directly. The smaller [compose-demo](../compose-demo)
remains a separate launcher comparison. No Maven staging is needed for either.

```powershell
.\gradlew.bat :app:assembleRelease :app-compose:assembleRelease -PdemoProfile=all --console=plain
adb install -r app/build/outputs/apk/release/app-release.apk
adb install -r app-compose/build/outputs/apk/release/app-compose-release.apk
```

## Prepare Flutter and React Native

The standalone builds use Flutter 3.50 with Gradle 9.6 or Node 22 or later with npm, respectively.
From the repository root, stage the current library after changes to its Android code.

```powershell
.\gradlew.bat -I scripts/tests/stage-mobile-debug.init.gradle :stageMobileRelease -PmobileVendorSdks=true --no-configure-on-demand --console=plain
```

Each stage writes unsigned Release AARs and POMs to a new candidate under
`build/mobile-release`. The current pointer changes only after validation.
Both apps resolve `dev.skomlach` exclusively from the verified candidate.
The fingerprint includes the matching variant sources and the compile-only
`biometric-api` OEM stubs. Restage after source or module changes. Keep
`advancedBiometricVersion` in both Android gradle.properties files aligned
with the staged version. No publication or Maven credentials are required.

## Flutter

```powershell
cd app-flutter
flutter pub get
flutter analyze
flutter test test/dashboard_test.dart
gradle -p android :app:assembleRelease -Ptarget-platform=android-arm64 -Pshrink=true -PdemoProfile=all --console=plain
adb install -r build/app/outputs/apk/release/app-release.apk
```

## React Native

```powershell
cd app-react
npm ci
npm run typecheck
npm test -- App.test.tsx
cd android
.\gradlew.bat :app:assembleRelease -PdemoProfile=all -PreactNativeArchitectures=arm64-v8a --console=plain
adb install -r app/build/outputs/apk/release/app-release.apk
```

The React Native demo lets Android extract its JNI libraries at install time.
This uses additional space on the device and lets SoLoader use the installed
ARM64 libraries on an x86_64 emulator with ARM translation. To exercise that
path, confirm that `adb shell getprop ro.product.cpu.abilist` includes
`arm64-v8a` and install the ARM64 APK with `adb install -r --abi arm64-v8a app/build/outputs/apk/release/app-release.apk`.

To run natively on x86_64, build both ABIs from `app-react/android`.
The vendor profile still needs ARM64 for ZKFinger. A native x86_64 process
cannot exercise the ARM-only scanner SDK.

```powershell
.\gradlew.bat :app:assembleRelease -PdemoProfile=all "-PreactNativeArchitectures=arm64-v8a,x86_64" --console=plain
adb install -r app/build/outputs/apk/release/app-release.apk
```

After building the other three demos, verify this dual-ABI build from the
checkout root with `python -B scripts/tests/verify-mobile-release.py --vendor --react-abis arm64-v8a x86_64`.

Reinstall the local npm dependency after editing the binding. The project uses
`install-links` so Codegen and Metro consume a packaged copy. On Windows
the CMake staging directory is shortened under the Gradle user home to avoid
Ninja path limits. All three samples shrink Release with R8 and use the local
debug key for device testing. These APKs are for local testing only.

From the checkout root run `python scripts/tests/verify-mobile-release.py --vendor`
after the four builds. Omit `--vendor` for portable APKs. Pass `--hosts build/hosts`
to inspect the two standalone integration builds instead. The check validates
R8 rules, service entries, class definitions, FaceTF asset hashes and native
libraries for the exact build targets. XML and Compose default to all ABIs in
the [payload contract](../scripts/tests/mobile-payload.json). Flutter and React
Native default to `arm64-v8a`, including with `--hosts`. Both missing and extra
ABIs fail verification. For a different build, pass the intended Android ABI
names from the build configuration, for example
`--native-abis arm64-v8a armeabi-v7a --flutter-abis arm64-v8a --react-abis arm64-v8a x86_64`.
With a custom Sherpa SDK location pass
`--sherpa-model <path-to-speaker-embedding.onnx>` to compare the packaged model.
Run `python -B scripts/tests/test_mobile_payload.py` to test rejected payloads.

## Device checks

1. Open **Biometric · Compose**, **Biometric · Flutter** or **Biometric · React Native**. Verify the
   device details, network status and detected API/modality buttons. Reconnect
   a USB reader or tap **Check again** to refresh.
   Confirm that recovery after losing a route does not restore its previous
   result. A successful prompt shows the factor source alongside the modality.
   Treat `UNKNOWN` as unconfirmed even when the modality is `BIOMETRIC_ANY`.
2. Toggle fullscreen, secure window, silent mode, crypto and device credentials.
   Reopen the app to verify persistence. A software-only request cannot fall back
   to credentials.
3. Choose a route. Cancel the prompt and retry. With crypto enabled, use the
   same route twice to encrypt and decrypt the demo string.
4. Use **Dialog** for the native enrollment UI. Profiles are local to the
   installed app. Setup does not constitute a successful sign-in.
5. Open **Signature + system biometrics**. Test empty input, restart and
   cancellation. A signature alone cannot authorize the test action.
6. **Send logs** and **Looking for APIs** open the existing Android report
   flow. Review attachments before sharing. Log capture is debug-only.

Use a device with an enrolled system biometric for positive tests. Voice and
face may need microphone or camera permission. ZKFinger needs compatible USB
hardware. On a machine with several devices, pass `-s <serial>` to adb.
