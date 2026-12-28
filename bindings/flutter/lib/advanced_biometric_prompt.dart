import 'package:flutter/services.dart';
import 'src/biometric_selectors.dart';

export 'src/biometric_selectors.dart';

part 'src/typed.dart';
part 'src/evidence.dart';

/// Omit any option to keep its Android default. Use [BiometricType],
/// [BiometricProviderType], [BiometricApi], [BiometricConfirmation],
/// [BiometricStrength] and [BehaviorAuthMode] for the available choices.
final class BiometricRequest {
  const BiometricRequest({
    this.type,
    this.provider,
    this.api,
    this.confirmation,
    this.title,
    this.subtitle,
    this.description,
    this.strength,
    this.voicePhrase,
    this.behaviorMode,
    this.allowDeviceCredential,
    this.confirmationRequired,
    this.fallbacks,
  });

  final String? type, provider, api, confirmation, title, subtitle, description;
  final String? strength, voicePhrase, behaviorMode;
  final bool? allowDeviceCredential, confirmationRequired;
  final List<String>? fallbacks;

  Map<String, Object> toMap() => {
    if (type != null) 'type': type!,
    if (provider != null) 'provider': provider!,
    if (api != null) 'api': api!,
    if (confirmation != null) 'confirmation': confirmation!,
    if (title != null) 'title': title!,
    if (subtitle != null) 'subtitle': subtitle!,
    if (description != null) 'description': description!,
    if (strength != null) 'strength': strength!,
    if (voicePhrase != null) 'voicePhrase': voicePhrase!,
    if (behaviorMode != null) 'behaviorMode': behaviorMode!,
    if (allowDeviceCredential != null)
      'allowDeviceCredential': allowDeviceCredential!,
    if (confirmationRequired != null)
      'confirmationRequired': confirmationRequired!,
    if (fallbacks != null) 'fallbacks': fallbacks!,
  };
}

abstract final class AdvancedBiometricPrompt {
  static const _channel = MethodChannel('dev.skomlach.biometric/compat');

  static Future<Map<String, dynamic>> _call(
    String method,
    BiometricRequest request,
  ) async {
    final result = await _channel.invokeMapMethod<String, dynamic>(
      method,
      request.toMap(),
    );
    if (result == null || result['status'] is! String) {
      throw PlatformException(code: 'invalidResponse');
    }
    return result;
  }

  static Future<Map<String, dynamic>> authenticate([
    BiometricRequest request = const BiometricRequest(),
  ]) => _call('authenticate', request);

  /// For hosts that already verified the account before requesting enrollment.
  static Future<Map<String, dynamic>> setup([
    BiometricRequest request = const BiometricRequest(),
  ]) => _call('setup', request);

  /// Requires a fresh approval from the Android BiometricEnrollmentAuthorizer.
  static Future<Map<String, dynamic>> setupAuthorized([
    BiometricRequest request = const BiometricRequest(),
  ]) => _call('setupAuthorized', request);

  static Future<Map<String, dynamic>> capabilities([
    BiometricRequest request = const BiometricRequest(),
  ]) => _call('capabilities', request);

  static Future<Map<String, dynamic>> cancel() =>
      _call('cancel', const BiometricRequest());
}
