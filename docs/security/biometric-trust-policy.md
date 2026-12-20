# Authentication trust policy

`BiometricPromptCompat.Builder.setBiometricTrustPolicy(...)` controls which selected providers may authorize an authentication operation. Physical availability remains separate. Enrollment and its rollback rules are unchanged.

```kotlin
builder.setBiometricTrustPolicy(BiometricTrustPolicy())
```

The default minimum is `TRUSTED_CAPTURE`, and `allowBehaviorOnlySuccess` is false.

| Minimum | Eligible authentication providers |
| --- | --- |
| `COMPATIBILITY` | Hardware routes and software with a valid matching profile; intrinsic provider capture/crypto checks still apply. |
| `TRUSTED_CAPTURE` | Hardware routes, or software that requires trusted capture, rejects compatibility capture, reports trusted capture, and declares PASSIVE_MATCH, ACTIVE_CHALLENGE or VENDOR_BACKED. |
| `SYSTEM_BIOMETRIC` | System/OEM hardware routes; software providers are excluded even when their metadata says VENDOR_BACKED. |

These are library capability requirements, not Android biometric certification classes, measured FAR/PAD values or a ranking by enum ordinal. `SYSTEM_BIOMETRIC` does not by itself mean Class 3. Cryptographic binding remains controlled by the existing cryptography-purpose/CryptoObject contract; a software match cannot substitute for required hardware-bound crypto.

## Voice capture

For an enrolled voice, use `BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_VOICE)`
with microphone permission and the normal interactive prompt. VoiceAuth and Sherpa ONNX can
authorize this request at the default floor. The selected prompt hands its fresh recording to
the matching provider once. Canceling the prompt or replacing the provider invalidates the recording.

The matcher remains `PASSIVE_MATCH`. Capture by the prompt establishes the source of the PCM.
It provides no speaker liveness guarantee, hardware key binding or `SYSTEM_BIOMETRIC` assurance.
Silent requests cannot use this microphone route. Caller-supplied PCM for authentication requires
an explicit `BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY)`. Precomputed embeddings
are rejected even at that level.

## Behavior is supplemental only

The current behavior provider accepts compatibility input and cannot meet the default authentication floor. It may still collect an advisory signal. Neither its match nor mismatch/timeout/unavailability authorizes or vetoes the primary operation.

```kotlin
val callback = object : BiometricPromptCompat.AuthenticationCallback() {
    override fun onSupplementalResult(result: SupplementalBiometricResult) {
        // MATCHED / NOT_MATCHED / UNAVAILABLE; advisory only, without raw input or score.
    }

    override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
        // Only eligible authentication factors, never default supplemental behavior.
    }
}
```

The existing behavior-first UI presentation is retained. After supplemental behavior, ANY succeeds on any eligible primary route; ALL requires all initially admitted primary factors. An empty eligible set fails with `INSUFFICIENT_TRUST` before capture; an ALL requirement cannot disappear because a provider subsequently becomes unavailable or falls below the floor. Explicit Cancel terminates the operation. A provider-local supplemental timeout is advisory and continues to primary authentication.

ANY/ALL operate on selected routes for the requested modalities, not on every SDK registered in the process. Priority selects among admissible candidates; priority never establishes trust. Software metadata is declared by the provider and is not independent attestation.

For `ALL` authentication, `AUTO` prefers an eligible sensor-specific hardware adapter when one is
available. If a required factor can only use the platform prompt, authentication fails with
`UNSUPPORTED_AUTHENTICATION_TYPE` because the platform result carries no sensor identity.

The legacy `allowBehaviorOnlySuccess` property is retained for ABI compatibility.
Behavior cannot authorize at any trust floor, including COMPATIBILITY.
Supply a stable account ID as described in the [Behavior integration guide](../../biometric-custom-behavior/README.md).

## Lifetime and enforcement

- Policy freezes at operation start; setters during an active operation configure the next one.
- Software candidates below the floor are excluded before priority and preparation fallback selection.
- The actual software manager is checked before invoking its SDK and again before delivering success.
- Canonical policy, enrollment and supplemental-role fields overwrite caller and prepared-provider extras. A private request snapshot of trust fields survives retries and cannot be modified through the extras passed to the SDK.
- The role comes from the immutable admitted-factor set; a formerly admitted behavior factor cannot downgrade its capture and relabel itself supplemental to bypass the floor.
- The existing low-level `LegacyBiometric` entry point without a Builder operation context rejects Behavior and keeps its previous contract for other providers. This Builder policy is not a global process-wide policy.

No existing `AuthenticationResult` constructor/copy fields were changed. The supplemental callback is optional. Applications that used behavior-only authentication must provide a primary route.
