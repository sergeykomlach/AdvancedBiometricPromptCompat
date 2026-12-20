# Software biometric security boundaries

SoftwareBiometric providers return application-level matching results. They do not unlock Android Keystore authentication-per-use keys. Provider priority is routing preference, not biometric strength or certification.

Without a requested cryptographic operation, `LegacyBiometric` and `BiometricPromptCompat`
return a null crypto object and `CryptoSecurityLevel.NONE`. For an operation bound to
authentication, verify that the requested operation succeeds with its prepared key.
App-managed fallback remains labeled `APP_FLOW_NOT_BIOMETRIC_BOUND`.

## TFFace

The host app must authorize each FaceTF enrollment before calling `setupBiometric`, including
when upgrading a MobileFaceNet profile. FaceTF does not prompt for the device screen lock.
Liveness checks assess the current capture and cannot establish ownership of an old profile.
If only legacy profiles exist, require another trusted sign-in method before starting setup.
Never start enrollment automatically after a failed sign-in.

FaceTF prefers a usable Camera2 front camera, then an eligible Camera2 external
source. If neither is available, a 64-bit process (arm64-v8a or x86_64) can
use a USB host and a directly attached UVC webcam through DroidUVC. Hardware
discovery checks the USB video interfaces without opening the device. Preparation
requires Android CAMERA permission and a separate grant for that USB attachment.
Capture negotiates an MJPEG or YUYV mode from 640×480 through 1920×1080 at
1–60 fps. Mount the webcam upright. A missing format, disconnection or denied
grant ends the attempt. Reconnect the camera and start a new request to retry.

External cameras are compatibility sources. The default `TRUSTED_CAPTURE`
policy excludes them from authentication. Use `BiometricTrustLevel.COMPATIBILITY`
only for requests that explicitly accept this lower assurance. A USB grant
authorizes access to the device and provides no proof of image origin.

Intel 0095 profiles keep their existing format. The older 192-dimensional MobileFaceNet
templates cannot be converted into 256-dimensional Intel embeddings. FaceTF stores the
pending cleanup ID with the new template. An enrollment snapshot checks that this exact
ID has been published by `setupBiometric` and is still readable before removing the old
`registered` collection from `tf_storage_v2`. This retires **all** incompatible templates
in the app's shared FaceTF store. It preserves other Intel profiles and lockout counters.
Rollbacks discard pending IDs. Interrupted cleanup retries on a later snapshot. Direct
model writes do not authorize cleanup. Apps with multiple accounts must account for the
shared store when authorizing a replacement.

Anti-spoofing is required by default, including enrollment. Missing/disabled inference fails closed. Valid scores must fill the liveness window before enrollment or authentication can succeed; pending samples are not failures and not passes. The final candidate always receives a current check even when frame-stride sampling would skip it.

FaceTF uses MiniFASNetV2 for passive PAD. Its effective spoof threshold is capped at
`0.085`. Setting a lower `antiSpoofingScoreThreshold` tightens the gate, and the
`STRICT` profile lowers the threshold further. The score is specific to this model.
The default policy requires three consecutive identity matches and four live votes
within a window of up to six samples. The current score and window mean must also pass.
In `AFTER_CANDIDATE` mode, `antiSpoofingWarmupMatches` includes the current match
of the same identity. By default the first vote is on match two, so the earliest
sign-in is on match five. A terminal match still needs a current vote after warmup.
Enrollment and `BEFORE_RECOGNITION` do not use this identity warmup.

For passive verification and enrollment on cameras using continuous autofocus,
ML Kit can meter the face while focus, exposure, brightness and face size settle.
This initial wait is capped at 1.5 seconds from the first camera frame, including
the initial camera warmup. Fixed-focus cameras and timed challenges skip the
additional wait. The deadline only starts normal analysis. It cannot accept a
face or discard a liveness vote. Trusted cameras that support exposure regions
can meter a stable face even without autofocus. Fixed lenses retain their preview
size and receive no focus commands. If optional controls fail, the provider
returns to the original preview request and discards partial evidence.

The sharpness check runs before PAD and uses a separate crop. Production uses
the model's 2.7× context, limited by the available frame. The
[manual comparison](../biometric-custom-face-tf/src/androidTest/README.md)
also evaluates a 1.4× cap in the test APK only. A lower rejection rate on live
subjects does not establish resistance to prints or screen replays. The manager
never retries a failed PAD decision with a different crop.

Enrollment compares each candidate to the first accepted embedding in the sequence.
A capture gap resets the evidence. A definitive spoof ends the attempt without an
automatic retry. It counts once against the sign-in budget. Enrollment cannot reset
the budget. Camera capture is required by default for both operations.

With bundled LiteRT 2.4.2, adaptive `AUTO` chooses a common execution preference
for Intel 0095 and MiniFASNetV2 at the first usable frame of a trusted sign-in.
It starts on CPU when there is no history or either GPU model is still preparing.
It learns across captures from complete foreground pairs, without running extra
camera frames or waiting for a benchmark. Mixed results and CPU retries cannot
train the selector. It gathers at least 20 steady pairs on CPU, then at least
20 on GPU, in consecutive captures. The first complete pair still contributes
to authentication. Its latency is tracked separately on a change of backend.
The preference stays fixed during capture. `CPU_ONLY` skips GPU preparation.
The CPU models are ready while the GPU compiles in the background. GPU is used
only after deterministic probes agree with the CPU reference. A busy GPU
worker, unavailable GPU inference, or invalid GPU output falls back to CPU
with the same input and policy.

