<p align="center">
  <img src="https://raw.githubusercontent.com/sergeykomlach/AdvancedBiometricPromptCompat/main/current_logo.jpg" alt="Advanced BiometricPromptCompat logo" width="500" />
</p>

<h1 align="center">Advanced BiometricPromptCompat</h1>

<p align="center">
  A practical Android biometric-authentication library for applications that need one integration surface across Android versions and device ecosystems.
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/dev.skomlach/biometric"><img src="https://img.shields.io/maven-central/v/dev.skomlach/biometric?label=Maven%20Central" alt="Maven Central" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue.svg" alt="Apache-2.0 license" /></a>
  <a href="SECURITY.md"><img src="https://img.shields.io/badge/security-policy-brightgreen" alt="Security policy" /></a>
</p>

## Why this library?

Android biometric support can differ substantially between platform versions and device vendors. Advanced BiometricPromptCompat provides a consistent public API for selecting an authentication request, presenting a biometric prompt, and receiving an explicit outcome in your app.

It is useful when you need to:

- support Android 7.0 (API 24) and newer from one integration point;
- work with fingerprint, face, iris, and other available biometric modalities;
- choose automatic, system-prompt, or legacy/OEM request routing through public configuration;
- use hardware-only, software-only, or combined providers where optional modules are installed;
- support light and dark themes, dynamic color, and multi-window use cases.

The library helps with biometric interaction. Your application must still make its own authorization, session, risk, and data-access decisions after an authentication result.

## Quick start

### 1. Add the dependency

Use the latest version shown on Maven Central. Keep every optional module on the same version.
The current dependencies require `compileSdk` 36.1 or higher and Android Gradle Plugin 8.13.0 or higher.
In `settings.gradle.kts`, add Google's repository and Maven Central.

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
```

<details>
<summary>Using 2.4.rc-53 or an earlier release that depends on Tozny</summary>

Those published versions also need this block inside `repositories`. Remove it after upgrading
if no other dependency requires JitPack. Applications importing Tozny directly should declare
their own dependency.

```kotlin
exclusiveContent {
    forRepository { maven { url = uri("https://jitpack.io") } }
    filter { includeModule("com.github.tozny", "java-aes-crypto") }
}
```

</details>

<details open>
<summary>Kotlin DSL</summary>

```kotlin
dependencies {
    implementation("dev.skomlach:biometric:<latest-version>")
}
```

</details>

<details>
<summary>Groovy</summary>

```groovy
dependencies {
    implementation "dev.skomlach:biometric:<latest-version>"
}
```

</details>

### 2. Start a biometric prompt

The following example uses the default request: any available biometric type, automatic API selection, any single successful confirmation, and combined providers. It belongs in a `FragmentActivity` such as an `AppCompatActivity`.

```kotlin
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat

