# Kotlin and Compose integration

Use matching versions of `dev.skomlach:biometric-ktx` or `dev.skomlach:biometric-compose`.
Compose includes KTX and AndroidX Biometric Compose 1.4.0. For a local checkout
use `implementation(project(":biometric-compose"))`. Optional providers remain
separate dependencies. See the root README for their installation and enrollment.

## Compat providers

Build a fresh prompt in the click handler. The existing builder configures the
same OEM, voice, face, typing, signature and fingerprint routes as the View API.
Pass a ComponentActivity to the launcher. Interactive requests run in a
non-exported FragmentActivity supplied by the core library. It handles display
size, orientation and density changes, including moves between displays.
Your Activity needs no additional manifest attributes.
For embedded typing or signature views use a FragmentActivity owning those views.

```kotlin
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.biometric.compat.compose.rememberAuthenticationLauncher

@Composable
fun SignIn(host: ComponentActivity, onVerified: () -> Unit, showStatus: (String) -> Unit) {
    val launcher = rememberAuthenticationLauncher(
        onAttemptFailed = { showStatus("Try again") }
    ) { result ->
        when (result) {
            is CompatAuthenticationResult.Success -> onVerified()
            is CompatAuthenticationResult.CustomFallbackSelected -> showStatus("Alternative selected")
            is CompatAuthenticationResult.Canceled -> showStatus("Canceled")
            is CompatAuthenticationResult.Error -> showStatus("Authentication failed")
        }
    }
    Button(onClick = {
        launcher.launch(host) {
            setTitle("Sign in")
            setConfirmationRequired(true)
        }
    }) { Text("Sign in") }
}
```

For the defaults, call `launcher.launch(host)` in the click handler. Android
selects the API automatically and allows any biometric type with combined
providers. Device credentials are opt-in. To require a specific route, pass
only the selectors you need. This example requires the optional face provider.

```kotlin
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.biometricRequest

// In the click handler
launcher.launch(host, biometricRequest(
    type = BiometricType.BIOMETRIC_FACE,
    provider = BiometricProviderType.SOFTWARE
))
```

Omit `provider` to allow either hardware or software. The same KTX factory
returns a `BiometricAuthRequestData` for `registerForAuthenticationResult`.

Use `launch(prompt, setup = true)` for enrollment. A busy or disposed launcher
returns false. After `cancel()`, wait for the terminal callback before retrying.
Canceling a pending Activity transfer before the prompt starts completes immediately.
Registration does not allow concurrent sensor sessions. Only the
terminal success authorizes the requested operation. A native error can still
leave another allowed provider running. Treat supplemental results as advisory.
### Folding, moving between displays and destruction

Register Activity or Fragment launchers unconditionally in the same order on
each creation. Keep the Compose launcher at a stable location. The private
window keeps the current sensor operation while Android recreates the caller.
A registered launcher delivers one terminal result to its resumed owner. Avoid
capturing views in long-lived provider callbacks. Recheck the account and the
requested action before using any successful result.

Silent requests and embedded Behavior views supplied by a FragmentActivity
stay with their original window. Prebuilt prompts, direct
`BiometricPromptCompat` calls and view-scoped registrations keep their original
lifetime. When replacing an input view, start a new capture on an explicit user
action. Partial typing and signature input is never moved to another view.

With **Don't keep activities**, Android can destroy a stopped Activity even
without a configuration change. Losing the registered owner, closing the private
window, or process death can end the request. No success is restored from disk
or from an Intent. A destroyed caller may receive no callback. Do not save
authorization or crypto objects in saved state or retry automatically.

Read `result.results` on a compat success. Each original factor has a
`source: AuthenticationSource` indicating device credential, system biometric,
legacy hardware, software biometric or unknown. Check it before copying a factor.
The legacy data-class constructor, equality and copy contract are unchanged, so a
copy has unknown origin. An origin alone does not establish a sensor strength or
a hardware-bound key. Enrollment is independent of sign-in.

In a coroutine call `host.biometricPrompt { ... }.awaitAuthentication()`
or `.awaitSetup()`. Handle `AuthPromptErrorException`, `AuthPromptCanceledException`
and `CustomFallbackSelectedException`. Propagate coroutine cancellation.

## Migrating registerForAuthenticationResult

