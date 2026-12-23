abstract final class BiometricType {
  static const any = 'BIOMETRIC_ANY';
  static const fingerprint = 'BIOMETRIC_FINGERPRINT';
  static const face = 'BIOMETRIC_FACE';
  static const iris = 'BIOMETRIC_IRIS';
  static const voice = 'BIOMETRIC_VOICE';
  static const palmprint = 'BIOMETRIC_PALMPRINT';
  static const heartRate = 'BIOMETRIC_HEARTRATE';
  static const behavior = 'BIOMETRIC_BEHAVIOR';
}

abstract final class BiometricProviderType {
  static const combined = 'COMBINED';
  static const hardware = 'HARDWARE';
  static const software = 'SOFTWARE';
}

abstract final class BiometricApi {
  static const auto = 'AUTO';
  static const biometric = 'BIOMETRIC_API';
  static const legacy = 'LEGACY_API';
}

abstract final class BiometricConfirmation {
  static const any = 'ANY';
  static const all = 'ALL';
}

abstract final class BiometricStrength {
  static const compat = 'COMPAT';
  static const class2 = 'CLASS_2';
  static const class3 = 'CLASS_3';
}

abstract final class BehaviorAuthMode {
  static const explicit = 'EXPLICIT';
  static const passive = 'PASSIVE';
}
