const {test} = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');

// Compile src to build/js first. Replace only the generated native boundary.
const native = require.resolve('../build/js/NativeAdvancedBiometric.js');
const calls = [];
require.cache[native] = {
  exports: {default: {call(method, options) {
    calls.push({method, options});
    if (method === 'setupAuthorized') return {status: 'authorizationRequired'};
    return options.title === 'invalid' ? null : {status: 'fallback', index: 2};
  }}},
};
const api = require(path.resolve(__dirname, '../build/js/index.js'));

test('preserves provider, fallback order, false and cancellation', async () => {
  const options = {type: 'BIOMETRIC_VOICE', provider: 'SOFTWARE',
    confirmationRequired: false, fallbacks: ['Login', 'PIN', 'Account']};
  assert.deepEqual(await api.authenticate(options), {status: 'fallback', index: 2});
  await api.setup(options);
  await api.capabilities();
  await api.cancel();
  assert.deepEqual(calls, [
    {method: 'authenticate', options}, {method: 'setup', options},
    {method: 'capabilities', options: {}}, {method: 'cancel', options: {}},
  ]);
});

test('secure enrollment preserves the selector and native denial', async () => {
  const options = {type: 'BIOMETRIC_FACE', provider: 'SOFTWARE'};
  const start = calls.length;
  assert.deepEqual(await api.setupAuthorized(options), {status: 'authorizationRequired'});
  assert.deepEqual(calls.slice(start), [{method: 'setupAuthorized', options}]);
});

test('invalid result fails closed', async () => {
  await assert.rejects(api.authenticate({title: 'invalid'}), /Invalid biometric response/);
});
