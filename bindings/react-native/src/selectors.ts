export const AuthenticationSource = Object.freeze({
  unknown: 'UNKNOWN',
  deviceCredential: 'DEVICE_CREDENTIAL',
  systemBiometric: 'SYSTEM_BIOMETRIC',
  legacyHardware: 'LEGACY_HARDWARE',
  softwareBiometric: 'SOFTWARE_BIOMETRIC',
} as const);
export type AuthenticationSource = (typeof AuthenticationSource)[keyof typeof AuthenticationSource];

export const BiometricType = Object.freeze({
  any: 'BIOMETRIC_ANY',
  fingerprint: 'BIOMETRIC_FINGERPRINT',
  face: 'BIOMETRIC_FACE',
  iris: 'BIOMETRIC_IRIS',
  voice: 'BIOMETRIC_VOICE',
  palmprint: 'BIOMETRIC_PALMPRINT',
  heartRate: 'BIOMETRIC_HEARTRATE',
  behavior: 'BIOMETRIC_BEHAVIOR',
} as const);
export type BiometricType = (typeof BiometricType)[keyof typeof BiometricType];

export const BiometricProviderType = Object.freeze({
  combined: 'COMBINED',
  hardware: 'HARDWARE',
  software: 'SOFTWARE',
} as const);
export type BiometricProviderType = (typeof BiometricProviderType)[keyof typeof BiometricProviderType];

export const BiometricApi = Object.freeze({
  auto: 'AUTO',
  biometric: 'BIOMETRIC_API',
  legacy: 'LEGACY_API',
} as const);
export type BiometricApi = (typeof BiometricApi)[keyof typeof BiometricApi];

export const BiometricConfirmation = Object.freeze({
  any: 'ANY',
  all: 'ALL',
} as const);
export type BiometricConfirmation = (typeof BiometricConfirmation)[keyof typeof BiometricConfirmation];

export const BiometricStrength = Object.freeze({
  compat: 'COMPAT',
  class2: 'CLASS_2',
  class3: 'CLASS_3',
} as const);
export type BiometricStrength = (typeof BiometricStrength)[keyof typeof BiometricStrength];

export const BehaviorAuthMode = Object.freeze({
  explicit: 'EXPLICIT',
  passive: 'PASSIVE',
} as const);
export type BehaviorAuthMode = (typeof BehaviorAuthMode)[keyof typeof BehaviorAuthMode];
