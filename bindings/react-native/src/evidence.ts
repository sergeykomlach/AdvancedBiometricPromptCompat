import type {Result} from './NativeAdvancedBiometric';

export const BehaviorVerdict = Object.freeze({
  recognized: 'RECOGNIZED', insufficientData: 'INSUFFICIENT_DATA', rejected: 'REJECTED',
} as const);
export const BehaviorRisk = Object.freeze({
  low: 'LOW', uncertain: 'UNCERTAIN', elevated: 'ELEVATED',
} as const);
export const FingerSuitability = Object.freeze({
  repeatable: 'REPEATABLE', unstable: 'UNSTABLE', insufficientData: 'INSUFFICIENT_DATA',
} as const);
type Value<T> = T[keyof T];

/** Supplemental only. Never grants access or extends a session. */
export type BehaviorEvidence = Readonly<{
  verdict: Value<typeof BehaviorVerdict>;
  risk?: Value<typeof BehaviorRisk>;
  imitationRisk?: Value<typeof BehaviorRisk>;
  suitability?: Value<typeof FingerSuitability>;
  quality?: 'NONE';
}>;

export function decodeEvidence(raw: Result, continuous: boolean): BehaviorEvidence | null {
  if (['unavailable', 'unsupportedHost', 'hostUnavailable', 'detached', 'canceled', 'busy'].includes(raw.status))
    return null;
  const {verdict, risk, imitationRisk, suitability, quality} = raw;
  const valid = (v: unknown, choices: Record<string, string>) =>
    typeof v === 'string' && Object.values(choices).includes(v);
  if (raw.status !== 'evidence' || !valid(verdict, BehaviorVerdict) ||
      (risk != null && !valid(risk, BehaviorRisk)) ||
      (continuous ? quality != null || imitationRisk != null || suitability != null : quality !== 'NONE') ||
      (imitationRisk != null && !valid(imitationRisk, BehaviorRisk)) ||
      (suitability != null && !valid(suitability, FingerSuitability))) {
    throw new Error('Invalid biometric response');
  }
  return Object.freeze({verdict, risk: risk ?? undefined, imitationRisk: imitationRisk ?? undefined,
    suitability: suitability ?? undefined, quality: quality ?? undefined}) as BehaviorEvidence;
}
