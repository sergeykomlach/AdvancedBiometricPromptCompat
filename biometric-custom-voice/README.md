# Biometric Custom Voice

Software voice biometric provider for `BIOMETRIC_VOICE`, included in the standard release batch.

The module follows the same `SoftwareBiometricProvider` contract as the TF face,
ZK fingerprint, and behavior providers. Its `VoicePromptFactory` supplies built-in microphone
capture through the normal prompt lifecycle, bound to the selected `VoiceBiometricManager`.
Capture requires granted microphone permission. Callers can also supply
recorded PCM audio or a precomputed embedding through the typed builder helpers below.
The provider handles quality checks, enrollment, scoring, lockout, hints, and errors through
a small Kotlin engine boundary:

- `VoiceSample` accepts either caller-provided PCM float audio or a precomputed
  speaker embedding through the request `Bundle`.
- `CepstralVoiceEngine` is the default dependency-free PCM backend. It extracts
  MFCC-style cepstral features, applies per-utterance normalization, filters
  near-silent frames, and returns both frame-level features and a normalized
  speaker-like embedding. PCM input is preprocessed with DC-offset removal,
  adaptive leading/trailing silence trimming, noise-floor gating, and voiced
  duration checks before features are extracted. The preprocessor also rejects
  clipping-heavy samples and repeated loop-like audio before scoring.
- Enrollment trains a lightweight diagonal GMM speaker model when frame-level
  features are available. Authentication prefers GMM log-likelihood scoring and
  falls back to embedding cosine only for legacy templates or external engines
  that provide embeddings without frames.
- `BasicVoiceEngine` remains as a deterministic legacy/simple embedding helper
  for tests and experiments.
- `VoiceEngineProvider` can be registered through Java `ServiceLoader` by an
  optional backend module. The highest-priority available provider is used; if
  no provider is available, the module falls back to `CepstralVoiceEngine`.
- `VoiceTemplateStore` stores only normalized embeddings in protected
  preferences; raw audio is not persisted. Batch enrollment embeddings are
  normalized, filtered for outliers, augmented with a centroid template, and
  paired with a compact GMM model before storage when possible.
- `VoiceBiometricManager` handles microphone permission, lockout, enroll,
  authentication, and template removal. Diagnostic logs include sanitized
  preprocessing metrics such as raw/voiced duration, frame counts, clipping
  ratio, and repeated-chunk ratio; raw PCM and embeddings are not logged.

Supported extras:

- `voice.sample_rate`: PCM sample rate in Hz.
- `voice.pcm_float`: mono PCM samples normalized to `[-1.0, 1.0]`.
- `voice.sample_count`: optional number of enrollment PCM samples in the bundle.
  Batch samples are read from `voice.pcm_float.0`, `voice.pcm_float.1`, and so on.
- `voice.embedding`: optional precomputed speaker embedding.
- `voice.phrase`: optional phrase label. When absent, authentication is treated
  as text-independent and is suitable for multilingual speaker-embedding
  backends. When present, phrase mismatch is treated as a different template
  family.

Consumer apps should prefer the typed `BiometricPromptCompat.Builder` helpers
instead of writing these keys manually:

- `setVoicePcmSample(sampleRateHz, pcmFloat)` for one recorded utterance.
- `setVoicePcmSamples(sampleRateHz, pcmSamples)` or the vararg overload for
  enrollment batches. Up to five non-empty samples are included in one request.
- `setVoiceEmbedding(embedding)` for an external speaker-recognition backend.
- `setVoicePhrase(phrase)` when the request should be phrase-bound.
- `clearVoiceSample()` when reusing a builder and removing caller-provided voice
  input.

This is intentionally not a direct copy of Ye83/VAD-Speaker-Recognition-for-
Android or other demo apps. Those projects are useful as backend references for
a future VAD + ONNX Runtime speaker embedding implementation, but their demo app
layout, hardcoded paths, native assets, and model packaging are not suitable for
this library API as-is.

Optional multilingual engines should implement `VoiceEngineProvider` in a
separate module and register it at:

`META-INF/services/dev.skomlach.biometric.compat.engine.internal.voice.VoiceEngineProvider`

## Engine identity and direct enrollment writes

Each provider keeps a process-local history of up to 256 recording fingerprints for 30 seconds.
Authentication rejects exact PCM repeats from any recent recording, including every member of
an enrollment batch. A full history rejects new recordings until entries expire. This does
not detect replay through a loudspeaker or prove liveness.

The store keeps up to five templates per phrase under a tag. All phrases for that tag must fit
within 262,144 serialized characters. An oversized write fails before replacing the old profile.
Both direct writes and the prompt reject labels longer than 256 UTF-16 code units after trimming.
If any template has a phrase, only an exact label match is eligible. A profile made entirely
of legacy unlabeled templates remains usable without a phrase.

GMM training accepts at most 128 features per frame. A stored GMM needs matching probe frames.
An unreadable model makes its tag unavailable for matching until re-enrollment. Embedding-only
profiles remain supported.

Custom engines must also implement `VoiceTemplateIdentityProvider` with a stable, nonblank
algorithm/model/preprocessing identity. Change that identity when the embedding space changes.
Older profiles without the current consensus-versioned identity require re-enrollment; they are
not automatically deleted. This is a runtime migration requirement, not an optional security check.

For direct store writes, use `VoiceTemplateStore(engine)` with the same prepared engine that
produced the embeddings. Run model preparation and storage/training work off the UI thread.
`save`/`saveAll` then write the identity used by the manager's authentication path.
The no-argument store remains available for reading/removal and internal manager use, but its
public `save`/`saveAll` calls throw `IllegalStateException` before accessing preferences. They can
no longer silently create an unusable profile or strip an existing profile's identity.

Removal through any manager or store revokes pending operations across this provider's
process-local namespace, including queued results and in-flight public enrollment writes.
This conservatively cancels all pending operations in that namespace even for a single-tag
removal; another provider's namespace is unaffected. A revoked `save`/`saveAll` throws
`CancellationException`. Operations admitted after removal can proceed normally.
Terminal results that already claimed completion before removal are not retroactively revoked.
This is not a cross-process synchronization guarantee.
