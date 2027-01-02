# Publishing

Use [manually approved GitHub Actions](github-actions.md) for Maven Central, pub.dev and npm.
The default `check` runs package checks without publishing. The first Flutter and npm
releases need the one-time bootstrap described there.

The supported release entry point is `:publishRelease` with `releaseCandidateRepository` set to the absolute path of the validated Maven candidate.
Root `:publish` is an alias. These are real network operations; run only with release authorization.

For 2.4.rc-56, the project owner confirmed permission to distribute the bundled
[GSMArena snapshot and Huawei LocalAuthentication 1.0.1](third-party-licenses.md) via Maven Central.

Reconfirm distribution rights before publishing 2.4.rc-57.
The coordinator uploads 11 selected libraries, including `biometric-compose`,
`biometric-bridge` and `biometric-custom-behavior`, then runs exactly one
`:common:postRelease` request. The transfer depends on all uploads succeeding, including when
Gradle runs with `--continue`. There are no deployment finalizers. A failed upload leaves remote
staging state for operator inspection; there is no automatic cleanup or rollback.

- `:uploadReleaseArtifacts` uploads the batch without transferring it.
- `:module:publish` uploads only that module; it does not transfer the namespace.
- `:common:postRelease` also depends on the complete upload batch; it is not a transfer-only shortcut.
- Behavior stays [experimental and supplemental](../security/behavior-production-security.md).
- Generic `publish` excludes `app`, `app-compose` and `compose-demo`. Explicit low-level
  publishing tasks are not a supported release workflow and can bypass the coordinator.
- `biometric-custom-voice` is part of the standard release module set.
- Do not run concurrent releases for the same Sonatype namespace. The staging API operates on
  remote namespace state, not a transaction isolated by this local task graph.
- `:common:postRelease` has a three-minute read timeout. If it times out, check the
  deployment status in Central before retrying. Sonatype may have accepted the transfer.
  Confirm publication and verify the resulting artifacts even after a successful request.

Once the full Maven candidate has passed consumer QA, use its exact path for the release:

```powershell
.\gradlew.bat :publishRelease "-PreleaseCandidateRepository=$candidate" --console=plain
```

The candidate check is required by the release signing and Central upload tasks for the selected modules.
It checks the source fingerprint and byte-for-byte matches the
unsigned POMs, AARs, sources and Dokka JARs before signing or uploading. A rebuild that changes
any bytes requires a new candidate and consumer verification. To run only the comparison, use
`:verifyReleaseCandidate` with the same property.
Missing or failed candidate verification blocks signing and uploading, including when Gradle uses `--continue`.

Every library publication attaches sources and a `javadoc`-classified documentation JAR before
signing. The latter contains generated Dokka HTML API reference, documentation/source pointers,
module README and third-party notices where available. The core and FaceTF AARs carry their notices
under `META-INF/` and supply runtime license assets that also propagate to the consuming APK.
See the [current third-party inventory](third-party-licenses.md) for artifact provenance and release checks.

## Maven signing inputs

The Sonatype upload tasks check signing and Portal token inputs before uploading. Each nonblank
`local.properties` value takes precedence over the matching environment variable.

| `local.properties` key | Environment variable |
| --- | --- |
| `signing.keyId` | `SIGNING_KEY_ID` |
| `signing.password` | `SIGNING_PASSWORD` |
| `signing.secretKeyRingFile` | `SIGNING_SECRET_KEY_RING_FILE` |
| `ossrTokenUsername` | `OSSRTOKEN_USERNAME` |
| `ossrTokenPassword` | `OSSRTOKEN_PASSWORD` |

An SDK-only `local.properties` can coexist with credentials supplied by the build runner.
Gradle resolves relative paths in `signing.secretKeyRingFile` against the repository root.
For a key file in that directory, use just the filename.

## Demo APK

Build a demo APK from the exact reviewed revision intended for distribution. Supply
`ABPC_DEMO_KEYSTORE`, `ABPC_DEMO_STORE_PASSWORD`, `ABPC_DEMO_KEY_ALIAS` and
`ABPC_DEMO_KEY_PASSWORD` through the build runner's environment, then enable release signing.

```powershell
.\gradlew.bat :app:assembleRelease -PsignDemoRelease --console=plain
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
```

Check the signer fingerprint against the demo signing certificate and record the APK hash next to
the tagged release. Include the applicable third-party notices and licence texts with the APK.

## Reproducible build inputs

