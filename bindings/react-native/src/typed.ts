import type {Options, Result} from './NativeAdvancedBiometric';
import {
  AuthenticationSource, BiometricType, type BiometricProviderType, type BiometricApi, type BiometricStrength,
  type BehaviorAuthMode, type BiometricConfirmation,
} from './selectors';

type Selectors = {
  type?: BiometricType;
  provider?: BiometricProviderType;
  api?: BiometricApi;
  strength?: BiometricStrength;
  behaviorMode?: BehaviorAuthMode;
  confirmation?: BiometricConfirmation;
};

export type BiometricOptions = Omit<Options, keyof Selectors> & Selectors;
export type BiometricFactor = {type?: BiometricType; reason?: string; source?: AuthenticationSource};

type Failure = {
  status: 'error' | 'canceled' | 'busy' | 'initializing' | 'authorizationRequired'
    | 'hostUnavailable' | 'unsupportedHost' | 'detached' | 'invalidRequest' | 'timeout';
  factors?: readonly BiometricFactor[];
};
type Fallback = {status: 'fallback'; index: number};
type Success = {status: 'success'; factors: readonly BiometricFactor[]};
export type AuthenticationResult = Failure | Fallback | Success;
export type EnrollmentResult = Failure | Fallback | {
  status: 'enrolled'; factors: readonly BiometricFactor[];
};
export type CapabilitiesResult = Failure | {
  status: 'capabilities'; available: boolean; readyForUsage: boolean;
  readyForEnroll: boolean; routes: readonly string[];
};
export type CancelResult = Failure | {status: 'idle'};
export type BiometricResult = AuthenticationResult | EnrollmentResult | CapabilitiesResult | CancelResult;

function invalid(): never {
  throw new Error('Invalid biometric response');
}

const sources = new Set<string>(Object.values(AuthenticationSource));
const modalities = new Set<string>(Object.values(BiometricType));

function validFactor(value: BiometricFactor): boolean {
  return value != null && typeof value === 'object' && !Array.isArray(value)
    && (value.type === undefined || modalities.has(value.type))
    && (value.source === undefined || sources.has(value.source))
    && (value.reason === undefined || typeof value.reason === 'string');
}

export function decode(result: Result, operation: 'authenticate'): AuthenticationResult;
export function decode(result: Result, operation: 'enroll'): EnrollmentResult;
export function decode(result: Result, operation: 'capabilities'): CapabilitiesResult;
export function decode(result: Result, operation: 'cancel'): CancelResult;
export function decode(result: Result, operation: string): BiometricResult {
  const {status, factors, index, available, readyForUsage, readyForEnroll, routes} = result;
  if (factors !== undefined && (!Array.isArray(factors) || !factors.every(validFactor))) invalid();
  const prompt = operation === 'authenticate' || operation === 'enroll';
  switch (status) {
    case 'success':
      if (!prompt || !factors?.length || factors.some(f => !f.type || f.reason !== undefined)) invalid();
      return {status: operation === 'enroll' ? 'enrolled' : 'success',
        factors: factors as readonly BiometricFactor[]};
    case 'fallback':
      if (!prompt || typeof index !== 'number' || !Number.isInteger(index) || index < 0 || index >= 4) invalid();
      return {status, index};
    case 'capabilities':
      if (operation !== 'capabilities' || typeof available !== 'boolean' ||
          typeof readyForUsage !== 'boolean' || typeof readyForEnroll !== 'boolean' ||
          !Array.isArray(routes) || routes.some(route => typeof route !== 'string')) invalid();
      return {status, available, readyForUsage, readyForEnroll, routes};
    case 'idle':
      if (operation !== 'cancel') invalid();
      return {status};
    case 'error': case 'canceled': case 'busy': case 'initializing': case 'authorizationRequired':
    case 'hostUnavailable': case 'unsupportedHost': case 'detached': case 'invalidRequest': case 'timeout':
      return factors ? {status, factors: factors as readonly BiometricFactor[]} : {status};
    default:
      return invalid();
  }
}
