# Advanced biometric prompt for Flutter

Android only. Use `FlutterFragmentActivity` with Flutter's platform theme.
AGP 9 uses built-in Kotlin by default. Older builds must supply the Kotlin Android plugin.

For local testing use the path dependency below. Once available on pub.dev,
replace the path entry with `advanced_biometric_prompt: 0.1.0-rc.1`.

```yaml
dependencies:
  advanced_biometric_prompt:
    path: ../AdvancedBiometricPromptCompat/bindings/flutter
```

Android API 24+, Java 17 and compile SDK 36.1 are required. Configure `google()`
and `mavenCentral()`. The package automatically resolves
`dev.skomlach:biometric-bridge:2.4.rc-57`. Until the Maven release, use
[local Android artifacts](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#resolving-android-libraries).

All optional providers are off by default. For the software face example add
`advancedBiometricProviders=face` to `android/gradle.properties` and rebuild.
Other keys are `voice`, `behavior` (experimental, supplemental only), `sherpa`
and `zkfinger`. Combine keys with commas. The last two require separate vendor
runtimes. See [provider setup](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#optional-android-providers).
Set `advancedBiometricVersion` only to override the default for all Android artifacts.

```kotlin
import io.flutter.embedding.android.FlutterFragmentActivity

class MainActivity : FlutterFragmentActivity()
```

```dart
import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';

final result = await biometrics.authenticate();
if (result is AuthenticationSuccess) {
  // Continue the current sign-in.
}

// Optional voice provider, after installing its Android module.
final voice = await biometrics.authenticate(const BiometricOptions(
  type: BiometricModality.voice,
  provider: BiometricProvider.software,
  title: 'Verify your voice',
  voicePhrase: 'Open my account',
));
```

Use `biometrics.capabilities()` for discovery and `biometrics.cancel()` to cancel.
`biometrics.enroll()` requires [native authorization](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#authorizing-enrollment).
An `EnrollmentSuccess` only confirms setup. Handle `PlatformException` and
channel errors separately. `AdvancedBiometricPrompt`, `BiometricRequest` and
their map results remain available for existing applications.

See [main.dart](example/lib/main.dart) and the [runnable hosts](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#runnable-android-examples).
Run `flutter test` and `flutter analyze` in the checkout.
