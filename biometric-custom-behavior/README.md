# Biometric Custom Behavior

Experimental software biometric provider for `BiometricType.BIOMETRIC_BEHAVIOR`.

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
or unrealistically fast. Signature samples fail closed for repeated duplicate
points and very simple straight-line shapes. Signature points support an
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

Prefer `startAsync` to check accessibility services off the main thread. Wait for
`onInputReady` before typing or signing each sample, including after restart.
Use `onReady` for the final result and `onError` for errors. In this mode
`submit()` can return false while validation is pending. The synchronous
`start()` and `start(keyboardContainer)` retain their immediate submit contract.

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

The current implementation intentionally avoids bundling TensorFlow Lite or
Python/SciPy. Public Android references for keystroke and online-signature
authentication commonly require trained user/model data or heavy runtime stacks;
this module keeps the default provider deterministic and dependency-light. A
future optional ML backend can be added once a model format and calibration
dataset are available.

`BehaviorAuthMode.PASSIVE` does not show behavior UI and does not delay prompt
startup. Use it when the app already collected a behavior sample and passed it
through `setExtras(...)`, or when the provider should fail fast because no
sample is available.

See [QA.md](QA.md) for the sample-app setup, manual scenarios, and evidence limits.
