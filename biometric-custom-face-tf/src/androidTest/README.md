# Intel FaceTF photo fixtures

`assets/facetf-fixtures/synthetic-portrait-sheet.png` was generated for this test with OpenAI ImageGen. The two columns on the left depict fictional fraternal twins. The column on the right depicts a fictional unrelated person. Each top-row portrait has a corresponding lower-row variant with different lighting, expression, and slight head tilt. The source image is a 1536 × 1024 grid of six equally sized tiles.

`assets/facetf-fixtures/synthetic-portrait-pairs.png` is a second OpenAI ImageGen sheet of eight fictional adults. It includes different ages, complexions, facial hair, glasses, expressions and head angles. Each column pairs a reference with the image immediately below it, first in rows 1–2 and then in rows 3–4. The grid is 4 × 4 on a 1254 × 1254 image. Calculate each tile edge from the full image dimensions to preserve the last pixels.

The instrumentation APK feeds all 22 tiles to ML Kit, Intel 0095, and MiniFASNetV2. Each of the 11 reference portraits is checked against all 11 alternate views, including across sheets. The 121 comparisons per backend comprise 11 matching and 110 distinct pairs. The test compares the GPU and CPU paths under the effective device policy, verifies CPU fallback near the PAD threshold, and checks enrollment frame admission in a composite with two faces. It creates and deletes synthetic profiles in the isolated test package. Static portraits exercise inference and the scoring window without measuring physical liveness or population error rates. Camera2 capture, exposure, rotation, and YUV conversion are outside this test.

The PAD boundary test uses a fixed numerical RGB pattern after all portrait comparisons. The pinned MiniFASNetV2 scores it at about 0.085020 on CPU, just inside the recheck band above the default threshold of 0.085. The same managed model must run every initial portrait on GPU, recheck the boundary on CPU and stay on CPU for the replay. A model or policy change that moves the probe outside the band fails the test.

Run `:biometric-custom-face-tf:connectedDebugAndroidTest` with `-Pandroid.testInstrumentationRunnerArguments.class=dev.skomlach.biometric.compat.engine.internal.face.tensorflow.IntelFaceAssetMatchingTest` for a connected Android test target. The portraits and test adapter are included only in the instrumentation APK.

`comparesMiniFasFullPrecisionGpuBackendsUsingIdenticalTensors` compares the pinned MiniFASNetV2 model with variants that use a direct NHWC input and replace 33 `GREATER`/`MUL`/`SELECT` chains with equivalent `PRELU` operations. LiteRT's strict GPU-only `CompiledModel` runs in FP32. The test requires the original model on automatic GPU and the fused variant on OpenCL to agree with CPU. Read `FaceTfAssetTest` in logcat for per-mode differences and the availability of explicit backends.

`IntelPreluGpuCompatibilityTest` independently expands each Intel 0095 scalar PReLU coefficient across the activation channels, then compares the result with the packaged overlay. It checks CPU embedding parity and runs the production GPU graph in FP32. Read `FaceTfIntelGpuProbe` for the embedding differences and the original graph's GPU compilation result.

`MiniFasGpuOperatorProbeTest` runs the first activation operators in isolation on numeric tensors. It requires the OpenCL output to match the independent per-column reference. The LiteRT 1.4.2 delegate previously used the mask from column zero on Pixel 7a and OnePlus 8T. The [SelectV2 code in 2.4.2](https://github.com/google-ai-edge/LiteRT/blob/v2.4.2/tflite/delegates/gpu/common/tasks/select_v2.cc) uses the output column when the condition has full width.

## Manual MiniFASNetV2 camera comparison

Run only with a consenting participant, the unlocked phone in the foreground, and camera permission granted to the isolated test package. Prepare one presentation per invocation. Use `live` for a real face, `print` for a printed photo, or `video` for playback on another screen. Keep all live faces outside the camera view during the two replay tests. Place the subject at the same distance in even light. The test does not verify the operator-supplied presentation label.

After installing the debug instrumentation APK, select one device and the exact class. The regular test suite skips camera capture.

```shell
adb -s SERIAL shell am instrument -w -r -e class dev.skomlach.biometric.compat.engine.internal.face.tensorflow.MiniFasNetPresentationTest -e faceTfPresentation live dev.skomlach.biometric.custom.face.tf.test/androidx.test.runner.AndroidJUnitRunner
```

Each invocation captures up to 7.5 seconds. Press Back to stop. Repeat each presentation independently, then revoke the test package's camera permission. No image, embedding or profile is saved. The test compares the standard crop and a test-only 1.4× cap on the same eligible frames using the same CPU model, threshold and independent voting windows. Consecutive eligible frames approximate identity warmup without matching a person.

Read the instrumentation stream for paired frames, differing bounds, blur rejections, each crop's first decision and its count of frames at or above the threshold. A pass for either crop on a print or video fails the test. Each deciding window must include a vote with different crop bounds. No usable frames, identical deciding crops or a missing decision are inconclusive and cannot count as evidence of resistance. This comparison measures PAD only, without performing sign-in.
