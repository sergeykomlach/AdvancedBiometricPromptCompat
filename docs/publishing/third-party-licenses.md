# Third-party licences for release artifacts

The project code is Apache-2.0. The inventory below covers binaries bundled directly by this
checkout and optional SDK boundaries. Maven dependencies carry the terms of their publishers.

| Component | Provenance and terms | Distribution |
|---|---|---|
| MiniFASNetV2 2.7× | [Pinned LiteRT conversion](https://huggingface.co/litert-community/Silent-Face-Anti-Spoofing-LiteRT/blob/8a432bb71f31068a76238f059521f2a3d419faf3/silentface.tflite) of Minivision's Apache-2.0 checkpoint | FaceTF's default liveness model. `minifasnet_v2.LICENSE.txt` ships beside the model in the AAR and APK. |
| Intel 0095 | [Pinned Apache-2.0 OpenVINO model manifest](https://github.com/openvinotoolkit/open_model_zoo/blob/af810de42bcf460a18610481f639dcdc86249e69/models/intel/face-reidentification-retail-0095/model.yml) and [Hugo Cornellier's conversion notice](https://github.com/hugocornellier/face_detection_tflite/blob/4a533e273fcced0d9c0b2f272655b15d9e994d0a/NOTICE) | FaceTF embedding model. The full licence and relevant converter NOTICE ship beside the model and under AAR `META-INF/`. |
| Legacy FaceAntiSpoofing | [Pinned upstream MIT asset and licence](https://github.com/syaringan357/Android-MobileFaceNet-MTCNN-FaceAntiSpoofing/tree/d635649e711f5e16e6cd3dc06cbb329cd8d1d3b7) | Retained for direct calls to the legacy scorer. Its MIT notice ships beside the asset in the AAR and APK. |
| Tencent Soter Core 2.1.19 | [Tencent release](https://github.com/Tencent/soter/releases/tag/2.1.19). The bundled JAR matches `classes.jar` from the [JitPack AAR](https://jitpack.io/com/github/Tencent/soter/soter-core/2.1.19/soter-core-2.1.19.aar). See the [upstream BSD-3-Clause notice and Apache-2.0 component terms](https://github.com/Tencent/soter/blob/2.1.19/LICENSE). | Core AAR includes the JAR and canonical licence. The licence asset also propagates to the APK. |
| Huawei LocalAuthentication 1.0.1 | [Huawei integration guide](huawei-localauthentication.md) and [original JAR hash](../../biometric/THIRD_PARTY_NOTICES.md#huawei-localauthentication-101) | Compatibility exception for the pinned JAR in the core AAR only. The POM has no Huawei dependency. Redistribution rights remain unverified in this repository. |
| ZKTeco ZKFinger and Sherpa ONNX vendor inputs | See [SDK acquisition and checksums](README.md#reproducible-build-inputs). | Compile-only for the published adapters. Local demo and test variants can add their own runtime and model files under the applicable terms. |

The [FaceTF notices](../../biometric-custom-face-tf/THIRD_PARTY_NOTICES.md) and
[core notices](../../biometric/THIRD_PARTY_NOTICES.md) record exact bundled file hashes.
The training datasets for the bundled MiniFASNetV2 and Intel conversion are unconfirmed.
The model grants do not establish rights to redistribute training images or authorize processing
the end user's biometric data.

The earlier `mobile_face_net.tflite` has been replaced by Intel 0095. The Huawei binary and the
unused `deepfake_detection_model.tflite` are excluded from the current release tree. The unused
model has no verified redistribution grant. This cleanup applies to the new distribution.
Earlier Git revisions or published artifacts remain a separate matter for the repository owner.

## Device catalogues

`common` ships [separate notices and source references for the device snapshots](../../common/src/main/assets/devices/THIRD_PARTY_NOTICES.md),
including the AndroidTrackers MIT and NowROM GPL-3.0 texts. The notices distinguish the aggregator
licences from the terms of the underlying device data.

**Open public-release blocker.** `common` still embeds the GSMArena-derived
`specifications.json`. The library can also fetch the same derivative from the project's GitHub
repository. The [GSMArena terms](https://www.gsmarena.com/terms.php3) require prior written
permission for distribution beyond the stated exceptions. The project has no recorded grant
for this snapshot. Keep local validation separate from distribution until the owner records
clearance or replaces or excludes the dataset.

## Verification

The local Maven candidate check verifies the selected release artifacts and their Android
consumer. Run the [publishing checks](README.md#local-regression-checks-no-upload) before
uploading a candidate. Check the open data blocker and assess presentation-attack resistance
separately from licence compliance.
