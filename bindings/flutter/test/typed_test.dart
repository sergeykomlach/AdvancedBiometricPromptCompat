import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.skomlach.biometric/compat');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  late Map<String, Object> reply;
  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return reply;
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('advisory evidence is separate from authentication', () async {
    reply = {'status': 'evidence', 'verdict': 'REJECTED', 'risk': 'LOW'};
    final reading = await biometrics.takeContinuousEvidence();
    expect(reading?.verdict, BehaviorVerdict.rejected);
    expect(reading?.risk, BehaviorRisk.low);
    expect(calls.single.method, 'takeContinuousEvidence');
    expect(calls.single.arguments, isEmpty);
    reply['quality'] = 'NONE';
    await expectLater(biometrics.takeContinuousEvidence(), throwsA(isA<PlatformException>()));
    expect((await biometrics.takeChallengeEvidence())?.quality, 'NONE');
    reply['verdict'] = 'SUCCESS';
    await expectLater(biometrics.takeChallengeEvidence(), throwsA(isA<PlatformException>()));
    reply = {'status': 'unavailable'};
    expect(await biometrics.takeChallengeEvidence(), isNull);
  });

  test('credential origin survives decoding and old payloads remain valid', () async {
    final factor = <String, Object>{'type': 'BIOMETRIC_ANY'};
    reply = {'status': 'success', 'factors': [factor]};
    expect((await biometrics.authenticate()).factors.single.source,
        AuthenticationSource.unknown);
    factor['source'] = 'DEVICE_CREDENTIAL';
    expect((await biometrics.authenticate()).factors.single.source,
        AuthenticationSource.deviceCredential);
    factor['source'] = 'FORGED';
    await expectLater(biometrics.authenticate(), throwsA(isA<PlatformException>()));
  });

  test('typed options reuse the native defaults and approval boundary',
      () async {
    reply = {
      'status': 'success',
      'factors': [
        {'type': 'BIOMETRIC_FACE'}
      ]
    };
    final auth = await biometrics.authenticate();
    expect(auth, isA<AuthenticationSuccess>());
    expect((auth as AuthenticationSuccess).factors.single.type,
        BiometricModality.face);
    expect(calls.single.arguments, {});
    const options = BiometricOptions(
        type: BiometricModality.face,
        provider: BiometricProvider.software,
        confirmationRequired: false);
    final enrollment = await biometrics.enroll(options);
    expect(enrollment, isA<EnrollmentSuccess>());
    expect(enrollment, isNot(isA<AuthenticationSuccess>()));
    expect(calls.last.method, 'setupAuthorized');
    expect(calls.last.arguments, {
      'type': 'BIOMETRIC_FACE',
      'provider': 'SOFTWARE',
      'confirmationRequired': false
    });
    reply = {'status': 'authorizationRequired'};
    expect((await biometrics.enroll()).status,
        BiometricStatus.authorizationRequired);
    expect(calls.length, 3);
  });

  test('decodes capabilities, cancel, fallback and errors', () async {
    reply = {
      'status': 'capabilities',
      'available': true,
      'readyForUsage': false,
      'readyForEnroll': true,
      'routes': ['LEGACY']
    };
    final snapshot = await biometrics.capabilities() as BiometricCapabilities;
    expect(snapshot.readyForUsage, false);
    expect(snapshot.routes, ['LEGACY']);
    reply = {'status': 'canceled'};
    expect(await biometrics.cancel(), isA<BiometricCanceled>());
    reply = {'status': 'fallback', 'index': 1};
    expect((await biometrics.authenticate() as BiometricFallback).index, 1);
    reply = {
      'status': 'error',
      'factors': [
        {'reason': 'TIMEOUT'}
      ]
    };
    expect((await biometrics.authenticate()).factors.single.reason, 'TIMEOUT');
  });

  test('rejects malformed or unrelated native success', () async {
    for (final bad in <Map<String, Object>>[
      {'status': 'success'},
      {'status': 'success', 'factors': []},
      {
        'status': 'success',
        'factors': [1]
      },
      {'status': 'unrecognized'},
      {
        'status': 'success',
        'factors': [
          {'type': 'BIOMETRIC_FACE', 'reason': 'TIMEOUT'}
        ]
      },
      {
        'status': 'success',
        'factors': [{}]
      },
      {'status': 'idle'},
      {'status': 'fallback', 'index': -1},
    ]) {
      reply = bad;
      await expectLater(
          biometrics.authenticate(), throwsA(isA<PlatformException>()));
    }
    reply = {
      'status': 'success',
      'factors': [
        {'type': 'BIOMETRIC_FACE'}
      ]
    };
    await expectLater(
        biometrics.capabilities(), throwsA(isA<PlatformException>()));
    await expectLater(biometrics.cancel(), throwsA(isA<PlatformException>()));
  });
}
