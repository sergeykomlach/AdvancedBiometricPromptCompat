// Supply one log per app, restricted to a single launch on the same device.
// Fixture: enrolled system fingerprint, no enrolled app-owned profiles.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const paths = process.argv.slice(2);
const vendor = paths[0] === '--vendor';
if (vendor) paths.shift();
assert.equal(paths.length, 2, 'Expected a Flutter and a React Native log');
const expected = ['BehaviorProvider', 'TensorFlowProvider', 'VoiceProvider'];
if (vendor) expected.push('SherpaOnnxProvider', 'ZkFingerProvider');

function read(path) {
  const log = readFileSync(path, 'utf8');
  assert.doesNotMatch(log, /ABPCQA (FAIL|provider-error)|FATAL EXCEPTION|Fatal signal/);
  assert.equal(log.match(/ABPCQA providers ([\w,]+)/)?.[1], expected.sort().join(','), 'Provider registration');
  if (vendor) {
    assert.match(log, /ABPCQA SpeakerEmbeddingExtractor=true/);
    assert.match(log, /ABPCQA FingerprintFactory=true/);
  }
  const results = {};
  for (const [, key, json] of log.matchAll(/ABPCQA (\S+) (\{.*\})/g)) {
    assert.ok(!Object.hasOwn(results, key), 'Duplicate callback ' + key);
    results[key] = JSON.parse(json);
  }
  for (const [key, status] of Object.entries({
    denial: 'authorizationRequired', invalid: 'invalidRequest', defaults: 'capabilities',
    idle: 'idle', concurrent: 'busy', cancel: 'canceled', auth: 'canceled', done: 'capabilities',
  })) assert.equal(results[key]?.status, status, key);
  for (const type of ['ANY', 'FINGERPRINT', 'FACE', 'IRIS', 'VOICE', 'PALMPRINT', 'HEARTRATE', 'BEHAVIOR']) {
    for (const provider of ['COMBINED', 'HARDWARE', 'SOFTWARE']) {
      const key = 'BIOMETRIC_' + type + '-' + provider;
      const result = results[key];
      assert.equal(result?.status, 'capabilities', key);
      if (provider === 'SOFTWARE') {
        assert.deepEqual(result.routes, ['LEGACY'], key);
        assert.equal(result.readyForUsage, false, key);
      }
    }
  }
  assert.equal(results['BIOMETRIC_FINGERPRINT-HARDWARE'].readyForUsage, true);
  return results;
}

assert.deepEqual(read(paths[0]), read(paths[1]));
console.log('Both hosts agree across 24 selectors, authorization, errors and cancellation.');
