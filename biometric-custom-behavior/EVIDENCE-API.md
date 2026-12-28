# Optional Behavior evidence

Use Behavior only with a separate, accessible primary authentication route.
A recognized result cannot authorize a transaction, unlock an account, extend a session
or override a model veto. Keep the existing prompt and enrollment APIs for those flows.
This experimental API adds no gesture, background monitoring or sensor permission.

## Kotlin

Use [the enrollment examples](benchmark/VERDICTS.md) to obtain a challenge.
Read **once** on a worker thread with the same channel and authenticated owner.

```kotlin
val reading = challenge.evidence(sample, BehaviorChannel.FINGER)
when (reading?.verdict) {
    BehaviorVerdict.RECOGNIZED -> showConsistent()
    BehaviorVerdict.INSUFFICIENT_DATA -> offerOptionalRetry()
    BehaviorVerdict.REJECTED -> offerPrimaryAuthentication()
    null -> discardSession()
}
```

The handlers in these examples belong to the app. Deliver UI changes on the main thread
after rechecking the session. If using the existing `observe` API, keep that call alone.
Calling both methods would submit the same probe twice.

For continuous input, create a fresh `BehaviorRiskSession` per owner, stream and
foreground session. Feed it each signal in order, including startup and failure.
Choose one of the two callbacks for a given session.

```kotlin
val typingEvidence = typingRiskSession.evidence(typingSignal, typingSession.personalRisk)
val writingEvidence = writingRiskSession.evidence(handwritingSignal)
```

Read personal risk only inside the corresponding typing callback. Unmeasured fields
stay absent. A first mismatch asks for more evidence. The second consecutive mismatch
ends the session with rejection. Discard a session on unavailability or interruption.
Close the monitor, risk session and challenge when their owner or context changes.

## Compose

The independent `biometric-compose` module scopes a native monitor to a resumed
`ComponentActivity`. The app supplies a factory and an opaque key.

```kotlin
BehaviorSessionEffect(sessionKey = activeSessionKey) {
    startConsentedMonitorIfReady()
}
```

Return an `AutoCloseable` that stops capture, closes the session and clears any pending
reading. Return null if primary authentication, consent, foreground ownership, device or
field focus cannot be verified. Recheck on every start. Use a new key when the owner,
field, device or consent changes, and null when disabled. Stop collection immediately
when consent or focus is lost. Pause and disposal close an active monitor automatically.

## Flutter and React Native on Android

The Android host opts in by implementing `dev.skomlach.biometric.bridge.BehaviorEvidenceHost`
on its `ComponentActivity` and including the Behavior provider in the app.
The bridge, Compose and typed bindings require no mandatory Behavior dependency.
Neither client can submit a score or start collection through the read methods.

```kotlin
override fun takeBehaviorEvidence(continuous: Boolean): Map<String, String>? =
    takeFreshReadingForCurrentSession(continuous)?.toPayload()
```

Implement the app-specific handoff on the main thread. Atomically remove one ready result
from the requested stream. Verify freshness, consent, the authenticated owner, field,
device and foreground session again before returning it. Return null if any check fails.
Drop pending results on pause, cancellation, logout and owner changes. Never run inference
in this callback. Keep raw input, templates, scores, text and account IDs out of the bridge,
logs and persistent state.

```dart
final reading = await biometrics.takeChallengeEvidence();
if (reading?.verdict == BehaviorVerdict.insufficientData) {
  offerOptionalRetry();
}
```

```ts
import {biometrics, BehaviorVerdict} from 'react-native-advanced-biometric-prompt';

const reading = await biometrics.takeContinuousEvidence();
if (reading?.verdict === BehaviorVerdict.rejected) {
  offerPrimaryAuthentication();
}
```

Both typed facades expose both methods. A missing native host implementation or unavailable
reading yields null. A malformed reply raises an error. Handle errors as unavailable and
keep primary authentication accessible. Discard late results after a session change.

The required `verdict` has three values. Optional `risk`, `imitationRisk` and `suitability`
are separate observations. A challenge reading carries `quality = NONE` after successful
input validation. A continuous reading carries only the verdict and optional typing risk.
Never interpret a missing value as low risk.