Add `dev.skomlach:biometric-ktx` (also included by `biometric-compose`). For an
existing AndroidX Biometric 1.4.0 Activity or Fragment, change one Kotlin import:

```diff
-import androidx.biometric.registerForAuthenticationResult
+import dev.skomlach.biometric.compat.auth.registerForAuthenticationResult
```

For Java change `import androidx.biometric.AuthenticationUtils;` to
`import dev.skomlach.biometric.compat.auth.AuthenticationUtils;`. Static imports
work with the same class substitution. Keep the original AndroidX request, result,
callback and launcher types. Register unconditionally during initialization.

```kotlin
private val launcher = registerForAuthenticationResult { result ->
    when (result) {
        is AuthenticationResult.Success -> {
            if (result.authType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC) {
                handleBiometricSuccess(result)
            } else {
                showError("Biometric verification required")
            }
        }
        is AuthenticationResult.Error -> showError(result.errString)
        is AuthenticationResult.CustomFallbackSelected -> selectFallback(result.fallback)
    }
}

fun signIn() {
    launcher.launch(AuthenticationRequest.Biometric.Builder(
        "Sign in", AuthenticationRequest.Biometric.Fallback.CustomOption("Other options")
    ).build())
}
```

Both hosts accept `callbackExecutor` and `resultCallback` as in AndroidX.
System requests keep the original AndroidX lifecycle, authentication strength,
credentials, confirmation, crypto and result semantics. Changing the import
alone never opts an app into additional providers.

The example requires a confirmed biometric match and rejects unknown and device
credential results. On Android 10, AndroidX 1.4.0 can open device confirmation
when the device reports no fingerprint, face or iris hardware. Check `authType`
against your policy. For a crypto-bound operation, also require the expected
`result.crypto` and successful completion of that operation.

### Using compat providers

Pass `BiometricAuthRequestData` explicitly to select the compat engine. The
callback then receives `CompatAuthenticationResult`, including the original
factor set. Only a successful authentication counts as a match.

```kotlin
private val compat = registerForAuthenticationResult(
    request = BiometricAuthRequestData(title = "Sign in"),
    onAttemptFailed = { showRetryHint() }
) { result -> handleCompatResult(result) }

fun signInWithCompat(): Boolean = compat.launch {
    setConfirmationRequired(true)
}
```

Call `launch()` while resumed. It returns false when no launch was accepted.
Use `cancel()` to stop the current request or `launch(setup = true)` for enrollment.
The registration follows the Activity or Fragment lifetime. For callbacks that
capture a Fragment view, keep using `viewLifecycleOwner.registerForCompatAuthenticationResult`
and supply the current host or prompt at launch.

## System requests

For Compose use `androidx.biometric.compose.rememberAuthenticationLauncher` for
AndroidX requests. See `compose-demo` for the system and compat Compose launchers.
Use `AuthenticationRequest.Biometric.Strength.Class3(cryptoObject)` for a supported
AndroidX CryptoObject, including KeyAgreement on supported platforms. Use
`setContent` for system body content and `AuthenticationRequest.Credential` for
credential-only operations. Advanced system content may require privileged
permissions. This route does not execute compat providers or compat trust checks.

In compat, explicit `setMinStrength(BiometricStrength.CLASS_3)` requires API 30+
and Class 2 requires API 28+. Both exclude silent, enrollment, device credentials
and legacy/software providers. Leave COMPAT selected to preserve provider choice.
`setConfirmationRequired` is a platform hint. Identity Check is for privileged
clients with SET_BIOMETRIC_DIALOG_ADVANCED and active system support. The library
does not request that permission. Do not assume an ordinary app can obtain it.

## Flutter and React Native bindings

The [Android packages](../bindings/README.md) share one Kotlin adapter for
authentication, enrollment, capability queries and cancellation. The Flutter
plugin uses [platform channels](https://docs.flutter.dev/platform-integration/platform-channels)
and ActivityAware. The React Native package uses a
[TurboModule](https://reactnative.dev/docs/turbo-native-modules-introduction) with Codegen.
Both use the Android host for typing and signature views. A surviving runtime
can reconnect an interactive call to the same Activity store after a configuration
change. A different owner, engine shutdown or a 60-second reattachment timeout
cancels the pending call. Web and iOS require separate implementations.