private fun startAuthentication() {
    val prompt = BiometricPromptCompat.Builder(
        BiometricAuthRequest.default(),
        this
    )
        .setTitle("Confirm your identity")
        .setSubtitle("Use a biometric enrolled on this device")
        .setDescription("You can cancel at any time")
        .build()

    prompt.authenticate(object : BiometricPromptCompat.AuthenticationCallback() {
        override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
            super.onSucceeded(confirmed)

            // Update the UI or start independent application verification.
            // For access to locally protected data, use the Keystore flow below.
        }

        override fun onCanceled(canceled: Set<AuthenticationResult>) {
            // Keep the user in a safe, unauthenticated state.
        }

        override fun onFailed(failed: Set<AuthenticationResult>) {
            // Show a product-level retry or alternative sign-in option.
            // Avoid exposing raw biometric or diagnostic details to users.
        }
    })
}
```

The callback methods run on the main thread. Keep them small: update UI, invoke your application flow, and avoid logging or displaying sensitive result data.

### Open protected data with Android Keystore

The **Signature + system biometrics** demo authorizes its action after encrypting a confirmation message with the cipher returned by the system prompt. For an app lock, use the returned cipher to unlock the protected data itself. Keep the ciphertext and IV from an `ENCRYPT` request made through the same system biometric route with crypto fallback disabled.

This example uses the system prompt on Android 9 and later. The strict overload requires Android Keystore to report hardware isolation and hardware enforcement of per-operation authentication. Use the same requirement at encryption. `HARDWARE_BACKED` alone is a legacy route label. `cryptoObject.keyProtection` describes the actual key at initialization. External or copied wrappers have no evidence. Use the original returned cipher without reinitializing it. This local check provides no remote attestation.

```kotlin
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.skomlach.biometric.compat.*
import dev.skomlach.biometric.compat.crypto.CryptographyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun FragmentActivity.openProtectedRecord(
    ciphertext: ByteArray,
    iv: ByteArray,
    onOpened: (ByteArray) -> Unit,
    onDenied: () -> Unit
) {
    val encryptedRecord = ciphertext.copyOf()
    val request = BiometricAuthRequest.default()
        .withApi(BiometricApi.BIOMETRIC_API)
        .withProvider(BiometricProviderType.HARDWARE)
    val builder = BiometricPromptCompat.Builder(request, this)
        .setTitle("Open protected data")
        .setCryptographyPurpose(BiometricCryptographyPurpose(BiometricCryptographyPurpose.DECRYPT, iv))
        .setDeviceCredentialFallbackAllowed(false)
        .setCryptoFallbackAllowed(false)

    builder.build().authenticate(object : BiometricPromptCompat.AuthenticationCallback() {
        override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
            builder.release()
            lifecycleScope.launch {
                val plaintext = withContext(Dispatchers.IO) {
                    CryptographyManager.decryptData(encryptedRecord, confirmed, requireHardwareBinding = true)?.data
                }
                if (plaintext != null) onOpened(plaintext) else onDenied()
            }
        }

        override fun onCanceled(canceled: Set<AuthenticationResult>) = deny()
        override fun onFailed(failed: Set<AuthenticationResult>) = deny()

        private fun deny() {
            builder.release()
            onDenied()
        }
    })
}
```

## Configure the request

`BiometricAuthRequest` describes what your application asks for. Begin with `BiometricAuthRequest.default()` and refine only the dimension you need:

```kotlin
val faceOnly = BiometricAuthRequest.default()
    .withType(BiometricType.BIOMETRIC_FACE)
    .withProvider(BiometricProviderType.HARDWARE)