Use a reviewed source revision containing the version and all new source/test files together.
In particular, a working-tree change that references an untracked helper is not a complete release revision.
Do not include local APKs/AARs, signing material, device dumps or `vendor-sdk/` in that source revision.
The Gradle Wrapper and distribution checksum are pinned to [Gradle 8.14.9](https://gradle.org/release-checksums/).
The `common` module builds its JNI library with Android NDK r30 (`30.0.16248370`) and CMake `4.1.2`.
Use JDK 21 for the sample app's Chucker dependency. The libraries use the JDK 17 toolchain.
Both the app and the libraries target JVM 17.

Adapter compilation needs these separately supplied files:

| SDK root | Required compile input |
| --- | --- |
| `biometric-sherpa-onnx/vendor-sdk` | `libs/sherpa-onnx-2.0.4.aar` |
| `biometric-zkfinger/vendor-sdk` | `libs/zkandroidcore.jar`, `libs/zkandroidfingerservice.jar`, `libs/zkandroidfpreader.jar` |

Provision the SDKs on the build worker before compiling adapters. Override their locations with
`-PsherpaOnnxSdkDir=<directory>` and `-PzkFingerSdkDir=<directory>` if they are outside the checkout.
The sample and consumer checks use the same roots for optional `assets/` and `jniLibs/` inputs.
They remain compile-only dependencies of the library modules.

`scripts/vendor-sdk-checksums.properties` pins the SDK bytes supplied for this checkout. These are
reproducibility pins, not an independent upstream authenticity verification. Updating an SDK requires
reviewing its identity and changing the corresponding pin together. Missing or changed inputs fail
before adapter compilation and Dokka; configuring unrelated projects does not require these files.

Check provisioned files without compiling:

```powershell
.\gradlew.bat :biometric-sherpa-onnx:verifyVendorSdk :biometric-zkfinger:verifyVendorSdk --console=plain
```

## Local regression checks (no upload)

From the repository root:

```powershell
.\gradlew.bat -I scripts/tests/verify-optional-consumer.init.gradle verifyOptionalConsumerContract --no-configure-on-demand --offline --console=plain
.\gradlew.bat -I scripts/tests/verify-optional-consumer.init.gradle verifyKtxDocumentationContract --no-configure-on-demand --console=plain
```

These focused gates independently verify the non-minified SDK-absent sample/POM and generated
KTX API pages. Adapter compilation still requires official local vendor SDKs. The documentation
gate may download large Dokka dependencies on its first run and compile release classpath
dependencies; it does not assemble a release APK or sign/upload Maven artifacts.

For the complete publishing contract (broader than normal local verification):

```powershell
.\gradlew.bat -I scripts/tests/verify-publishing.init.gradle verifyPublishingContract --no-configure-on-demand --offline --console=plain
pwsh -NoProfile -File scripts/tests/verify-publishing-coordinator.ps1
```

The first checks the 11 publication models, documentation JAR contents, signing inputs
and dependency graph. It rejects remote upload/transfer tasks before execution. It does not execute
signing, assemble AARs, or verify credentials.
Run `verifyPublishingPlan` with the same init script to check the task graph, upload preflight and
archive settings without generating Dokka output.

The second applies the production coordinator to an isolated Gradle fixture with fake uploads and
transfer. It verifies complete/generic releases, failed upload with `--continue`, module-only upload,
inclusion of Behavior and exclusion of the demo. It uses no network or repository credentials.
All fixture scenarios enable configuration-on-demand and parallel execution, with the transfer
task registered after the coordinator to exercise production's registration order.

## Mobile package checks

The Flutter and React Native packages ship a generated Gradle script. After changing
the Android version or `bindings/android`, run `python scripts/sync-mobile-bindings.py`
and review both generated files. Keep the demo version pins and both lockfiles current.
Check package contents locally before any public release.

```powershell
python scripts/sync-mobile-bindings.py --check
.\gradlew.bat -p scripts/tests/binding-fixture verifyBinding --offline --console=plain
.\gradlew.bat -p scripts/tests/binding-fixture verifyBinding -PadvancedBiometricVersion=fixture -PlocalBridge --offline --console=plain
Push-Location bindings/flutter
try { dart pub publish --dry-run } finally { Pop-Location }
Push-Location bindings/react-native
try { npm pack --dry-run --ignore-scripts } finally { Pop-Location }
```

Both archives must include `android/biometric.gradle` and the native entry point.
Verify the Maven artifacts are publicly resolvable before releasing the plugins.
Use the npm `next` tag for a prerelease. Neither package carries SDK binaries.

## Maven artifact consumer (explicit release validation)

The existing SDK-absent sample uses project dependencies. The separate project at
`scripts/tests/maven-consumer` consumes Maven coordinates only, using the same dependency versions
as this checkout. An exclusive local repository for `dev.skomlach` prevents fallback to an older
Central or Maven Local publication. It does not include library projects or use dependency substitution.

After release-build validation is authorized, stage the actual release AARs, generated POMs,
sources and Dokka JARs without signing or uploading:

```powershell
.\gradlew.bat -I scripts/tests/stage-maven-consumer.init.gradle stageMavenConsumerRepository --no-configure-on-demand --console=plain
```

This verifies the 11 POM dependency sets, matching versions, documentation/source JAR contents,
the core Parcelize runtime dependency, pinned FaceTF and Soter payloads and notices, and absence of
vendor SDK classes or native payloads in the corresponding AARs.
It reports a new `build/maven-consumer/<version>/candidate-<id>` directory only after validating
the entire set. Before resolving the artifacts, the consumer checks the candidate's SHA-256 manifest
and independently hashes the publication's build and module inputs in the checkout. Use the same
source files, build configuration and version in both steps.
Signing, remote publication and Maven Local publication tasks are rejected before execution.
The gate builds release libraries and generates their documentation.

Set `ANDROID_HOME` for the independent consumer, or give it its own ignored `local.properties`
containing only `sdk.dir`. Set `$candidate` to the absolute path printed by staging and `$version`
to the version in that candidate.

```powershell
.\gradlew.bat -p scripts/tests/maven-consumer "-PbiometricVersion=$version" "-PmavenConsumerRepository=$candidate" :app:verifyKtxOnlyDebug :app:verifyComposeOnlyDebug :app:verifyBridgeOnlyDebug :app:verifySdkAbsentDebug --console=plain
```

The KTX-only variant must compile core API usage and a real KTX extension through its transitive POM.
The SDK-absent variant adds all five selected software providers without their vendor runtimes.
The Compose-only and bridge-only variants must each export KTX to the app independently.
All checks assert the exact set of resolved Maven modules and versions.

Additional explicit validation variants are `verifySherpaOnlyDebug` and `verifySdkPresentDebug`.
They need the separately supplied SDK/model/native inputs described above. Corresponding
`verifyKtxOnlyMinified`, `verifySdkAbsentMinified`, `verifySherpaOnlyMinified` and
`verifySdkPresentMinified` tasks exercise published consumer rules with R8 and no blanket library keep rules.
The SDK-present and Sherpa-only checks verify the applicable AAR, JAR and ZK JNI inputs against
the shared SHA-256 pins, then verify the model and native libraries in the APK for the expected ABIs.
The SDK-present check rejects missing or additional files in the supplied ZK `jniLibs/` directory.
The model is supplied by the QA operator. The check records its SHA-256 and verifies that the
packaged model matches. Each successful check prints the APK hash and applicable SDK input hashes.
The SDK-absent checks require the optional vendor payloads to be absent.

To check the provisioned 16 KiB runtime before assembling the independent SDK-present consumer, run

```powershell
.\gradlew.bat -p scripts/tests/maven-consumer "-PbiometricVersion=$version" "-PmavenConsumerRepository=$candidate" -PzkFingerRuntime=fork16k :app:verifySdkPresentRuntimeInputs --console=plain
```

This check also runs before both SDK-present builds. Omit the fork property to check the
official SDK with 4 KiB pages and mandatory GNU RELRO. After SHA-256 verification the
fixture checks the ARM64 ELF layout for the selected page size, then repeats the check
on the packaged files. For [Android 16 KB compatibility](https://developer.android.com/guide/practices/page-sizes), each `PT_LOAD` must support 16 KB
pages. Segments sharing a page must agree on permissions and file mapping. Android protects
[all pages touched by `GNU_RELRO`](https://android.googlesource.com/platform/bionic/+/refs/heads/main/linker/linker_phdr.cpp#1353).
The check rejects unmapped pages and writable data caught by rounding either boundary. For
example, when writable data follows `GNU_RELRO` in the same segment, the `GNU_RELRO` end
address (`p_vaddr + p_memsz`) must be a multiple of `0x4000`.

The sample Debug and Release APKs and both SDK-present consumers use the
[configured ZKFinger runtime](../../biometric-zkfinger/README.md). The default is the official
4 KiB SDK with GNU RELRO. Its current ARM64 layout fails the 16 KiB check. Use
`-PzkFingerRuntime=fork16k` explicitly for the 16 KiB consumer matrix. This fork disables
GNU RELRO on ARM64. The APK check compares all eight native files against the selected hashes.
Adapter AARs and SDK-absent builds require no JNI files.

Install each selected consumer APK on a target device to check that its expected ServiceLoader
providers survive packaging/minification; the activity fails explicitly if the provider count is wrong.
Its button exercises the public KTX prompt entry point. Assembly alone does not prove runtime discovery,
SDK-absent behavior, native ABI compatibility, authentication quality or cancellation. Check those device
scenarios separately, including a supplied runtime with a missing device ABI and denied permissions.

Recorded local release and Maven/R8 artifact validation: [2026-09-26 report](2026-09-26-release-validation.md).
