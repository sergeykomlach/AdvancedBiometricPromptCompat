const {test} = require('node:test');
const assert = require('node:assert/strict');

const native = require.resolve('../build/js/NativeAdvancedBiometric.js');
const calls = [];
require.cache[native] = {
  exports: {default: {call(method, options) {
    calls.push({method, options});
    return {status: 'canceled'};
  }}},
};
const api = require('../build/js/index.js');

test('public constants keep the Android wire format', async () => {
  await api.authenticate({
    type: api.BiometricType.face,
    provider: api.BiometricProviderType.software,
    api: api.BiometricApi.legacy,
    confirmation: api.BiometricConfirmation.all,
    strength: api.BiometricStrength.compat,
    behaviorMode: api.BehaviorAuthMode.passive,
  });
  assert.deepEqual(calls.pop(), {method: 'authenticate', options: {
    type: 'BIOMETRIC_FACE', provider: 'SOFTWARE', api: 'LEGACY_API',
    confirmation: 'ALL', strength: 'COMPAT', behaviorMode: 'PASSIVE',
  }});
});

test('default and partial requests leave selection to Android', async () => {
  await api.authenticate();
  await api.capabilities({type: api.BiometricType.fingerprint});
  assert.deepEqual(calls, [
    {method: 'authenticate', options: {}},
    {method: 'capabilities', options: {type: 'BIOMETRIC_FINGERPRINT'}},
  ]);
});
