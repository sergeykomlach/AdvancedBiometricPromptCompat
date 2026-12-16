# Huawei LocalAuthentication

The `biometric` AAR includes Huawei LocalAuthentication 1.0.1 for `FACE_HUAWEI3D`.
The existing authentication calls work without a Huawei Maven repository or a separate
LocalAuthentication dependency. If your app added `com.huawei.security:localauthentication`
for an SDK-optional version, remove that dependency to avoid duplicate classes.

On Android 10 and later the SDK looks up the device's Huawei face manager. The route remains
unavailable when the firmware provides no manager. The legacy Huawei and Honor routes keep
their existing capability checks.

Follow Huawei's [integration instructions](https://developer.huawei.com/consumer/en/doc/Security-Guides/androidstudio-process-0000001051659724/)
and [permission requirements](https://developer.huawei.com/consumer/en/doc/Security-Guides/add-permissions-0000001129797541/). For the
SDK-backed route on EMUI 10.0, the library includes the Android camera runtime permission in the
selected module's permission list and checks access before each SDK attempt. The check uses
`ro.build.version.emui` on Huawei Android 10 devices and falls back to the Huawei 10.0 firmware
build number if that property is unavailable. When neither signal identifies EMUI 10.0, the library
does not request camera access speculatively. Hosts that know their firmware requires it should
obtain the permission before starting this route. The system BiometricPrompt, legacy Huawei and
Honor routes do not inherit the SDK requirement. Huawei requires the framework face recognition permission in
the merged manifest and may require additional app setup on supported firmware. Include Huawei's
[SDK disclosure](https://developer.huawei.com/consumer/en/doc/Security-Guides/sdk-data-security-0000001130052095/)
in the app's privacy information where applicable.

The packaging exception covers only the [pinned 1.0.1 JAR](../../biometric/THIRD_PARTY_NOTICES.md#huawei-localauthentication-101)
in `biometric`. The Maven POM has no Huawei dependency. Check the applicable
[Huawei terms](https://developer.huawei.com/consumer/en/doc/Security-Guides/introduction-0000001051219741/)
before redistribution.
