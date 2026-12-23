part of '../advanced_biometric_prompt.dart';

enum BiometricModality {
  any(BiometricType.any),
  fingerprint(BiometricType.fingerprint),
  face(BiometricType.face),
  iris(BiometricType.iris),
  voice(BiometricType.voice),
  palmprint(BiometricType.palmprint),
  heartRate(BiometricType.heartRate),
  behavior(BiometricType.behavior);

  const BiometricModality(this.value);
  final String value;
}

enum BiometricProvider {
  combined(BiometricProviderType.combined),
  hardware(BiometricProviderType.hardware),
  software(BiometricProviderType.software);

  const BiometricProvider(this.value);
  final String value;
}

enum BiometricApiMode {
  auto(BiometricApi.auto),
  biometric(BiometricApi.biometric),
  legacy(BiometricApi.legacy);

  const BiometricApiMode(this.value);
  final String value;
}

enum ConfirmationPolicy {
  any(BiometricConfirmation.any),
  all(BiometricConfirmation.all);

  const ConfirmationPolicy(this.value);
  final String value;
}

enum MinimumStrength {
  compat(BiometricStrength.compat),
  class2(BiometricStrength.class2),
  class3(BiometricStrength.class3);

  const MinimumStrength(this.value);
  final String value;
}

enum BehaviorMode {
  explicit(BehaviorAuthMode.explicit),
  passive(BehaviorAuthMode.passive);

  const BehaviorMode(this.value);
  final String value;
}

/// Each omitted field keeps the Android library's default.
final class BiometricOptions {
  const BiometricOptions({
    this.type,
    this.provider,
    this.api,
    this.confirmation,
    this.strength,
    this.behaviorMode,
    this.title,
    this.subtitle,
    this.description,
    this.voicePhrase,
    this.allowDeviceCredential,
    this.confirmationRequired,
    this.fallbacks,
  });

  final BiometricModality? type;
  final BiometricProvider? provider;
  final BiometricApiMode? api;
  final ConfirmationPolicy? confirmation;
  final MinimumStrength? strength;
  final BehaviorMode? behaviorMode;
  final String? title, subtitle, description, voicePhrase;
  final bool? allowDeviceCredential, confirmationRequired;
  final List<String>? fallbacks;

  BiometricRequest _request() => BiometricRequest(
        type: type?.value,
        provider: provider?.value,
        api: api?.value,
        confirmation: confirmation?.value,
        strength: strength?.value,
        behaviorMode: behaviorMode?.value,
        title: title,
        subtitle: subtitle,
        description: description,
        voicePhrase: voicePhrase,
        allowDeviceCredential: allowDeviceCredential,
        confirmationRequired: confirmationRequired,
        fallbacks: fallbacks,
      );
}

enum BiometricStatus {
  success,
  enrolled,
  capabilities,
  fallback,
  canceled,
  idle,
  error,
  busy,
  authorizationRequired,
  invalidRequest,
  detached,
  unsupportedHost,
  hostUnavailable,
  timeout,
  initializing
}

enum AuthenticationSource {
  unknown('UNKNOWN'),
  deviceCredential('DEVICE_CREDENTIAL'),
  systemBiometric('SYSTEM_BIOMETRIC'),
  legacyHardware('LEGACY_HARDWARE'),
  softwareBiometric('SOFTWARE_BIOMETRIC');

  const AuthenticationSource(this.value);
  final String value;
}

final class BiometricFactor {
  const BiometricFactor._(this.type, this.reason, this.source);
  final AuthenticationSource source;
  final BiometricModality? type;
  final String? reason;
}

sealed class BiometricResult {
  const BiometricResult._(this.status, [this.factors = const []]);
  final BiometricStatus status;
  final List<BiometricFactor> factors;
}

/// Only authentication can produce this outcome.
final class AuthenticationSuccess extends BiometricResult {
  const AuthenticationSuccess._(List<BiometricFactor> factors)
      : super._(BiometricStatus.success, factors);
}

final class EnrollmentSuccess extends BiometricResult {
  const EnrollmentSuccess._(List<BiometricFactor> factors)
      : super._(BiometricStatus.enrolled, factors);
}

