# Android library compatibility

Run from the repository root with JDK 21. Use the project Android SDK, Sherpa and ZKFinger
SDK configuration. This creates local unsigned release artifacts. It never publishes them.

```sh
bash gradlew -I scripts/tests/stage-mobile-debug.init.gradle :stageMobileRelease \
  :biometric-api:bundleReleaseAar :biometric-custom-behavior-litert:bundleReleaseAar \
  -PmobileVendorSdks=true --no-configure-on-demand --console=plain
bash gradlew -p scripts/tests/android-api check --console=plain
```

Mobile bindings CI runs this comparison on pull requests with `-PportableApi=true`
after the portable stage. This skips only ZKFinger and Sherpa. For all 12 modules, select
`vendor_api` in a manual run on the default branch. It requires a trusted Linux runner
labelled `biometric-vendor` with JDK 21, the Android SDK and pinned vendor SDKs outside
the checkout. Configure `sherpaOnnxSdkDir` and `zkFingerSdkDir` in its Gradle properties.
Keep that runner isolated from untrusted workflows. A portable pass alone does not cover
vendor modules.

The checker reads each release AAR's own `classes.jar`. It compares public and protected
classes, fields and methods, JVM descriptors, generic signatures, inheritance, selected
modifiers, bridges, Kotlin visibility and default dispatch. It flags additions of abstract
methods on existing types. Missing or empty inputs fail. Treat flagged changes as review
items. This is a conservative JVM surface check. Kotlin parameter names, nullability,
inline bodies, constant values, resources, embedded dependencies, JNI and runtime behavior
still need separate checks.

The eight modules listed in `AndroidApi.PREVIOUS` are pinned to their 2.4.rc-56 AARs.
Bridge, Compose, Behavior and Behavior LiteRT lack that baseline. Their first local
2.4.rc-57 candidate defines the initial contract. These four comparisons detect future
drift only.

To reproduce the initial files, use an empty baseline directory in a separate checkout
with the original candidate built and all eight earlier AARs named
`<module>-2.4.rc-56.aar` in a trusted local directory. Pass
`-PrecordApiFrom=/absolute/path/to/earlier-aars` to `checkAndroidApi`.
Recording uses create-only writes. Never regenerate baselines in CI.
Review each difference against the released artifact before advancing a baseline.
