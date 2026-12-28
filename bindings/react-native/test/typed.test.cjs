const {test} = require('node:test');
const assert = require('node:assert/strict');
const calls = [];
let result;
const native = require.resolve('../build/js/NativeAdvancedBiometric.js');
require.cache[native] = {exports: {default: {call(method, options) {
  calls.push({method, options});
  return result;
}}}};
const {biometrics, BiometricType, BiometricProviderType} = require('../build/js/index.js');

test('evidence cannot be promoted to authentication or supplied by JS', async () => {
  const {BehaviorVerdict} = require('../build/js/index.js');
  result = {status: 'evidence', verdict: 'REJECTED', risk: 'LOW'};
  assert.equal((await biometrics.takeContinuousEvidence()).verdict, BehaviorVerdict.rejected);
  assert.deepEqual(calls.pop(), {method: 'takeContinuousEvidence', options: {}});
  result.quality = 'NONE';
  await assert.rejects(biometrics.takeContinuousEvidence());
  assert.equal((await biometrics.takeChallengeEvidence()).quality, 'NONE');
  result.verdict = 'SUCCESS';
  await assert.rejects(biometrics.takeChallengeEvidence());
  result = {status: 'unavailable'};
  assert.equal(await biometrics.takeContinuousEvidence(), null);
  calls.length = 0;
});

test('success and enrollment are distinct, defaults and approval stay native', async () => {
  result = {status: 'success', factors: [{type: 'BIOMETRIC_FACE'}]};
  assert.deepEqual(await biometrics.authenticate(), result);
  assert.deepEqual(calls.pop(), {method: 'authenticate', options: {}});
  const options = {type: BiometricType.face, provider: BiometricProviderType.software,
    confirmationRequired: false};
  assert.deepEqual(await biometrics.enroll(options), {...result, status: 'enrolled'});
  assert.deepEqual(calls.pop(), {method: 'setupAuthorized', options});
  result = {status: 'authorizationRequired'};
  assert.deepEqual(await biometrics.enroll(), result);
  assert.deepEqual(calls.splice(0), [{method: 'setupAuthorized', options: {}}]);
});

test('credential origin survives decoding and malformed origins fail closed', async () => {
  const {AuthenticationSource} = require('../build/js/index.js');
  result = {status: 'success', factors: [{type: 'BIOMETRIC_ANY', source: 'DEVICE_CREDENTIAL'}]};
  const auth = await biometrics.authenticate();
  assert.equal(auth.factors[0].source, AuthenticationSource.deviceCredential);
  result.factors[0].source = 'FORGED';
  await assert.rejects(biometrics.authenticate(), /Invalid biometric response/);
});

test('capabilities and cancellation validate their own response shapes', async () => {
  result = {status: 'capabilities', available: true, readyForUsage: false,
    readyForEnroll: true, routes: ['LEGACY']};
  assert.deepEqual(await biometrics.capabilities(), result);
  result = {status: 'fallback', index: 1};
  assert.deepEqual(await biometrics.authenticate(), result);
  result = {status: 'idle'};
  assert.deepEqual(await biometrics.cancel(), result);
  result = {status: 'success', factors: [{type: 'BIOMETRIC_FACE'}]};
  await assert.rejects(biometrics.cancel(), /Invalid biometric/);
  await assert.rejects(biometrics.capabilities(), /Invalid biometric/);
  result = {status: 'capabilities', readyForUsage: 'false'};
  await assert.rejects(biometrics.capabilities(), /Invalid biometric/);
});

test('unknown and malformed results never authorize', async () => {
  for (result of [{status: 'success'}, {status: 'success', factors: []},
    {status: 'success', factors: [null]}, {status: 'fallback', index: -1},
    {status: 'enrolled'}, {status: 'unknown'}, {status: 'idle'},
    {status: 'success', factors: [{type: 'BIOMETRIC_FACE', reason: 'TIMEOUT'}]},
    {status: 'success', factors: [{}]}, {status: 'success', factors: [{type: 'bad'}]}]) {
    await assert.rejects(biometrics.authenticate(), /Invalid biometric/);
  }
});
