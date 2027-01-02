# Credential typing on Android

This experimental API reports typing rhythm for an application that already verifies a PIN
or password. It never opens a prompt, checks a credential, selects a biometric provider or
grants access. The application decides what to do with each result. Keep mandatory factors,
retry limits and recovery in the host. Four taps give only three timing gaps.

Collect only with explicit consent. Installing the module does not start monitoring.
This feature needs no accelerometer or gyroscope.

## Capture one attempt

Use `dev.skomlach.biometric.behavior.credential` from `biometric-custom-behavior`.
Keep one main-thread guard per unlock operation, including all retries and routes.
Use opaque local IDs of 1 to 80 ASCII letters, digits, underscores, dots or hyphens.
Never pass a secret, its hash, a username or an email. Rotate the revision when either
credential changes. Check the same owner, revision, consent and operation in `isCurrent`.
The examples use host functions for these checks.

```kotlin
val guard = CredentialGuard(ownerId, credentialRevision) {
    stillAuthorizedToCollect() && sameUnlockOperation()
}

// Ordered, initially empty, single-character fields. Accepts 4, 5 or 6.
val input = guard.bindPin(*pinFields.toTypedArray())
```

For a single password editor, use `guard.bindPassword(passwordField)`. The lower-level
`begin(channel)` and `bind(...)` API remains available. One session owns the entire attempt. It adds watchers,
preserves existing listeners and leaves focus, masking, validation, IME and accessibility to
the host. Duplicate fields and conflicting subscriptions are rejected. Detaching any cell,
closing the session or starting a replacement closes the attempt. Keep the session
until assessment and any trusted enrollment finish. Close on disposal, owner change,
backgrounding or interruption. A cell focus change within a group is fine. If the host
auto-submits, wait until the last text change has reached every watcher before calling
`finish()`. Discard pending attempts after process death.

Choose **one** source for each attempt. Other options use the same session protocol.

- **Custom keypad** — use `CredentialChannel.pin(size)`. Call `acceptedPress()` once
  after the model accepts a digit, including the last one before submission. Ignore disabled
  clicks. No digit, button, key identifier or coordinates go to the library. Keep the session
  when rebinding the same keypad. Call `acceptedDelete()` for corrections and `reset()`
  only after a complete manual clear. A bound form needs a new attempt after clearing.
- **Existing password watcher** — forward only `onEdit(start, before, count)` from
  `onTextChanged` using `EDITOR`. The supported sample is 8 to 128 single-unit appends.
- **Physical keyboard** — use `HARDWARE` and `physicalPress(downMs, upMs)` for accepted,
  paired events in press order from the same keyboard in Android uptime milliseconds.
  The host pairs and validates events and excludes repeats and ambiguous sources.

PIN lengths, keypad versus grouped fields, editor and hardware all have separate profiles.
Text change counts alone cannot establish input origin. On paste, autofill, IME composition,
programmatic restoration, keyboard switches or uncertain provenance call
`excludeFromMatching()` before submission. Never block accessible input to collect a sample.
Stop collecting when the entry screen is no longer active.

## Inspect a profile without starting capture

Call `guard.getProfileStatus(CredentialChannel.pin(4))` for a four-digit keypad,
`guard.getPinFieldsProfileStatus(4)` for four separate fields or
`guard.getProfileStatus(CredentialChannel.EDITOR)` for a password field. These suspending
calls neither add watchers nor start or replace attempts. Check `state` before displaying
`trustedVisits` or `remainingVisits`. Only `READY` can be matched. `EMPTY` and `LEARNING`
need enrollment, `UNSTABLE` requires an authorized reset and `UNAVAILABLE` has no reliable
count. Never initialize a new profile in response to a read failure.

## Read the result

Call `finish()` once from a main-thread lifecycle coroutine. It freezes the attempt and
returns a `CredentialAssessment`. Profile I/O runs off the main thread.

