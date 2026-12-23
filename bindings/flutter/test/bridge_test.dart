import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.skomlach.biometric/compat');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('forwards request unchanged and preserves terminal fallback', () async {
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return {'status': 'fallback', 'index': 1};
    });
    const request = BiometricRequest(
      type: 'BIOMETRIC_VOICE',
      provider: 'SOFTWARE',
      confirmationRequired: false,
      fallbacks: ['PIN', 'Account'],
    );
    final result = await AdvancedBiometricPrompt.authenticate(request);
    expect(result, {'status': 'fallback', 'index': 1});
    expect(calls.single.arguments, {
      'type': 'BIOMETRIC_VOICE',
      'provider': 'SOFTWARE',
      'confirmationRequired': false,
      'fallbacks': ['PIN', 'Account'],
    });
    await AdvancedBiometricPrompt.setup();
    await AdvancedBiometricPrompt.capabilities();
    await AdvancedBiometricPrompt.cancel();
    expect(calls.map((c) => c.method), [
      'authenticate',
      'setup',
      'capabilities',
      'cancel',
    ]);
    expect(calls.last.arguments, isEmpty);
  });

  test('secure enrollment preserves the selector and native denial', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'setupAuthorized');
      expect(call.arguments, {'type': 'BIOMETRIC_FACE', 'provider': 'SOFTWARE'});
      return {'status': 'authorizationRequired'};
    });
    final result = await AdvancedBiometricPrompt.setupAuthorized(
      const BiometricRequest(type: 'BIOMETRIC_FACE', provider: 'SOFTWARE'),
    );
    expect(result['status'], 'authorizationRequired');
  });

  test('empty response cannot authorize', () {
    messenger.setMockMethodCallHandler(channel, (_) async => null);
    expect(
      AdvancedBiometricPrompt.authenticate(),
      throwsA(isA<PlatformException>()),
    );
  });
}
