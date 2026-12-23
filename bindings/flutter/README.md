# Advanced biometric prompt for Flutter

Android preview. Install from a checkout and follow [Android setup](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md).
Use a matching Maven build containing `biometric-bridge`. The example uses
`FlutterFragmentActivity` with Flutter's platform theme. AGP 9 uses built-in
Kotlin by default. Older builds must supply the Kotlin Android plugin.

```yaml
dependencies:
  advanced_biometric_prompt:
    path: ../AdvancedBiometricPromptCompat/bindings/flutter
```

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
