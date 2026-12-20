# Third-party notices

## USB video capture

FaceTF depends on [DroidUVC 0.2.1](https://repo.maven.apache.org/maven2/io/github/mikimn/droiduvc/0.2.1/)
by Miki Mints (Apache-2.0). The [upstream project](https://github.com/mikimn/polaroid)
uses libuvc. Its Android archive supplies the native USB driver for arm64-v8a and x86_64.
The driver is loaded only for direct USB capture.

## MiniFASNetV2 liveness asset

FaceTF uses LiteRT Community's [MiniFASNetV2 2.7× conversion](https://huggingface.co/litert-community/Silent-Face-Anti-Spoofing-LiteRT/blob/8a432bb71f31068a76238f059521f2a3d419faf3/silentface.tflite)
under Apache-2.0. It is based on Minivision's
[published checkpoint](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/blob/b6d5f04ad78778917853b25c778acef6d5626d15/resources/anti_spoof_models/2.7_80x80_MiniFASNetV2.pth)
and [Apache-2.0 license](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/blob/b6d5f04ad78778917853b25c778acef6d5626d15/LICENSE).
Copyright 2020 Minivision. The publisher does not identify the training dataset.

The bundled `tf_bio/minifasnet_v2.tflite` preserves the converter's bytes. Its SHA-256 is
`4ff758f470b757d9005b418c9978693f09b8f2a5e7b7ee848c160db21208e1b2`.
The full license ships beside the model in `tf_bio/minifasnet_v2.LICENSE.txt`.

## Legacy FaceAntiSpoofing asset

`src/main/assets/tf_bio/FaceAntiSpoofing.tflite` is byte-identical to the
[upstream asset](https://github.com/syaringan357/Android-MobileFaceNet-MTCNN-FaceAntiSpoofing/blob/d635649e711f5e16e6cd3dc06cbb329cd8d1d3b7/app/src/main/assets/FaceAntiSpoofing.tflite).
Its SHA-256 is `a980757d55e2835aff69f2fa9b04914e21d426dd8a43588c2982d50e8038ec02`.
It remains available for direct callers of the legacy scorer.

Copyright (c) 2019 syaringan357. The [MIT license](https://github.com/syaringan357/Android-MobileFaceNet-MTCNN-FaceAntiSpoofing/blob/d635649e711f5e16e6cd3dc06cbb329cd8d1d3b7/LICENSE)
ships beside the model in `tf_bio/FaceAntiSpoofing.LICENSE.txt`.

The TensorFlow Lite and LiteRT runtime dependencies are resolved from their own artifacts. Their
notices remain governed by those distributions; this project does not relabel them as its own
Apache-2.0 code.

## Previous MobileFaceNet embedding model

The former `mobile_face_net.tflite` asset was byte-identical to [Esteban Uri's 2020 TFLite
export](https://github.com/estebanuri/face_recognition/blob/101d2b404d5aeb381bcaa10b72bcc7e140d3ab97/android/app/src/main/assets/mobile_face_net.tflite).
Its SHA-256 is `b67366e085ec9f6c2afb05c10397a46edeb823367abaec77f64f5ce946ac2847`.
The [conversion article](https://medium.com/@estebanuri/real-time-face-recognition-with-android-tensorflow-lite-14e9c6cc53a5)
identifies Sirius AI as the upstream project. Twenty-one trained constant buffers also match the
[Sirius AI checkpoint](https://github.com/sirius-ai/MobileFaceNet_TF/commit/26021f6fb435f3d6082b55f94a0774bcf49bc65a),
whose release identifies MS1M-V2 as its training dataset. [InsightFace's dataset and model terms](https://github.com/deepinsight/insightface#license)
limit use to non-commercial research. Current AARs use the Intel embedding model below.

## Intel face embedding asset

Intel's `face-reidentification-retail-0095` is a mobile-sized face matching network. Intel's
[model manifest](https://github.com/openvinotoolkit/open_model_zoo/blob/af810de42bcf460a18610481f639dcdc86249e69/models/intel/face-reidentification-retail-0095/model.yml)
applies Apache-2.0 to its OpenVINO model files. The bundled `tf_bio/intel0095_float32.tflite` is
Hugo Cornellier's
[Apache-2.0 TFLite conversion](https://github.com/hugocornellier/face_detection_tflite/blob/4a533e273fcced0d9c0b2f272655b15d9e994d0a/assets/models/intel0095_float32.tflite).
Its SHA-256 is `0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0`. The
[conversion notice](https://github.com/hugocornellier/face_detection_tflite/blob/4a533e273fcced0d9c0b2f272655b15d9e994d0a/NOTICE)
records the ONNX and LiteRT conversion and its RGB normalization. The original model is from
Intel Corporation. The conversion is by Hugo Cornellier (copyright 2026). Intel does not
identify the exact training dataset in its model card. The Apache-2.0 license and the applicable
Intel section of the converter's notice ship as `tf_bio/intel0095.LICENSE.txt` and
`tf_bio/intel0095.NOTICE.txt`. They are also included under `META-INF/third-party-licenses/`
in the AAR and documentation JAR as `INTEL-APACHE-2.0.txt` and `INTEL-MODEL-NOTICE.txt`.

FaceTF also bundles an Apache-2.0 GPU overlay, `tf_bio/intel0095_gpu_prelu.patch`.
It expands 48 scalar PReLU slope tensors by repeating their original Float32 values
across activation channels. The stock model and embedding format are preserved.
`python scripts/generate-intel0095-gpu-patch.py --check` verifies the overlay from the
pinned upstream conversion. Its SHA-256 is
`5531889efa4b5c6c11b3c7d71dcfb000fe866087b53a59d861bfcda5308c2316`, and the resulting
GPU graph SHA-256 is `f9eb9d5829943cb6734f9e36193f8b5cb89e556331ba77fa4b1044a734ba43a7`.

The conversion takes `FLOAT32` RGB in `[-1, 1]` with shape `[1, 128, 128, 3]` and returns
`FLOAT32` embeddings of shape `[1, 256]`. The matcher L2-normalizes the vectors and uses the
[five-landmark crop](https://docs.openvino.ai/2023.3/omz_models_model_face_reidentification_retail_0095.html).
The default effective match requires normalized Euclidean distance below `0.98`, equivalent
to cosine similarity above `0.5198`. The earlier offline check used a distance limit of
`1.0`, public NASA photos, LiteRT CPU and alternative landmark detection. Validation of the
current policy requires Android capture and presentation-attack checks on target devices.

Legacy profiles remain in protected storage `tf_storage_v2`, under `registered`. Intel
enrollments use `tf_storage_intel_0095_v1` and carry the model identifier in each record.
MobileFaceNet embeddings cannot be converted to Intel templates. The host app must verify
the user's identity before calling `BiometricPromptCompat.setupBiometric` with the FaceTF
software route. FaceTF uses a fresh live capture during staged enrollment without a separate
screen-lock prompt. Publication of the new Intel enrollment authorizes removal of the
incompatible MobileFaceNet templates. Failed and canceled setups retain the legacy data.
The cleanup preserves lockout counters and existing Intel records.
See [migration details](../docs/software-biometric-security.md#tfface).

## Legacy LiteRT compatibility data

`tf_bio/legacy_gpu_compatibility.bin` preserves the device rules the FaceTF performance
profile used with the TensorFlow Authors' Apache-2.0 LiteRT 1.4.2 GPU delegate.
The bytes come from the published
[`com.google.ai.edge.litert:litert-gpu:1.4.2` AAR](https://maven.google.com/web/index.html#com.google.ai.edge.litert:litert-gpu:1.4.2)
with SHA-256 `8ab4874ed6d1e028e2e4640176c35af6e92fcec4d1d8fbbb12dd9a38196eb224`.
Read 132,604 bytes from offset 388,624 in `jni/arm64-v8a/libtensorflowlite_gpu_jni.so`
to reproduce the snapshot, with SHA-256
`30d5f4a5a98e82c2f2a9d67ab8b5a0459a64464d022e27af484a09e05c321d20`.
The AAR's license ships as `tf_bio/legacy_gpu_compatibility.LICENSE.txt`. The snapshot
only informs profile selection. Inference uses LiteRT 2.4.2 and its CPU fallback.
