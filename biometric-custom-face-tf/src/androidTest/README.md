# Intel FaceTF photo fixtures

`assets/facetf-fixtures/synthetic-portrait-sheet.png` was generated for this test with OpenAI ImageGen. The two columns on the left depict fictional fraternal twins. The column on the right depicts a fictional unrelated person. Each top-row portrait has a corresponding lower-row variant with different lighting, expression, and slight head tilt. The source image is a 1536 × 1024 grid of six equally sized tiles.

The test feeds these tiles to ML Kit and Intel 0095. It compares the resulting vectors and checks enrollment frame admission with a composite containing two faces. The vectors stay in memory. These tests do not start camera capture, the authentication flow, or liveness. The fixture does not measure false-accept rates on real populations.

Run `:biometric-custom-face-tf:connectedDebugAndroidTest` with `-Pandroid.testInstrumentationRunnerArguments.class=dev.skomlach.biometric.compat.engine.internal.face.tensorflow.IntelFaceAssetMatchingTest` for a connected Android test target. The portraits and test adapter are included only in the instrumentation APK.
