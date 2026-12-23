import React, {useEffect, useRef, useState} from 'react';
import {
  DeviceEventEmitter, NativeModules, Pressable, ScrollView, StatusBar,
  StyleSheet, Text, View, useColorScheme,
} from 'react-native';
import {SafeAreaProvider, SafeAreaView} from 'react-native-safe-area-context';
import {AuthenticationSource, biometrics, type BiometricOptions} from 'react-native-advanced-biometric-prompt';

type Request = Pick<BiometricOptions, 'api' | 'type'> & {key: string};
type Model = {
  device: string;
  version: number;
  message: string;
  pending: boolean;
  result: string;
  settings: {key: string; label: string; checked: boolean}[];
  requests: Request[];
  actions: Record<'signature' | 'setup' | 'scan' | 'logs' | 'refresh' | 'pending' | 'cancel', string>;
};

const demo: {
  perform(action: 'prepare', key: string): Promise<BiometricOptions | null>;
  perform(action: string, value: string): Promise<boolean>;
} = NativeModules.BiometricDemo;

function Dashboard() {
  const dark = useColorScheme() === 'dark';
  const colors = dark
    ? {page: '#15121D', ink: '#F7F1FF', primary: '#D0BCFF', onPrimary: '#32125C', surface: '#2B2538'}
    : {page: '#FCF9FF', ink: '#231F2C', primary: '#6200EE', onPrimary: '#FFFFFF', surface: '#EFE8FA'};
  const [model, setModel] = useState<Model>();
  const latestVersion = useRef<number | undefined>(undefined);
  const [notice, setNotice] = useState<{version?: number; text: string}>();
  const status = notice?.version === model?.version ? notice?.text : '';
  function setStatus(text: string) {
    // This render owns the operation, including its late completion.
    setNotice({version: model?.version, text});
  }
  const [running, setRunning] = useState(false);
  const inFlight = useRef(false);
  const mounted = useRef(false);
  const authenticating = useRef(false);
  const [waiting, setWaiting] = useState(false);
  const disabled = waiting || running || !!model?.pending;

  async function perform(action: string, value = '') {
    if (inFlight.current) return;
    inFlight.current = true;
    setWaiting(true);
    setStatus('');
    try {
      if (!await demo.perform(action, value)) throw new Error();
    } catch {
      if (mounted.current) setStatus('Action unavailable. Try again.');
    } finally {
      inFlight.current = false;
      if (mounted.current) setWaiting(false);
    }
  }

  useEffect(() => {
    mounted.current = true;
    const subscription = DeviceEventEmitter.addListener('demoState', (next: Model) => {
      latestVersion.current = next.version;
      setModel(next);
    });
    void perform('state');
    return () => {
      mounted.current = false;
      subscription.remove();
      if (authenticating.current) void biometrics.cancel().catch(() => {});
    };
  }, []);

  async function authenticate({key}: Request) {
    if (inFlight.current || model?.pending) return;
    inFlight.current = true;
    setStatus('');
    setWaiting(true);
    try {
      const options = await demo.perform('prepare', key);
      if (!options || !mounted.current || latestVersion.current !== model?.version) return;
      authenticating.current = true;
      setRunning(true);
      const result = await biometrics.authenticate(options);
      const detail = 'factors' in result ? result.factors?.map(f => [
        f.type, f.reason, result.status === 'success' ? f.source ?? AuthenticationSource.unknown : undefined,
      ].filter(Boolean).join(' ')).join(', ') : '';
      if (mounted.current) setStatus([result.status, detail].filter(Boolean).join(' · '));
    } catch {
      if (mounted.current) setStatus('Authentication unavailable. Try again.');
    } finally {
      inFlight.current = false;
      authenticating.current = false;
      if (mounted.current) {
        setRunning(false);
        setWaiting(false);
      }
    }
  }

  function button(label: string, action: () => void, primary = false, key = label, cancel = false) {
    const blocked = disabled && !cancel;
    return (
      <Pressable key={key} accessibilityRole="button" disabled={blocked}
        accessibilityState={{disabled: blocked}} onPress={action}
        style={({pressed}) => [styles.button, {
          backgroundColor: primary ? colors.primary : colors.surface,
          opacity: blocked ? 0.5 : pressed ? 0.7 : 1,
        }]}>
        <Text style={[styles.label, {color: primary ? colors.onPrimary : colors.ink}]}>{label}</Text>
      </Pressable>
    );
  }

  return (
    <SafeAreaView style={[styles.page, {backgroundColor: colors.page}]}>
      <StatusBar barStyle={dark ? 'light-content' : 'dark-content'} />
      <ScrollView contentContainerStyle={styles.content}>
        <Text accessibilityRole="header" style={[styles.title, {color: colors.ink}]}>Biometric · React Native</Text>
        <Text style={{color: colors.ink}}>{model?.device}</Text>
        {model?.settings.map(({key, label, checked}) => (
          <Pressable key={key} accessibilityRole="checkbox" accessibilityLabel={label}
            accessibilityState={{checked, disabled}} disabled={disabled}
            onPress={() => perform('toggle', key)} style={styles.row}>
            <View style={[styles.box, {borderColor: colors.primary, backgroundColor: checked ? colors.primary : colors.page}]}>
              {checked && <Text allowFontScaling={false} style={{color: colors.onPrimary}}>✓</Text>}
            </View>
            <Text style={[styles.setting, {color: colors.ink}]}>{label}</Text>
          </Pressable>
        ))}
        <Text accessibilityLiveRegion="polite" style={[styles.label, {color: colors.ink}]}>
          {disabled && model ? model.actions.pending : model?.message || status || model?.result || (!model ? 'Loading…' : '')}
        </Text>
        {running && model && button(model.actions.cancel, () => {
          void biometrics.cancel().catch(() => setStatus('Cancellation unavailable'));
        }, false, 'cancel', true)}
        {model ? <>
          {button(model.actions.signature, () => perform('signature'))}
          {button(model.actions.setup, () => perform('setup'))}
          {model.requests.map(route => button(
            route.api + '/' + route.type, () => authenticate(route), true, route.key,
          ))}
          {button(model.actions.refresh, () => perform('refresh'))}
          {button(model.actions.logs, () => perform('logs'))}
          {button(model.actions.scan, () => perform('scan'))}
        </> : button('Retry', () => perform('state'))}
      </ScrollView>
    </SafeAreaView>
  );
}

export default function App() {
  return <SafeAreaProvider><Dashboard /></SafeAreaProvider>;
}

const styles = StyleSheet.create({
  page: {flex: 1},
  content: {width: '100%', maxWidth: 640, alignSelf: 'center', padding: 16, gap: 6},
  title: {fontSize: 23, fontWeight: '700', marginVertical: 8},
  label: {fontSize: 15, fontWeight: '600', textAlign: 'center'},
  setting: {fontSize: 16, flex: 1},
  row: {minHeight: 48, flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 8},
  box: {width: 22, height: 22, alignItems: 'center', justifyContent: 'center', borderRadius: 4, borderWidth: 2},
  button: {minHeight: 48, padding: 12, justifyContent: 'center', borderRadius: 16},
});
