import React, {useState} from 'react';
import {Button, ScrollView, Text} from 'react-native';
import {biometrics, type BiometricResult} from 'react-native-advanced-biometric-prompt';

export default function App() {
  const [status, setStatus] = useState('Ready');
  const [busy, setBusy] = useState(false);

  async function run(action: () => Promise<BiometricResult>) {
    setBusy(true);
    setStatus('Waiting for Android');
    try {
      const result = await action();
      switch (result.status) {
        case 'success':
          setStatus('Authenticated');
          break;
        case 'enrolled':
          setStatus('Enrollment complete');
          break;
        case 'capabilities':
          setStatus(result.readyForUsage ? 'Ready for authentication' : 'Not ready');
          break;
        case 'authorizationRequired':
          setStatus('Verify your account before enrollment.');
          break;
        case 'initializing':
          setStatus('Biometrics are starting. Check again shortly.');
          break;
        default:
          setStatus(result.status);
      }
    } catch {
      setStatus('Unable to start');
    } finally {
      setBusy(false);
    }
  }

  return (
    <ScrollView contentContainerStyle={{padding: 32, gap: 16}}>
      <Text accessibilityLiveRegion="polite">{status}</Text>
      <Button title="Authenticate" disabled={busy}
        onPress={() => run(() => biometrics.authenticate({title: 'Sign in'}))} />
      <Button title="Check availability" disabled={busy} onPress={() => run(biometrics.capabilities)} />
      <Button title="Set up biometrics" disabled={busy} onPress={() => run(biometrics.enroll)} />
      <Button title="Cancel" disabled={!busy}
        onPress={() => biometrics.cancel().catch(() => setStatus('Cannot cancel'))} />
    </ScrollView>
  );
}
