# Third-party notices

## Huawei LocalAuthentication 1.0.1

The core AAR bundles `libs/localauthentication-1.0.1.jar` for the Huawei 3D face route.
The original project JAR (Git blob `eff935e9c6b5a4c0d4cea5daf1df98e286802fc6`)
has SHA-256 `852697c5f7189d681b24cb0e11e94e91e3956aae42ad1f038199008e1868cc10`.
AGP 8.13.2 repackages the same six class files with SHA-256
`b38b94b4ba31f9c44ddeeca6d134670e50ff8794098d508d0034420374d442d6` for the resulting JAR.
See the [Huawei LocalAuthentication documentation](https://developer.huawei.com/consumer/en/doc/Security-Guides/introduction-0000001051219741/)
for SDK information and applicable terms.

## Tencent Soter Core 2.1.19

This version retains the `SoterDeviceResult` parcelable and `ISoterService.getDeviceId()`
used by the existing AIDL contract. The `libs/soter-core2.1.19.jar` compatibility dependency is byte-identical to `classes.jar`
inside the [JitPack AAR](https://jitpack.io/com/github/Tencent/soter/soter-core/2.1.19/soter-core-2.1.19.aar)
built from [Tencent's 2.1.19 release](https://github.com/Tencent/soter/releases/tag/2.1.19).
The JAR SHA-256 is `0609e04218d334f1024312d4417fa7e385557580d7116a9792237f3214fa0b02`.

Copyright (C) 2017 THL A29 Limited, a Tencent company. All rights reserved.

The [Soter 2.1.19 upstream licence](https://github.com/Tencent/soter/blob/2.1.19/LICENSE)
contains the BSD-3-Clause text and the separate Apache-2.0 component terms. A copy is included
at [third-party-licenses/TENCENT-SOTER-2.1.19-LICENSE.txt](third-party-licenses/TENCENT-SOTER-2.1.19-LICENSE.txt).
It ships under `META-INF/third-party-licenses/` in the AAR and documentation JAR, and as
`assets/TENCENT-SOTER-2.1.19-LICENSE.txt` in the AAR and consuming APK.