```kotlin
val assessment = try {
    input.finish()
} finally {
    input.close()
}
if (assessment.isStale) return
```

Discard stale results even when their status is `UNAVAILABLE`. A current attempt may also
be unavailable if its profile cannot be read. Use `assessment.verdict` for the three outcomes
or `assessment.status` for detail. Kotlin clients can import `BehaviorVerdict` from the
credential package. The alias preserves the original JVM type.

| Verdict | Status | Evidence |
| --- | --- | --- |
| `RECOGNIZED` | `FAMILIAR` | The rhythm resembles the enrolled profile. |
| `REJECTED` | `UNUSUAL` | The rhythm differs from a stable profile. |
| `INSUFFICIENT_DATA` | `LEARNING`, `UNSTABLE`, `INVALID_INPUT`, `UNAVAILABLE` | A reliable comparison was impossible. |

The host can route an unusual result to its existing biometric flow. It independently
handles insufficient evidence, including first use, edits and unreadable storage.
Each attempt has its own result. The host must check that the account, credential,
entry and operation are still current before acting on it. Close the guard when done.

## Optional trusted enrollment

During an explicit enrollment visit, keep the attempt open until the application independently
verifies the owner. Use this block **instead of** the read-only example above. The host supplies
the owner verification and enrollment authorization checks.

```kotlin
try {
    val assessment = input.finish()
    if (!assessment.isStale && assessment.status == CredentialStatus.LEARNING &&
        ownerVerifiedForThisVisit() && enrollmentStillAuthorized()) {
        val saved = input.confirmTrusted()
        // Only a true result advances enrollment for this attempt.
    }
} finally {
    input.close()
}
```

- Calling `finish()` never saves an enrollment sample. `confirmTrusted()` is the host's
  explicit attestation of an authorized, successful visit. Discard failed or cancelled entries.
  Close the guard immediately on consent, owner or revision change. Closing the guard or
  subscription, or starting a replacement, revokes queued saves up to the store's atomic
  write claim. A claimed write may finish. Use `forget()` to erase it as well.
  Handle a rejected or failed write independently of the host's authentication.
- Each attempt contributes at most once. The host enforces separate visits. Six usable visits
  freeze a profile, including an unstable one. Start a fresh authorized enrollment to replace it.
- Revoke consent and retire active sessions before calling suspending `guard.forget()` on the
  old owner and revision. This erases all channels for that scope. Handle storage failure and
  retry deletion. Use one process for capture and profile maintenance.

Only protected local timing statistics and visit counts persist under `behavior.credential.v1`.
Timing statistics are sensitive, especially for short PINs and early enrollment. Exclude the
profile from [backups and device transfer](../docs/security/behavior-production-security.md#consumer-backup-contract),
telemetry, logs, saved state and cross-platform bridges. Verify protected
storage availability before unlock on target devices. The SDK does not persist entered text,
raw event lists or an exact password length.

## Example and evaluation

Open **PIN and password demo** in the XML sample. Use only its public examples. Its practice
enrollment simulates a trusted visit and never opens a real account. Saving starts disabled.
The demo permits read-only status checks and manual profile removal. It displays the
assessment without opening another prompt. Credential typing is separate from the general
biometric prompt. A plain `BIOMETRIC_ANY` request skips Behavior. Request
`BIOMETRIC_BEHAVIOR` explicitly or supply a Behavior capture view, mode or supported
Behavior configuration to opt in.

[CredentialStudy.kt](benchmark/CredentialStudy.kt) exercises the shipped feature extractor and
scorer. [credential_study.py](benchmark/credential_study.py) replays pinned public research
archives. The optional [Touch Dynamics DG100](https://sites.google.com/site/touchstrokedynamics/)
archive contains actual short PIN entries. Obtain it from the authors for research use only.
Other corpora use fixed-text timing proxies. The report counts owners whose
rhythm was not recognized (including insufficient data) and other writers whose rhythm was
recognized. Application authentication outcomes depend on host policy.
