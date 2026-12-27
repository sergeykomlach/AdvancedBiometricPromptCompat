import React from 'react';
import TestRenderer, {act} from 'react-test-renderer';
import {DeviceEventEmitter, NativeModules, ScrollView} from 'react-native';
import type {Metrics, SafeAreaViewProps} from 'react-native-safe-area-context';
import {biometrics} from 'react-native-advanced-biometric-prompt';

// Observe what the dashboard receives without replacing the provider or computing insets in JS.
const mockMetrics = jest.fn();
jest.mock('react-native-safe-area-context', () => {
  const actual = jest.requireActual<typeof import('react-native-safe-area-context')>('react-native-safe-area-context');
  return {
    ...actual,
    SafeAreaView(props: SafeAreaViewProps) {
      mockMetrics({frame: actual.useSafeAreaFrame(), insets: actual.useSafeAreaInsets()});
      return <actual.SafeAreaView {...props} />;
    },
  };
});
jest.mock('react-native-advanced-biometric-prompt', () => ({
  AuthenticationSource: {unknown: 'UNKNOWN'},
  biometrics: {authenticate: jest.fn(), cancel: jest.fn()},
}));
const perform = jest.fn();
NativeModules.BiometricDemo = {perform};
const App = require('./App').default;

const portrait: Metrics = {
  frame: {x: 0, y: 0, width: 390, height: 844},
  insets: {top: 44, right: 0, bottom: 24, left: 0},
};
const actions = {setup: 'Dialog', signature: 'Sign', logs: 'Logs', scan: 'Scan', refresh: 'Refresh',
  pending: 'Please wait', cancel: 'Cancel'};

let tree: TestRenderer.ReactTestRenderer;

beforeEach(async () => {
  jest.clearAllMocks();
  perform.mockReset().mockResolvedValue(true);
  await act(async () => { tree = TestRenderer.create(<App />); });
});

afterEach(async () => {
  await act(async () => { tree.unmount(); });
});

function nativeView(name: string) {
  return tree.root.find(node => node.type === name);
}

function actionButton(scope: TestRenderer.ReactTestInstance, label: string) {
  return scope.find(node => node.props.accessibilityRole === 'button' &&
    typeof node.props.onPress === 'function' && node.findAllByProps({children: label}).length > 0);
}

// Exercise the real provider and view up to the native layout boundary.
async function updateSafeArea(metrics: Metrics) {
  await act(async () => {
    nativeView('RNCSafeAreaProvider').props.onInsetsChange({nativeEvent: metrics});
  });
  expect(mockMetrics).toHaveBeenLastCalledWith(metrics);
}

test('the scrollable dashboard keeps its last action across safe area changes', async () => {
  const landscape: Metrics = {
    frame: {x: 0, y: 0, width: 844, height: 390},
    insets: {top: 0, right: 48, bottom: 0, left: 32},
  };
  expect(perform).not.toHaveBeenCalled();
  await updateSafeArea(portrait);
  expect(perform).toHaveBeenCalledWith('state', '');
  await act(async () => {
    DeviceEventEmitter.emit('demoState', {
      actions, version: 1, device: 'Test device', message: '', result: '', pending: false,
      settings: [], requests: [],
    });
  });
  const scroll = tree.root.findByType(ScrollView);
  const pressScan = async () => {
    const safeView = nativeView('RNCSafeAreaView');
    expect(safeView.props.edges).toEqual({
      top: 'additive', right: 'additive', bottom: 'additive', left: 'additive',
    });
    expect(safeView.findByType(ScrollView)).toBe(scroll);
    expect(scroll.props.scrollEnabled).not.toBe(false);
    const scan = actionButton(scroll, actions.scan);
    expect(scan.props).toMatchObject({accessibilityState: {disabled: false}, disabled: false});
    const calls = perform.mock.calls.length;
    await act(async () => { scan.props.onPress(); });
    expect(perform).toHaveBeenCalledTimes(calls + 1);
    expect(perform).toHaveBeenLastCalledWith('scan', '');
  };
  await pressScan();
  await updateSafeArea(landscape);
  await pressScan();
  await updateSafeArea(portrait);
  await pressScan();
});

test('only one prompt, correct selectors, cancellation, enrollment and native crypto', async () => {
  const route = {api: 'AUTO', type: 'BIOMETRIC_FACE', provider: 'SOFTWARE', confirmation: 'ANY',
    allowDeviceCredential: false};
  let nativeCrypto = false;
  perform.mockImplementation(async (action: string) =>
    action === 'prepare' ? (nativeCrypto ? null : route) : true);
  let version = 1;
  const state = (checked: boolean, message = '') => DeviceEventEmitter.emit('demoState', {
    message, version, pending: false, result: '',
    settings: [{key: 'crypto', label: 'Crypto', checked}], device: 'Test device',
    actions,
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
  await updateSafeArea(portrait);
  await act(async () => { state(false); });
  const press = (label: string) => actionButton(tree.root, label).props.onPress();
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
  perform.mockImplementationOnce(() =>
    new Promise(resolve => { release = () => resolve(route); }));
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); });
  version++;
  await act(async () => { state(false); release(); });
  expect(biometrics.authenticate).toHaveBeenCalledTimes(2);
  await act(async () => { press('Dialog'); });
  expect(perform).toHaveBeenLastCalledWith('setup', '');
  // The native preference has changed but JS still displays the old switch.
  nativeCrypto = true;
  await act(async () => { press('AUTO/BIOMETRIC_FACE'); });
  expect(perform).toHaveBeenLastCalledWith('prepare', 'route1');
  expect(biometrics.authenticate).toHaveBeenCalledTimes(2);
  const checkbox = tree.root.findAllByProps({accessibilityRole: 'checkbox'})[0];
  const calls = perform.mock.calls.length;
  await act(async () => { checkbox.props.onPress(); press('AUTO/BIOMETRIC_FACE'); });
  expect(perform).toHaveBeenCalledTimes(calls + 1);
  expect(perform).toHaveBeenLastCalledWith('toggle', 'crypto');
});
