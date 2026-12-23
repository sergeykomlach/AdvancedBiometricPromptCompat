import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('constants work in const requests without changing the wire format', () {
    const request = BiometricRequest(
      type: BiometricType.face,
      provider: BiometricProviderType.software,
      api: BiometricApi.legacy,
      confirmation: BiometricConfirmation.all,
      strength: BiometricStrength.compat,
      behaviorMode: BehaviorAuthMode.passive,
    );
    expect(request.toMap(), {
      'type': 'BIOMETRIC_FACE',
      'provider': 'SOFTWARE',
      'api': 'LEGACY_API',
      'confirmation': 'ALL',
      'strength': 'COMPAT',
      'behaviorMode': 'PASSIVE',
    });
  });

  test('default and partial requests leave selection to Android', () async {
    const channel = MethodChannel('dev.skomlach.biometric/compat');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return {'status': 'canceled'};
    });
    await AdvancedBiometricPrompt.authenticate();
    await AdvancedBiometricPrompt.capabilities(
      const BiometricRequest(type: BiometricType.fingerprint),
    );
    expect(calls.map((call) => call.arguments), [
      {},
      {'type': 'BIOMETRIC_FINGERPRINT'},
    ]);
  });
}
