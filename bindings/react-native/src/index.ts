import Native, {type Options, type Result} from './NativeAdvancedBiometric';
import {decode, type BiometricOptions} from './typed';
import {decodeEvidence} from './evidence';
export {BehaviorVerdict, BehaviorRisk, FingerSuitability, type BehaviorEvidence} from './evidence';

export type {Options, Result};
export type {BiometricOptions, BiometricFactor, BiometricResult, AuthenticationResult,
  EnrollmentResult, CapabilitiesResult, CancelResult} from './typed';
export * from './selectors';

async function invoke(method: string, options: Options = {}): Promise<Result> {
  const result = await Native.call(method, options);
  if (typeof result?.status !== 'string') throw new Error('Invalid biometric response');
  return result;
}

export const authenticate = (options?: Options) => invoke('authenticate', options);
/** For hosts that already verified the account before requesting enrollment. */
export const setup = (options?: Options) => invoke('setup', options);
/** Requires a fresh approval from the Android BiometricEnrollmentAuthorizer. */
export const setupAuthorized = (options?: Options) => invoke('setupAuthorized', options);
export const capabilities = (options?: Options) => invoke('capabilities', options);
export const cancel = () => invoke('cancel');

/** Typed facade over the same TurboModule. Enrollment requires native authorization. */
export const biometrics = Object.freeze({
  takeChallengeEvidence: async () => decodeEvidence(await invoke('takeChallengeEvidence'), false),
  takeContinuousEvidence: async () => decodeEvidence(await invoke('takeContinuousEvidence'), true),
  authenticate: async (options?: BiometricOptions) => decode(await authenticate(options), 'authenticate'),
  enroll: async (options?: BiometricOptions) => decode(await setupAuthorized(options), 'enroll'),
  capabilities: async (options?: BiometricOptions) => decode(await capabilities(options), 'capabilities'),
  cancel: async () => decode(await cancel(), 'cancel'),
});