The manager keeps a bounded history of durations in the app's private cache.
The file contains timing statistics and integrity metadata only. It expires after
seven days without updates and is invalidated by firmware, app or relevant
execution configuration changes. Cache access runs on a separate I/O thread.
Once both modes have enough measurements, GPU must improve the median by more
than 5% without increasing P95 by more than 5% or increasing the fraction of
pairs over 100 ms. After 16 consecutive captures the selector normally samples
the other mode. A first pair over 100 ms after a switch extends that interval
to 48. If GPU wins on median but loses on stability, it gets a fresh probe
after 8 captures (16 after a costly switch or a missed GPU deadline). When at
least three steady pairs from a probe beat the current mode under the same
criteria, the alternative starts a fresh trial. It must reach 20 samples again
before the selector can settle on it. The cache version changes only for
timing history. Enrolled templates are independent of this cache.
Enrollment, untrusted inputs and explicit backend overrides do not train this history.
Setting `allowAdaptiveDeviceTuning` to false also opts out of timing-based selection.

Configure FaceTF before the manager first resolves its settings. The LiteRT 1.4.2
compatibility database and `forceDeviceClass` affect performance classification only.
The manager skips legacy EGL classification on the first-frame path. Explicit
device-class queries retain the legacy compatibility check.
The default policy now uses the former high-end requirements on every device. The
effective Intel distance limit is `0.98` by default and `0.96` with `STRICT`.
The compatibility flag `relaxedPolicyOnLowEndDevices` has no effect. Disabling
`allowAdaptiveDeviceTuning` or `strictPolicyOnModernDevices` explicitly selects
the configured baseline without the default tightening. This can change rejection
rates on older hardware. CPU and GPU use the same acceptance policy.

Intel 0095 expands 48 scalar PReLU coefficients across their channels for GPU.
The original graph and normalized embedding format remain the CPU reference.
Enrollment uses CPU embeddings for storage. GPU comparisons near the match,
lockout, or identity-ranking boundaries are recalculated on CPU.

PAD uses CPU for scores near the threshold. If the mean of a window containing
GPU scores is within the GPU tolerance of the threshold, the window is reset
and fresh CPU scores are required before making a decision.
Bundled LiteRT 2.4.2 has native binaries for `arm64-v8a`, `armeabi-v7a`, and
`x86_64`. FaceTF requires a compatible native library in the host process.

`TensorFlowFaceConfig(requireAntiSpoofingForAuthentication = false)` is an explicit compatibility opt-out: unavailable PAD may be accepted. To disable PAD entirely this opt-out must accompany `antiSpoofingEnabled = false` or the relevant flow/mode setting. This reduces assurance and should not be used for sensitive operations.

Head-turn challenges remain opt-in (`faceChallengeEnabled`). The manager reports `ACTIVE_CHALLENGE` only when enabled, otherwise `PASSIVE_MATCH`. Neither label certifies resistance to presentation attacks; physical spoof evaluation remains necessary.

## VoiceAuth and Sherpa ONNX

Both implement passive speaker matching. Their public PCM inputs may be caller-supplied, so their baseline profile permits compatibility capture and does not claim trusted-capture provenance. The phrase is metadata, not an ASR verification of what was spoken. Short-window exact-PCM duplicate detection is not protection against acoustic replay or generated speech. Stronger guarantees require a separate validated challenge/PAD implementation, not a different enum value.

Sherpa remains independent of VoiceAuth and has higher provider priority. Each has its own enrollment/storage namespace. A fallback requires an enrollment usable by the selected provider; embeddings are not interchangeable.

Automatic voice capture has a 30-second deadline across retries. Recorder startup
errors report hardware unavailability without consuming biometric attempts.
For caller-supplied audio, `setVoicePcmSamples` accepts one to five nonempty samples,
each up to 12 seconds at 8–96 kHz. An invalid batch throws `IllegalArgumentException`
and leaves the previous builder input intact. Use `clearVoiceSample()` to remove it.

## Behavior and ZKFinger

Behavior exposes a passive compatibility profile because callers can submit samples without an interactive capture nonce. Interactive capture checks do not make the compatibility path an active challenge.

ZKFinger's vendor-backed profile describes SDK matching, not Android hardware-backed biometric cryptography or a certified liveness result.

## Deployment gates

Do not use software success as evidence that a hardware-auth-bound operation was authorized. Validate enrollment changes, lockout, cancellation, unavailable storage, absent optional runtimes and physical spoof/replay behavior in the consuming application. Refer to the [hardening roadmap](superpowers/plans/2026-09-21-biometric-hardening-roadmap.md) for open provider-selection, licensing and UI work. This document is not a claim that those gates have passed.
