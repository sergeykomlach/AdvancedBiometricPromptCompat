import React from 'react';
import TestRenderer, {act} from 'react-test-renderer';
import {DeviceEventEmitter, NativeModules} from 'react-native';
import {biometrics} from 'react-native-advanced-biometric-prompt';

jest.mock('react-native-safe-area-context', () => require('react-native-safe-area-context/jest/mock').default);
jest.mock('react-native-advanced-biometric-prompt', () => ({
  AuthenticationSource: {unknown: 'UNKNOWN'},
  biometrics: {authenticate: jest.fn(), cancel: jest.fn()},
}));
NativeModules.BiometricDemo = {perform: jest.fn().mockResolvedValue(true)};
const App = require('./App').default;

test('only one prompt, correct selectors, cancellation, enrollment and native crypto', async () => {
  const route = {api: 'AUTO', type: 'BIOMETRIC_FACE', provider: 'SOFTWARE', confirmation: 'ANY',
    allowDeviceCredential: false};
  let nativeCrypto = false;
  NativeModules.BiometricDemo.perform.mockImplementation(async (action: string) =>
    action === 'prepare' ? (nativeCrypto ? null : route) : true);
  let version = 1;
  const state = (checked: boolean, message = '') => DeviceEventEmitter.emit('demoState', {
    message, version, pending: false, result: '',
    settings: [{key: 'crypto', label: 'Crypto', checked}], device: 'Test device',
    actions: {setup: 'Dialog', signature: 'Sign', logs: 'Logs', scan: 'Scan', refresh: 'Refresh',
      pending: 'Please wait', cancel: 'Cancel'},
    requests: [{...route, key: 'route1'}],
  });
  let settle: () => void;
  jest.mocked(biometrics.authenticate).mockImplementation(() => new Promise(resolve => {
    settle = () => resolve({status: 'canceled'});
  }));
  jest.mocked(biometrics.cancel).mockImplementation(async () => {
    settle();
    return {status: 'canceled'};
  });
  let tree!: TestRenderer.ReactTestRenderer;
  await act(async () => { tree = TestRenderer.create(<App />); });
  await act(async () => { state(false); });
  const press = (label: string) => {
    const button = tree.root.findAll(item => item.props.accessibilityRole === 'button' &&
      item.props.onPress && item.findAllByProps({children: label}).length > 0)[0];
    if (!button) throw Error('Missing ' + label);
    button.props.onPress();
  };
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); press('AUTO/BIOMETRIC_FACE'); });
  expect(biometrics.authenticate).toHaveBeenCalledTimes(1);
  expect(biometrics.authenticate).toHaveBeenCalledWith(route);
  await act(async () => { press('Cancel'); });
  expect(biometrics.cancel).toHaveBeenCalledTimes(1);
  jest.mocked(biometrics.authenticate).mockResolvedValueOnce({
    status: 'success', factors: [{type: 'BIOMETRIC_FACE', source: 'SOFTWARE_BIOMETRIC'}],
  });
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); });
  const announcement = () => tree.root.findAllByProps({accessibilityLiveRegion: 'polite'})[0].props.children;
  expect(announcement()).toBe('success · BIOMETRIC_FACE SOFTWARE_BIOMETRIC');
  version++;
  await act(async () => { state(false, 'Sensor disconnected'); });
  expect(announcement()).toBe('Sensor disconnected');
  version++;
  await act(async () => { state(false); });
  expect(announcement()).toBe('');
  let release!: () => void;
  NativeModules.BiometricDemo.perform.mockImplementationOnce(() =>
    new Promise(resolve => { release = () => resolve(route); }));
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); });
  version++;
  await act(async () => { state(false); release(); });
  expect(biometrics.authenticate).toHaveBeenCalledTimes(2);
  await act(async () => { press('Dialog'); });
  expect(NativeModules.BiometricDemo.perform).toHaveBeenLastCalledWith('setup', '');
  // The native preference has changed but JS still displays the old switch.
  nativeCrypto = true;
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); });
  expect(NativeModules.BiometricDemo.perform).toHaveBeenLastCalledWith('prepare', 'route1');
  expect(biometrics.authenticate).toHaveBeenCalledTimes(2);
  const checkbox = tree.root.findAllByProps({accessibilityRole: 'checkbox'})[0];
  const calls = NativeModules.BiometricDemo.perform.mock.calls.length;
  await act(async () => { checkbox.props.onPress(); press('AUTO/BIOMETRIC_FACE'); });
  expect(NativeModules.BiometricDemo.perform.mock.calls.length).toBe(calls + 1);
  expect(NativeModules.BiometricDemo.perform).toHaveBeenLastCalledWith('toggle', 'crypto');
  await act(async () => { tree.unmount(); });
});
