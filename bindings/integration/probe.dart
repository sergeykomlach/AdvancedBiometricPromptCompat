import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:material_ui/material_ui.dart';

import 'dart:async';
import 'dart:convert';

void main() {
  runApp(
    const MaterialApp(
      home: Scaffold(
        body: SafeArea(child: Text('Biometric integration check')),
      ),
    ),
  );
  WidgetsBinding.instance.addPostFrameCallback((_) async {
    try {
      await verify().timeout(const Duration(seconds: 95));
    } catch (e) {
      debugPrint('ABPCQA FAIL ${e.runtimeType}');
    }
  });
}

Future<void> verify() async {
  void log(String name, BiometricResult result) {
    final fields = <String, dynamic>{'status': result.status.name};
    if (result is BiometricCapabilities) {
      fields.addAll({
        'available': result.available,
        'readyForUsage': result.readyForUsage,
        'readyForEnroll': result.readyForEnroll,
        'routes': result.routes,
      });
    }
    debugPrint('ABPCQA $name ${jsonEncode(fields)}');
  }

  log('denial', await biometrics.enroll());
  final invalid = await AdvancedBiometricPrompt.capabilities(
    const BiometricRequest(type: 'UNKNOWN'),
  );
  debugPrint('ABPCQA invalid ${jsonEncode(invalid)}');
  var result = await biometrics.capabilities();
  for (
    int i = 0;
    i < 30 && result.status == BiometricStatus.initializing;
    ++i
  ) {
    await Future<void>.delayed(const Duration(milliseconds: 500));
    result = await biometrics.capabilities();
  }
  log('defaults', result);
  for (final type in BiometricModality.values) {
    for (final provider in BiometricProvider.values) {
      log(
        '${type.value}-${provider.value}',
        await biometrics.capabilities(
          BiometricOptions(type: type, provider: provider),
        ),
      );
    }
  }
  log('idle', await biometrics.cancel());
  final auth = biometrics.authenticate(
    const BiometricOptions(
      type: BiometricModality.fingerprint,
      provider: BiometricProvider.hardware,
      title: 'Integration check',
    ),
  );
  await Future<void>.delayed(const Duration(milliseconds: 1200));
  log('concurrent', await biometrics.capabilities());
  log('cancel', await biometrics.cancel());
  log('auth', await auth);
  log('done', await biometrics.capabilities());
}
