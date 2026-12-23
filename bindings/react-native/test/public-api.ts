import {authenticate, biometrics, BiometricType, BiometricProviderType} from '../src';

export async function consumer(legacyType: string) {
  await authenticate({type: legacyType});
  const result = await biometrics.authenticate({
    type: BiometricType.face, provider: BiometricProviderType.software,
  });
  if (result.status === 'success') result.factors.map(factor => factor.type);
  // @ts-expect-error provider values are not modalities
  await biometrics.authenticate({type: BiometricProviderType.hardware});
  // @ts-expect-error typed options reject unknown selectors
  await biometrics.capabilities({provider: 'typo'});
  const enrollment = await biometrics.enroll();
  // @ts-expect-error an enrollment cannot be an authentication success
  if (enrollment.status === 'success') throw new Error();
}
