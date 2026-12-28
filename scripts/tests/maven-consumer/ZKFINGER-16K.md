# Experimental ZKFinger ARM64 check

The optional Debug and Minified consumers test the Maven adapter with the native files from
[zkfinger10_16kb](https://github.com/Cat1m/zkfinger10_16kb/tree/07b7daf0c0e090ef55c119414759b5c40835db54).
The unofficial fork removes GNU RELRO from four libraries. Use an isolated test
device without personal data. This check cannot qualify the SDK for release.
It does not replace the official SDK, its checksums or the sdkPresent checks.

Use the separately licensed ZKTeco JARs in the [adapter setup](../../../biometric-zkfinger/README.md).
Supply the four ARM64 files listed in [the module pins](../../../biometric-zkfinger/zkfinger10_16kb.properties) from the pinned
revision under `build/zkfinger10_16kb/arm64-v8a/` in the checkout. Do not put the
fork in the official vendor directory. The test consumes no third-party Dart code,
build scripts or JARs from the fork.

From the repository root, stage a local candidate for the current library version
and set `$candidate` to its printed absolute path. Set `$serial` to an ARM64-capable
16 KiB test device with the test package absent.

```powershell
.\gradlew.bat -I scripts/tests/stage-maven-consumer.init.gradle stageMavenConsumerRepository --no-configure-on-demand --console=plain
if ($LASTEXITCODE -ne 0) { throw 'Candidate staging failed' }

# Set $candidate to the absolute directory printed by the staging task.
$manifest = Join-Path $candidate 'candidate-integrity.json'
$version = (Get-Content -LiteralPath $manifest -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop).version
if ($version -isnot [string] -or $version -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]*\z') { throw 'Invalid candidate version' }

.\gradlew.bat :biometric-zkfinger:prepareZkFinger16kRuntime "-PzkFinger16kDir=build/zkfinger10_16kb" --console=plain
if ($LASTEXITCODE -ne 0) { throw 'Runtime preparation failed' }
$runtime = (Resolve-Path biometric-zkfinger/build/zkfinger16k-runtime).Path
.\gradlew.bat -p scripts/tests/maven-consumer "-PbiometricVersion=$version" "-PmavenConsumerRepository=$candidate" "-PzkFinger16kRuntime=$runtime" :app:verifyZkForkDebug :app:verifyZkForkMinified --console=plain
if ($LASTEXITCODE -ne 0) { throw 'APK verification failed' }
adb -s $serial install -t --abi arm64-v8a scripts/tests/maven-consumer/app/build/outputs/apk/zkFork/minified/app-zkFork-minified.apk
if ($LASTEXITCODE -ne 0) { throw 'Install failed' }
adb -s $serial shell am instrument -w dev.skomlach.biometric.mavenconsumer.zkfork/dev.skomlach.biometric.mavenconsumer.ZkForkProbe
```

Verify the instrumentation output, since ADB can exit successfully on test failure.
Expect code `-1`, pageSize `16384`, moduleId `1962625682`, four successful library
loads and zero for both init and free. This does not exercise USB permissions,
enrollment, matching or a physical scanner. Remove the test package after the check
with `adb -s $serial uninstall dev.skomlach.biometric.mavenconsumer.zkfork`.
For the unminified comparison, repeat installation and the probe with
`debug/app-zkFork-debug.apk` instead of `minified/app-zkFork-minified.apk`.