final class BiometricCapabilities extends BiometricResult {
  const BiometricCapabilities._(
      this.available, this.readyForUsage, this.readyForEnroll, this.routes)
      : super._(BiometricStatus.capabilities);
  final bool available, readyForUsage, readyForEnroll;
  final List<String> routes;
}

final class BiometricFallback extends BiometricResult {
  const BiometricFallback._(this.index) : super._(BiometricStatus.fallback);
  final int index;
}

final class BiometricCanceled extends BiometricResult {
  const BiometricCanceled._(List<BiometricFactor> factors)
      : super._(BiometricStatus.canceled, factors);
}

/// Other terminal states, including a busy host or pending discovery.
final class BiometricState extends BiometricResult {
  const BiometricState._(super.status, super.factors) : super._();
}

Never _invalidResponse() => throw PlatformException(code: 'invalidResponse');

List<BiometricFactor> _factors(Object? input) {
  if (input == null) return const [];
  if (input is! List) _invalidResponse();
  return List.unmodifiable(input.map((value) {
    if (value is! Map) _invalidResponse();
    final type = value['type'];
    final reason = value['reason'];
    if (reason != null && reason is! String) _invalidResponse();
    final modality = type == null
        ? null
        : BiometricModality.values.firstWhere(
            (entry) => entry.value == type,
            orElse: _invalidResponse,
          );
    final source = value.containsKey('source')
        ? AuthenticationSource.values.firstWhere(
            (entry) => entry.value == value['source'],
            orElse: _invalidResponse,
          )
        : AuthenticationSource.unknown;
    return BiometricFactor._(modality, reason as String?, source);
  }));
}

enum _Operation { authenticate, enroll, capabilities, cancel }

BiometricResult _decode(Map<String, dynamic> result, _Operation operation) {
  final status = BiometricStatus.values.firstWhere(
    (entry) => entry.name == result['status'],
    orElse: _invalidResponse,
  );
  final factors = _factors(result['factors']);
  final prompt =
      operation == _Operation.authenticate || operation == _Operation.enroll;
  switch (status) {
    case BiometricStatus.success:
      if (!prompt ||
          factors.isEmpty ||
          factors.any((f) => f.type == null || f.reason != null)) {
        _invalidResponse();
      }
      return operation == _Operation.enroll
          ? EnrollmentSuccess._(factors)
          : AuthenticationSuccess._(factors);
    case BiometricStatus.enrolled:
      // This status is produced only by the typed enrollment adapter.
      _invalidResponse();
    case BiometricStatus.capabilities:
      if (operation != _Operation.capabilities) _invalidResponse();
      if (result
          case {
            'available': bool available,
            'readyForUsage': bool usage,
            'readyForEnroll': bool enroll,
            'routes': List routes,
          }) {
        if (routes.any((route) => route is! String)) _invalidResponse();
        return BiometricCapabilities._(
            available, usage, enroll, List.unmodifiable(routes));
      }
      _invalidResponse();
    case BiometricStatus.fallback:
      final index = result['index'];
      if (!prompt || index is! int || index < 0 || index >= 4)
        _invalidResponse();
      return BiometricFallback._(index);
    case BiometricStatus.canceled:
      return BiometricCanceled._(factors);
    case BiometricStatus.idle:
      if (operation != _Operation.cancel) _invalidResponse();
      return BiometricState._(status, factors);
    default:
      return BiometricState._(status, factors);
  }
}

/// Typed access to the same channel as [AdvancedBiometricPrompt].
const biometrics = Biometrics._();

final class Biometrics {
  const Biometrics._();

  Future<BiometricResult> authenticate(
          [BiometricOptions options = const BiometricOptions()]) async =>
      _decode(await AdvancedBiometricPrompt.authenticate(options._request()),
          _Operation.authenticate);

  /// Requires a fresh native account authorization. Never authorizes sign-in.
  Future<BiometricResult> enroll(
          [BiometricOptions options = const BiometricOptions()]) async =>
      _decode(await AdvancedBiometricPrompt.setupAuthorized(options._request()),
          _Operation.enroll);

  Future<BiometricResult> capabilities(
          [BiometricOptions options = const BiometricOptions()]) async =>
      _decode(await AdvancedBiometricPrompt.capabilities(options._request()),
          _Operation.capabilities);

  Future<BiometricResult> cancel() async =>
      _decode(await AdvancedBiometricPrompt.cancel(), _Operation.cancel);
}
