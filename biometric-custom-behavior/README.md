# Biometric Custom Behavior

Experimental software biometric provider for `BiometricType.BIOMETRIC_BEHAVIOR`.
Use only as an optional signal alongside primary authentication. The
[reproducible evaluation](benchmark/README.md) found high rejection rates for
genuine users and false matches on short phrases. Always offer an accessible
primary route that works without performing either gesture.

An unconfigured `BIOMETRIC_ANY` request skips Behavior, even if a profile is
enrolled. If you relied on automatic selection, request
`BiometricType.BIOMETRIC_BEHAVIOR` directly or explicitly set the Behavior
mode on the builder. A supplied Behavior input view or Behavior account,
mode or session extras also select the provider for eligible requests.

See [optional evidence for Kotlin, Compose, Flutter and React Native](EVIDENCE-API.md)
and [paired regression replay and the motion experiment](benchmark/REGRESSION.md).

For opt-in three-way decisions, a 25–40 character public challenge,
trusted signature batches and continuous risk signals, see the
[decision API, examples and paired results](benchmark/VERDICTS.md).
An uncertain verdict supplies no positive evidence. Experimental recovery
scores never bypass the existing matcher or a bound model.

The [imitation and keyboard risk study](benchmark/RISK.md) describes
`BehaviorChallenge.imitationRisk` and `ContinuousTypingSession.personalRisk`.
Both are optional observations. A low value cannot turn a failed check
into recognition. Do not lock out a user on a risk signal alone.

The [stylus and trusted keyboard study](benchmark/EVIDENCE.md) covers the
opt-in `StylusSignatureProfile` and `TrustedTypingProfile`. Both live only
in memory. Additional evidence never changes a prompt result. Keep finger
and pen captures separate and always offer a primary route.

For repeated finger marks, see the [finger writing API and paired study](benchmark/FINGER.md).
`BehaviorChallenge.enrollFingerWriting` uses the existing signature verifier
and can accept two additional trusted visits via `addTrustedFingerSession`.
The optional `fingerRisk` needs measured pressure and contact size plus
independent agreement across visits. Keep using the ordinary verdict.
The observed rejection rate remains too high for access decisions.

The [finger sequence study](benchmark/FINGER-SEQUENCE.md) adds optional
two-capture confirmation, personal contact weights and a separate
continuous finger style comparison for different prompts. The new
diagnostics do not authorize access. Keep the primary route accessible
without a second gesture.

The [enrollment study](benchmark/FINGER-SUITABILITY.md) exposes
`fingerSuitability` on explicit finger-writing and finger-style profiles.
It describes how consistently the owner repeated the enrollment samples.
It cannot establish identity or predict resistance to imitation. Keep it
advisory and offer primary authentication in every state.

[Finger distinctiveness](benchmark/FINGER-DISTINCTIVENESS.md) compares
an enrollment with an independent group of other writers supplied by the
host. Use `FingerDistinctiveness.assessMark` for repeated marks or
`assessStyle` for continuous finger writing. The library stores no group
and makes no access decision from the result.

The [compact population study](benchmark/FINGER-POPULATION.md) uses a
40-byte summary of seven handwriting features. `FingerPopulationProfile`
assesses how typical a trusted enrollment is for one task and surface.
It requires no other writers' traces on the device. Rarity alone cannot
establish distinctiveness or authorize a match.