```

The main configuration choices are:

- **API route** — `BiometricApi.AUTO` is the default. Use a specific route only when your product has a clear compatibility reason.
- **Biometric type** — request any available biometric, or a specific type such as fingerprint, face, or iris.
- **Confirmation** — `BiometricConfirmation.ANY` accepts one successful provider; `ALL` requires every selected provider to complete.
- **Provider type** — `HARDWARE`, `SOFTWARE`, or `COMBINED` determines which installed provider families may satisfy the request.

Before showing a prompt, applications can use `BiometricManagerCompat` to inspect availability and enrollment state for the same request. Treat this as a user-experience check; authorization must remain part of your application’s own security model.

### Fallback options in the custom dialog

Call `setFallbackOptions` on `BiometricPromptCompat.Builder` to supply up to four app actions for the library's custom authentication dialog.

```kotlin
builder.setFallbackOptions(
    BiometricFallbackOption("Use your account password", BiometricFallbackOption.Icon.PASSWORD),
    BiometricFallbackOption("Scan a sign-in code", BiometricFallbackOption.Icon.QR_CODE)
)
```

On Android 36.1 and later, a single choice appears as a text button. Multiple choices open the **Verify another way** page, with screen lock first when the request permits it. Selecting screen lock opens Android's credential-only biometric prompt. On older versions the first custom option appears as a text button. An explicit `setNegativeButtonText` takes precedence. The library uses its existing routing to decide when to show the custom dialog.

Override `AuthenticationCallback.onCustomFallbackSelected(optionIndex)` to start the selected flow. The index follows the order passed to `setFallbackOptions`, starting at zero. The callback ends the biometric request and the selected flow must perform its own verification.

### Reading historical app-flow records

Keep the original IV and the same app-flow key namespace. Records encrypted with a protected
app-flow key remain readable with either the historical 12-byte IV or the newer versioned IV.
If your app already knows a record belongs to app flow, use
`builder.setCryptoFallbackAllowed(true).setAppFlowDecryption(iv)` to select that path explicitly.

For the oldest name-derived records, pass a trusted digest for the exact record as the second
argument to `setAppFlowDecryption`, or use
`BiometricCryptoObjectHelper.getLegacyAppFlowMigrationCryptoObject` after your application's own
authentication. Use `SHA-256(iv || SHA-256(aad) || ciphertextAndTag)`, with empty AAD when unused.
Obtain this digest from independently authenticated metadata for that record. After a successful
read, re-encrypt with the protected app-flow
key and publish the replacement and its format together. Remove the legacy authorization after
that replacement is durable.

## Optional modules

Android integrations for [Flutter](bindings/flutter/README.md) and
[React Native](bindings/react-native/README.md) share the [biometric bridge](bindings/README.md).
Both local `0.1.0-rc.1` packages select Android `2.4.rc-57` by default. Use the
[local Maven candidate](docs/publishing/README.md#maven-artifact-consumer-explicit-release-validation)
until the artifacts are available in Central.
The [Compose, Flutter and React Native test apps](docs/mobile-demo.md) exercise the same
biometric routes, setup dialog, signature flow and diagnostics as `app`.

See [Kotlin and Compose integration](docs/compose-and-bridges.md) for launcher ownership,
system requests and optional providers.
Run the standalone sample with `:compose-demo:installDebug`.

The primary artifact is enough for standard integration. Add optional artifacts only when your product requires their capability:

```kotlin
dependencies {
    implementation("dev.skomlach:biometric:<latest-version>")

    // Kotlin helpers
    implementation("dev.skomlach:biometric-ktx:<latest-version>")

    // Optional Compose adapter (includes biometric-ktx)
    implementation("dev.skomlach:biometric-compose:<latest-version>")

    // Optional software biometric providers
    implementation("dev.skomlach:biometric-custom-face-tf:<latest-version>")
    implementation("dev.skomlach:biometric-custom-voice:<latest-version>")

    // Experimental supplemental signal from 2.4.rc-57 onwards
    implementation("dev.skomlach:biometric-custom-behavior:<latest-version>")

    // These adapters require separate vendor runtimes
    implementation("dev.skomlach:biometric-sherpa-onnx:<latest-version>")
    implementation("dev.skomlach:biometric-zkfinger:<latest-version>")
}
```

Optional providers are discovered as part of the library lifecycle. Verify each selected provider and its required Android permissions on real target devices before releasing your app.

The core AAR includes [Huawei LocalAuthentication 1.0.1](docs/publishing/huawei-localauthentication.md) for Huawei 3D face authentication on supported firmware.

**Verify the user's identity in your app before calling `setupBiometric` for FaceTF.** FaceTF enrolls from a fresh live capture without a separate screen-lock prompt. Signing in never creates a profile. Once setup publishes a new Intel profile, FaceTF retires the incompatible MobileFaceNet templates in that app's FaceTF store. Existing Intel profiles remain usable. [FaceTF migration and security details](docs/software-biometric-security.md#tfface)

### Stable IDs for custom providers

Give each `SoftwareBiometricProvider` an explicit, unique `moduleId` and keep it stable across releases.
If an older version used the default ID, take the manager's binary class name from the **right-hand side**
of the R8 mapping for the last APK you shipped. For an unminified APK, use the manager's binary name in
that APK. Include any `$` for nested classes. Compute Java `String.hashCode()` once for that exact name
and use the signed `Int` result as the fixed `moduleId` in the upgrade. This keeps the existing enrollment
baseline and cryptographic key namespace. If you shipped different IDs, inventory them before choosing a
migration. Test a minified upgrade over a previous installation with enrollment and key data in place.

Device datasets and optional application translations each require explicit opt-in.
Biometric messages now use packaged resources, including when the app opts in. See [network policy](common/README.md#localization-and-network-policy)
and [consumer manifest overrides](docs/consumer-manifest.md) for offline configuration and
removing declarations for unused features.

### Direct software profile management

Use `SoftwareEnrollmentId.create(displayName)` and keep the display name and account mapping
in your host. Pass only `profile.id` to the manager's `getEnrollBundle`. Tags are local storage
IDs, never account authorization. For older integrations, canonical ASCII IDs (letters, digits,
`_`, `-`, `.`, up to 80 characters or 64 for ZKFinger) remain stable. Other display names now
get fresh opaque IDs. Keep the ID returned by the store or the original enrollment bundle.
A direct voice store write with a different engine identity also returns a fresh ID.
For old records, list actual provider IDs and resolve any ambiguous name with the user.

Use `removeExact(id)` for one record, `removeAll()` only for an authorized provider-wide reset.
Legacy `remove(null)` retains its reset meaning. An empty bundle or blank ID cannot request a reset.
Use `removeForAccount` for account-scoped Behavior records.

## Platform coverage and expectations

The current project build baseline is **Android 7.0 (API 24)**. Behavior ultimately depends on the Android version, hardware, enrolled biometrics, and vendor implementation present on a user's device.

The library provides public support for requests involving common biometric families, including fingerprint, face, iris, voice, and selected additional providers. Availability is device-specific; not every device exposes every sensor or permits third-party applications to use it.

For the most portable integration:

- start with `BiometricAuthRequest.default()`;
- test your chosen request on the Android versions and vendors your product supports;
- provide a secure non-biometric sign-in or recovery route where your product requires one;
- handle cancellation, unavailable hardware, missing enrollment, and lockout as normal user outcomes.

## Demo application

Build the `app` module from the revision you want to evaluate. For a distributable demo, follow the
[demo signing and verification steps](docs/publishing/README.md#demo-apk) and use the APK from its matching release tag.

## Screenshots

<p align="center">
  <img src="https://raw.githubusercontent.com/sergeykomlach/AdvancedBiometricPromptCompat/main/screenshots/pocoF1.jpg" alt="Biometric prompt on Xiaomi Pocophone F1" width="46%" />
  <img src="https://raw.githubusercontent.com/sergeykomlach/AdvancedBiometricPromptCompat/main/screenshots/samsungS5.png" alt="Biometric prompt on Samsung Galaxy S5" width="46%" />
</p>

<p align="center">
  <img src="https://raw.githubusercontent.com/sergeykomlach/AdvancedBiometricPromptCompat/main/screenshots/huawei.jpg" alt="Biometric prompt on Huawei device" width="46%" />
  <img src="https://raw.githubusercontent.com/sergeykomlach/AdvancedBiometricPromptCompat/main/screenshots/prestigio.png" alt="Biometric prompt on Prestigio device" width="46%" />
</p>

[Watch the device demo on YouTube](https://youtu.be/ttHroYJlgI0)

## Documentation and project resources

- [API and integration notes](DRAFT.md)
- [Maven Central artifact](https://central.sonatype.com/artifact/dev.skomlach/biometric)
- [Project issues](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/issues)
- [Security policy](SECURITY.md)

## Support and contact

For public questions, device feedback, and integration discussion:

- Community chat: [@advancedbiometric](https://t.me/advancedbiometric)
- Maintainer: [@SerghiiKomlach](https://t.me/SerghiiKomlach)
- Updates: [@SergejKomlach on X](https://twitter.com/SergejKomlach)

Please do not report vulnerabilities in public issues, pull requests, discussions, or chat. Follow the private reporting guidance in [SECURITY.md](SECURITY.md).

## Contributing

Bug reports and focused pull requests are welcome. For a device-specific issue, include the library version, Android version, device model, expected behavior, and a minimal non-sensitive reproduction. Please remove credentials, biometric samples, tokens, personal data, and proprietary logs before sharing anything publicly.

## License

Project code is licensed under the [Apache License 2.0](LICENSE). The
[third-party licence inventory](docs/publishing/third-party-licenses.md) identifies the bundled models,
notices, and separately supplied SDKs.