In the [paired keyboard studies](benchmark/PRACTICE.md#paired-keyboard-studies),
weighting reliable positions improved one CMU profile. Extended enrollment
still rejected 88.26% of genuine probes. On the separate KeyRecs corpus
the change had no measured benefit and 97.61% of genuine probes were rejected.
Random matches did not increase for any evaluated profile. Model-bound profiles
retain the earlier calibration. Multi-session enrollment for fixed phrases
remains an offline study.

Supported modes:

- `TYPING`: compares phrase typing dwell and digraph timings.
- `SIGNATURE`: compares touch/stylus stroke path with DTW and shape features.
- `COMBINED`: requires both typing and signature data and fuses both scores.

The module is registered through `ServiceLoader` and uses the existing
`SoftwareBiometricModule` route. It does not provide Android Keystore-backed
crypto authentication.

For production integration, keep behavior supplemental and follow the
[security contract](../docs/security/behavior-production-security.md) covering
instrumentation, input provenance, backups, identity boundaries and release evidence.

## Opt-in handwriting

`HandwritingMode` compares stroke dynamics locally without ML or OCR. Both
modes are experimental **risk signals** for an already authenticated owner.
They cannot satisfy a prompt or authorize an operation. See the
[paired study and limitations](benchmark/HANDWRITING.md).

```kotlin
// One independently authenticated owner, one surface and one physical tool.
val mode = HandwritingMode.CONTINUOUS_HANDWRITING
val tool = HandwritingTool.STYLUS
val session = mode.enroll(trustedWords, tool) ?: return usePrimaryRoute()
session.use {
    for (word in completedWords) {
        when (it.observe(word, tool)) {
            HandwritingSignal.COLLECTING -> continue
            HandwritingSignal.CONSISTENT -> continue
            HandwritingSignal.RECHECK, HandwritingSignal.UNAVAILABLE -> return usePrimaryRoute()
        }
    }
}
```

- `HANDWRITING` needs three independent examples of the same short word.
  Supply that same prompt on every comparison. Its shape and motion are
  compared against the three in-memory traces. The host controls the prompt.
- `CONTINUOUS_HANDWRITING` needs 36 different words for enrollment.
  A decision takes 12 new words, or 24 if a borderline match needs
  confirmation. Until then, `COLLECTING` supplies no assurance. It retains
  aggregate features and bounded replay fingerprints, without retaining
  the text or pen paths. Neither mode learns from untrusted observations.

For optional **fixed-word stylus** enrollment, start with three trusted
examples of the same prompt and handle the result off the UI thread.

```kotlin
val mode = HandwritingMode.HANDWRITING
when (val result = mode.enrollAdaptive(trustedWords, HandwritingTool.STYLUS)) {
    is FixedWordEnrollment.Ready -> result.profile.use { monitorWords(it) }
    FixedWordEnrollment.NeedsSample -> offerOneMoreWordOrPrimaryRoute()
    FixedWordEnrollment.Rejected -> usePrimaryRoute()
}
```

Only on `NeedsSample`, offer one more capture or an accessible alternative.
Submit the original three plus the fresh fourth word in one call to
`enrollAdaptive`. The host keeps the same prompt, tool, surface, consent and
authenticated owner throughout. The request retains no partial profile.
Discard host buffers on cancellation or interruption. A valid original
triple keeps its usual decisions and can also match by stroke timing.
A recovered triple needs two supporting timed references for every match.
Recovery is experimental. Only 2 of 23 recovered profiles matched their
later genuine sample in the local evaluation. Keep the original enrollment
as the default.
See [fixed-word results and limitations](benchmark/HANDWRITING-PARITY.md#adaptive-fixed-words).

For a **single-use, experimental stylus challenge**, use `FixedWordChallenge`.
The first prompt is required. A distinct second prompt can confirm a borderline
attempt once. Supply three trusted captures per prompt in one session, or a
total of three or four across two sessions with one or two per session.
Independently authenticate the same owner for both sessions and use the same
physical surface. Use opaque, stable prompt IDs and distinct session IDs from
the host. The host verifies chronology, provenance and consent. The matcher
cannot establish these from IDs. No verification attempt updates a profile.

```kotlin
val first = FixedWordChallenge.TrustedSession(
    ownerId, surfaceId, firstSessionId, HandwritingTool.STYLUS,
    FixedWordChallenge.Word(1L, firstDayWords),       // two captures of prompt 1
    FixedWordChallenge.Word(2L, firstDayConfirmations) // two of prompt 2
)
val later = FixedWordChallenge.TrustedSession(
    ownerId, surfaceId, secondSessionId, HandwritingTool.STYLUS,
    FixedWordChallenge.Word(1L, secondDayWords),       // one or two of prompt 1
    FixedWordChallenge.Word(2L, secondDayConfirmations)
)
val challenge = FixedWordChallenge.enroll(first, later) ?: return usePrimaryRoute()
challenge.use {
    val initial = it.observe(1L, probe, actualTool)
    val signal = if (initial == HandwritingSignal.COLLECTING) {
        val fresh = requestOtherWordOrCancel() ?: return usePrimaryRoute()
        it.observe(2L, fresh.points, fresh.tool)
    } else initial
    if (signal != HandwritingSignal.CONSISTENT) return usePrimaryRoute()
}
```

Use only independently trusted enrollment data already available to the host.
This API adds no storage. Do not save raw traces for this example. If a later
session is unavailable, use a single three-sample session. Keep the accessible
primary route available throughout and announce the optional second prompt.
Close the challenge immediately on cancellation, focus loss, owner, session or
device change. Even a consistent result is advisory. See the
[paired word experiments](benchmark/WORD-CHALLENGE.md) for limitations.

For an optional **three-to-five-word challenge**, enroll a fixed ordered
list of distinct prompts. Use the same IDs in the same order if supplying
a second trusted session. The single-use challenge exposes its next prompt
ID until it reaches a terminal result. The example assumes three trusted
captures of each prompt in one session.

```kotlin
val trusted = FixedWordChallenge.SequenceSession(
    ownerId, surfaceId, sessionId, HandwritingTool.STYLUS,
    listOf(
        FixedWordChallenge.Word(1L, firstExamples),
        FixedWordChallenge.Word(2L, secondExamples),
        FixedWordChallenge.Word(3L, thirdExamples)
    )
)
val sequence = FixedWordChallenge.enrollSequence(trusted) ?: return usePrimaryRoute()
sequence.use {
    while (true) {
        val id = it.nextPromptId ?: return usePrimaryRoute()
        val fresh = requestWordOrCancel(id) ?: return usePrimaryRoute()
        when (it.observe(id, fresh.points, fresh.tool)) {
            HandwritingSignal.COLLECTING -> continue
            HandwritingSignal.CONSISTENT -> break
            HandwritingSignal.RECHECK, HandwritingSignal.UNAVAILABLE -> return usePrimaryRoute()
        }
    }
}
```

Announce each requested word without requiring memorization, preserve focus
and offer an accessible alternative at every step. Stop immediately if the
host session changes. Never retry a failed word within the same challenge.
These advisory signals cannot grant access. See the
[sequence study](benchmark/WORD-CHALLENGE.md#longer-sequences) for the
cost of enrolling and requesting additional words.

For an experimental continuous stylus session, replace `mode.enroll(trustedWords, tool)`
above with `mode.enrollWithPenTurns(trustedWords, tool)`. It uses the same
36 words and can also confirm matching pen directions over two consecutive
12-word windows. Finger input and fixed prompts are unsupported. The
method needs samples 20–30 ms on both sides of a turn. Even a regular
16–17 ms stream may lack such pairs. Preserve actual sample times and
never synthesize missing points. Keep the primary route available on
failure and on `RECHECK`. The original `enroll` behavior is unchanged.
See the [paired evaluation and deployment limits](benchmark/HANDWRITING-PARITY.md).

### Optional text-independent writer embedding

Use `enrollWithWriterEmbedding` only for local comparison on continuous
stylus input. The original linear model increased false matches on two profiles.
The API may request a second window for research, but any proposed recovery
still returns `RECHECK`. There is no fixed challenge or transcription. It needs
36 trusted words, followed by one or two windows of 12 different words.
The host segments words. Use the same calibrated device scale as the
model (five units/mm for the local study) and retain real timestamps.
Do not collect secrets or use the result as an authentication grant.
Keep an accessible primary method and a visible stop action available.
Announce progress without moving focus. Stop immediately on withdrawal
of consent or a change of owner, surface or session.

The optional `biometric-custom-behavior-litert` module uses the bundled
CPU runtime, including on devices without Google Play services. Package
only an independently validated model in the host's assets. Pin its
SHA-256 in trusted application code. No weights are distributed here.
Run a bounded, already captured attempt on a single background thread.

The [temporal writer study](benchmark/TEMPORAL-WRITER.md) uses
`BehaviorLiteRt.withTemporalWriterEmbedding` for a 288-input model.
For a custom encoder use `WriterEmbedding.temporal`. The original
`withWriterEmbedding` and `WriterEmbedding` constructor keep their
240-input format. Both encoders use the same enrollment method,
64-output contract and diagnostic-only recovery policy.

```kotlin
val signal = BehaviorLiteRt.withWriterEmbedding(context, "writer.tflite", pinnedSha256) { encoder ->
    val profile = HandwritingMode.CONTINUOUS_HANDWRITING
        .enrollWithWriterEmbedding(trustedWords, HandwritingTool.STYLUS, encoder)
        ?: return@withWriterEmbedding HandwritingSignal.UNAVAILABLE
    profile.use {
        var result = HandwritingSignal.COLLECTING
        for (word in attempt.take(24)) {
            result = it.observe(word.points, word.tool)
            if (result != HandwritingSignal.COLLECTING) break
        }
        // Read it.writerRecoverySuggested here only for paired study statistics.
        // Keep the returned signal unchanged even if the writer model agrees.
        result
    }
}
```

The diagnostic resets at the next word or on close. Release the host
buffers after use. Never let the profile or encoder
escape the block. A load failure, incomplete input, cancellation,
`RECHECK` or `UNAVAILABLE` supplies no positive evidence. Treat
`CONSISTENT` as advisory and recheck session ownership before using it.
The signature model registry and existing `enroll` and `enrollWithPenTurns`
paths do not require this module. See the
[writer benchmark](benchmark/WRITER-EMBEDDING.md) for limitations.

Use explicit consent and a non-secret writing surface. Supply completed
words as lists of `BehaviorPoint` with the same coordinate units, monotonic
milliseconds and increasing stroke IDs on pen lifts. Pass the actual tool
on each call. Dispatch trusted events in order on a worker thread. The host
owns device and event integrity, primary authentication, retries and a
fully accessible alternative. Never accept traces from caller extras.
Do not log, persist or back up traces. Close and discard the session and
host buffers on interruption, focus loss, device or account change, opt-out
or logout. A failed enrollment or incomplete window supplies no assurance.

## Opt-in continuous typing

Use `BehaviorMonitorMode.CONTINUOUS_TYPING` only for a supplemental risk
signal during an already authenticated session. This separate API keeps
`BehaviorMode` and existing exhaustive callers unchanged. It never enrolls a
credential or produces an authentication success. Use an explicit opt-in,
a visible stop action and a primary route that works without typing.

Start on the main thread with a focused, attached, non-secret `EditText`.
Forward each key event exactly once from that field. For example, in an
app-owned editor with no competing key listener:

```kotlin
// Call after primary authentication and explicit consent, while the field has focus.
fun observeEditor(
    editor: EditText,
    showMonitoringStatus: (ContinuousTypingSignal) -> Unit
): AutoCloseable {
    val session = BehaviorMonitorMode.CONTINUOUS_TYPING.start(editor, showMonitoringStatus)
    editor.setOnKeyListener { _, _, event ->
        session.observe(event)
        false // Leave normal event handling to the editor.
    }
    return AutoCloseable {
        editor.setOnKeyListener(null) // Only if this listener is still owned by the host.
        session.close()
    }
}
```

Keep the returned handle and close it on the main thread at opt-out, on
account/session change and at view teardown. Display status without moving
keyboard focus or disrupting normal editing.
If the app already has a listener, forward from it and keep its original
return value. The monitor never calls `getText()`, requests characters,
writes editor contents, replaces listeners, disables the IME or captures
other apps. The host still owns the actual text, editor state saving and
autofill. Never attach this to passwords, codes, private messages or other
sensitive inputs. Use a dedicated field if state saving must be disabled.

* `READY` starts observation. Only physical keyboard events with verified
  press/release pairing count. No IME commit or clipboard data contributes.
* `BASELINE_READY` follows twelve 50-key windows. Keep the same authenticated
  writer throughout this initial period. No verification updates this baseline.
* Each subsequent group of six windows yields `CONSISTENT` or `RECHECK`.
  Neither value establishes identity. Avoid automatic lockouts on a mismatch.
* `UNAVAILABLE` ends observation on invalid input, expiry, loss of focus,
  detachment or failed readiness checks. Only start a new session when the
  user still consents and the host has independently verified the account.
  Explicit `close()` releases the field silently.

Each window must finish within 30 seconds. The session retains temporary
numeric timestamps for paired events, physical key identifiers only while
the corresponding keys are down, aggregate timing statistics and bounded
replay fingerprints. Closing discards them. It writes no text, keystrokes
or timing profiles to storage, logs, extras or network. Timing data itself
is sensitive. The host must close the session before changing its owner.

[Offline evaluation and limitations](benchmark/CONTINUOUS.md) show a high
false rejection rate even with 300 keys per decision. The first result
requires 900 qualifying presses in all. In a separate check of uninterrupted
prefixes, only 15 of 50 held-out writers had 18 usable blocks from the
start of session two. Three of those 15 matched. This check includes
missing or invalid timing windows as failures to acquire a signal. Android
focus, device and lifecycle checks could further reduce coverage. Keep
this experimental.

### Trusted visits for continuous typing

For a consenting owner, keep one `TrustedTypingProfile(ownerToken)` and its
original opaque token together as shown in the [example](benchmark/EVIDENCE.md#trusted-keyboard-visits).
After independent primary authentication, collect 600 qualifying presses
per visit on the same keyboard. Save two or three visits. The first call
to `useTrustedProfile` on a fresh standard monitor freezes enrollment.
Subsequent checks need 300 qualifying presses. The first visit determines
the ordinary signal. Later visits inform only `personalRisk`. Close the
profile separately on opt-out or a change of account, session or hardware.

### Sequential evidence experiment

For opt-in comparisons only, replace the session creation line above with

```kotlin
val session = BehaviorMonitorMode.CONTINUOUS_TYPING.startSequential(editor, showMonitoringStatus)
```

The same editor, consent, event forwarding and cleanup rules apply.
This variant freezes the reference at 300 qualifying presses. The next
300 presses form a probe. A mismatch may yield one early `RECHECK`.
The remaining presses in that probe cannot reverse it or start a new
attempt. The first `CONSISTENT` requires at least 600 presses in total.
No text or timing profile is persisted.

[Independent testing](benchmark/SEQUENTIAL.md) found more false rejections
with the shorter reference. Keep `start()` as the default. Never lock a
user out or force repeated prompts based on either signal.

## Integration and migration

Choose an opaque, stable ID from the authenticated host session. Use the same value
when enrolling and verifying. IDs contain 1–80 ASCII letters, digits, dots, underscores
or hyphens and are case-sensitive. Never use a password, OTP, email or display name.
Cancel and close the current operation before switching accounts.

```kotlin
builder.setExtras((builder.getExtras() ?: Bundle()).apply {
    putString(BehaviorAccount.EXTRA_ID, opaqueAccountId)
})
```

Collect three distinct, consistent samples of the same non-secret phrase and/or
signature in one enrollment. The built-in prompt shows progress. With
`BehaviorCaptureBinding`, clear the host field between samples and read
`collectedSamples` after each submit. Only the last step calls onReady.
Restart, cancellation, a tool change or a new enrollment mode discards progress.
The provider saves one complete record under the core's provisional tag.
Confirm the primary credential independently before enrolling or removing a profile.

For standalone typing enrollment, a custom binding can request more attempts
when physical keyboard timing is still changing. The built-in prompt and
default bindings keep their three-sample workflow. The stored format and
the number of references are unchanged. Three-reference hardware profiles
with ten keys and multi-stroke stylus profiles can now score differently,
including existing records. See [accuracy and limitations](benchmark/PRACTICE.md).

One profile is permitted per account, mode and capture source. Re-enrollment
requires explicit removal. On a worker, use `templateNamesForAccount(id)` and
`removeForAccount(id, tag)` for selected records, or `removeForAccount(id)` for
that account. Unscoped administrative removal is device-wide. Unowned v1/v2 records
remain exportable and removable. They require re-enrollment to be usable.
The old single-sample save method only writes unowned compatibility records.

Only a live, sealed capture can enroll or authenticate. Existing RAW and TEXT
profiles, including combined text profiles, remain available for administration
and removal. Re-enroll with measured keys. The legacy saveForAccount method
stores RAW samples and cannot create an authenticating profile.

## Device and input requirements

Use `BehaviorBiometricManager(context).isHardwareSupported(mode)` before
enrollment. On a worker, use `manager.isAvailable(opaqueAccountId, mode)` to
check for a published profile compatible with the connected inputs. Pass
`touchKeys = false` to both queries for a binding without the library keyboard.
The queries describe input capability and profile compatibility. Lockout and
capture security checks still apply during authentication.

After initialization, `BiometricManagerCompat.isBiometricAvailable` for
`BIOMETRIC_BEHAVIOR` describes the device across all accounts. The explicit
prompt restricts its choices to the current account. Separate typing and
signature profiles cannot enable Combined. A physical-keyboard profile
requires a physical keyboard even on a touchscreen.

- A direct touchscreen or pen display enables signatures and the library's
  touch keyboard. A mouse or touchpad alone cannot provide these measurements.
- A physical text keyboard also enables typing. A keyboard-only device offers
  Typing. Combined needs both typing and direct signature input.
- The library checks connected inputs again on restart and submission. Restart
  after connecting a new input device. With no suitable devices the provider
  is unavailable. Keep an independent primary authentication method accessible.
- Input must supply measured presses and releases. Dictation, IME text commits,
  paste, autofill and programmatic text changes cannot supply typing evidence.
  Android 11+ must verify physical key and touch boundary events. Android 7–10
  can check the device, source, flags and event sequence only.

Built-in and binding capture are session-bound and time-limited. Only an opaque
handle crosses Builder/provider extras; the registry holds a defensive sample
snapshot and the enrollment/auth role. It accepts one submission, rejects exact recent payload replay,
and invalidates the capture after obscured or cancelled input. Strict built-in
capture also applies the existing accessibility/screen protection policy to
the complete overlay. These controls improve capture integrity but are not a
neural human-presence detector and do not protect against a compromised or
rooted process.

The 30-second capture deadline uses elapsed realtime, including device sleep. Input
timestamps use uptime relative to the start of capture, so previous deep sleep and
long device uptime do not corrupt event validation or signature float precision.
Typing-only capture must be submitted within two seconds of its last event.
Combined capture uses the last validated typing or signature event, allowing the
user to finish a signature after typing while rejecting stale or future events.

Replay admission is shared across manager instances for 30 seconds and normalizes
timestamp origins. A bounded history rejects recent authentication duplicates even
when other samples intervene; a full history rejects new admissions until entries
expire. An enrollment sample cannot immediately be reused for authentication. Fingerprints remain in process memory and are not logged.

Exact-duplicate rejection is not liveness or fuzzy replay protection. Raw
compatibility input cannot establish freshness or origin. The store also limits
enrollment to 32 profiles and 2,097,152 serialized characters in total. See the
security contract for corruption/overflow recovery and legacy-data behavior.

Enrollment and authentication reject low-quality samples before matching:
typing phrases must be long enough and have useful timing variation, while
signature samples must contain enough points, path length, and visible shape
area. Typing samples also fail closed when the text appears paste/autofill-like
or unrealistically fast. Signature capture rejects zero duration, excessive
duplicate points and very simple straight-line shapes. A close multi-stroke
shape still needs plausible motion or corroborating contact and timing.
An older profile containing a zero-duration reference remains readable but
needs fresh enrollment to match. Signature points support an
optional `strokeId` field so separate pen strokes are not treated as one
continuous path. Legacy five-value points are still accepted and are treated as
a single stroke. Diagnostic logs include sanitized counts, durations, and
coarse geometry buckets; phrases and raw coordinates are not logged.

Alternatively, let the library collect samples from consumer-owned views:

```kotlin
BiometricPromptCompat.Builder(request, activity)
    .setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, opaqueAccountId) })
    .setBehaviorAuthMode(BehaviorAuthMode.EXPLICIT)
    .setBehaviorTypingView(passphraseEditText)
    .setBehaviorSignatureContainer(signatureContainer)
```

`BehaviorAuthMode.EXPLICIT` automatically mounts `BehaviorCaptureFragment` as
child content of the compat dialog. There is no activation button or second
overlay window. The parent retains the consumer title, status and Cancel.
When consumer-owned views are provided, temporary listeners reuse those views;
the library does not reparent them. Otherwise the fragment creates its own inputs.
The capture body scrolls while Restart and Enroll/Verify stay visible. Restart
clears captured data and creates a fresh 30-second session; use it after an
interruption or expiry. Closing and reopening also starts a new capture. The
controller restores the host card and caller-owned view protection on disposal.
Signatures can contain up to 2,048 points, including historical motion samples.
A longer signature invalidates the entire capture and requires a restart.
Signature ignores unused typing data; Typing ignores unused signature data in
matching, persisted templates, and replay identity.
The built-in typing fragment uses a compact touch keyboard so the module can
capture real key down/up timings instead of relying on soft-keyboard text change
events. Physical keyboards and touch keys use separate profiles. Each
attempt keeps one typing device. The monitored field must be empty before
typing, including after Restart. The user can clear a caller-owned field.

For an existing application screen with its own submit/restart buttons, collect
without opening a library window:

```kotlin
val builder = BiometricPromptCompat.Builder(request, activity)
    .setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, opaqueAccountId) })
    .setBehaviorTypingView(passphraseEditText)
    .setBehaviorSignatureContainer(signatureContainer)
val capture = BehaviorCaptureBinding(
    builder, BehaviorMode.COMBINED,
    onReady = { builder.build().authenticate(callback) },
    onError = { message -> showInputError(message) }
)
// Omit keyboardContainer for signature only or with a physical keyboard.
submitButton.isEnabled = false
capture.startAsync(keyboardContainer) { submitButton.isEnabled = true }
submitButton.setOnClickListener { capture.submit() }
restartButton.setOnClickListener { capture.restart() }
// Close after the auth result/cancellation, or when the caller screen is destroyed.
// Keep it open until the manager consumes its single-use session token.
```

Only one binding can own a builder at a time. It keeps the builder in
`PASSIVE` mode until you call `capture.close()`. A mode you set during capture
takes effect after closing. Closing restores the previous selection if you
did not change it. Detach caller views and remove Behavior extras before
reusing the builder for an unconfigured request.

Prefer `startAsync` to check accessibility services off the main thread. Wait for
`onInputReady` before typing or signing each sample, including after restart.
Use `onReady` for the final result and `onError` for errors. In this mode
`submit()` can return false while validation is pending. The synchronous
`start()` and `start(keyboardContainer)` retain their immediate submit contract.

To opt in before starting a typing enrollment, use the same binding and
provide a visible status with a polite accessibility live region. Keep the
field focused and announce the additional attempt separately from an input
error. A partial enrollment never calls `onReady`.

```kotlin
val enrollment = BehaviorCaptureBinding(
    builder, BehaviorMode.TYPING, enroll = true,
    onReady = { extras -> finishEnrollment(extras) },
    onError = { message -> showInputError(message) }
).enableExtendedAdaptiveEnrollment()
enrollment.startAsync {
    passphraseEditText.text.clear()
    val remaining = enrollment.additionalSamplesRequired
    if (remaining > 0) showPracticeRemaining(remaining)
    else showEnrollmentProgress(enrollment.collectedSamples, enrollment.needsAdditionalSample)
}
// Submit each attempt through enrollment.submit(). Close after the final result.
```

Only ten-key physical typing can request practice. Use
`enableAdaptiveEnrollment()` for the original limit of four valid attempts.
`enableExtendedAdaptiveEnrollment()` allows up to six for slow, unstable
input or a slow start followed by sustained faster typing with stable holds.
Install models before starting enrollment. A hardware model keeps
the four-attempt limit. If a model appears later, a changed extended
selection cannot be saved under that model. Restart enrollment in that case.

During practice `collectedSamples` stays at two and `needsAdditionalSample`
is true. Read `additionalSamplesRequired` in `onInputReady` or after a
synchronous submission. It counts pending practice captures including the
one about to be typed. Practice can end early if the latest pair cannot
support another attempt or the initial acceleration does not persist.
An invalid or repeated attempt does not advance it.
Keep restart and the primary authentication alternative available.
Only the three selected references are persisted. Unselected attempts
stay in memory during capture and are discarded on completion or reset.

Both integration paths suppress text suggestions, autocorrect, autocomplete and
Android Autofill while monitoring. `AutoCompleteTextView` adapters are detached
temporarily. The binding disables automatic soft keyboard display and restores the host's
input settings on close. Any input filters must preserve the measured characters.

Authentication runs behavior capture first. It is always supplemental and either outcome proceeds to eligible authentication providers. `Confirmation.ANY`
accepts any eligible provider; `Confirmation.ALL` requires all admitted primary
factors. Supplemental behavior neither authorizes nor vetoes their result.
The legacy `allowBehaviorOnlySuccess` switch is retained for ABI compatibility and has no effect.
Supplemental evidence is
available through the optional `AuthenticationCallback.onSupplementalResult`;
it is not part of the authenticated result set. Explicit cancellation cancels
the whole operation.
The first dialog is removed before starting the next backend. Enrollment keeps
its existing confirmation and rollback rules; Silent does not open capture UI.
The operation's existing permission/model preflight still runs before authentication.

See [the trust policy](../docs/security/biometric-trust-policy.md) for capability
levels, policy snapshots and provider fallback.

The provider uses deterministic matching by default. For signature and Combined
enrollment, an inconsistent drawing can restart the unfinished sample set.
Three consistent captures are still required. Verification never changes the profile.
The [offline comparison](benchmark/README.md#model-comparison) and the separate
[optional LiteRT pilot](benchmark/STUDY.md) share the Android scoring code.
The base AAR contains no training records, learned weights or ML runtime.
Existing v3 profiles use deterministic matching even after model installation.
Only profiles enrolled with an applicable model require its additional check.

`BehaviorAuthMode.PASSIVE` does not show behavior UI and does not delay prompt
startup. Use it when the app already collected a behavior sample and passed it
through `setExtras(...)`, or when the provider should fail fast because no
sample is available.

See [QA.md](QA.md) for the sample-app setup, manual scenarios, and evidence limits.
