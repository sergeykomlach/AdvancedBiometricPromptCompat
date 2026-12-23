import React, {useEffect} from 'react';
import {Text, View} from 'react-native';
import {BiometricType, BiometricProviderType, biometrics, capabilities, type Result} from 'react-native-advanced-biometric-prompt';

const delay = (n: number) => new Promise<void>(resolve => setTimeout(() => resolve(), n));
const log = (name: string, r: Result) => console.log('ABPCQA '+name+' '+JSON.stringify({...r, factors: undefined}));
async function verify() {
  log('denial', await biometrics.enroll());
  log('invalid', await capabilities({type: 'UNKNOWN'}));
  let result = await biometrics.capabilities();
  for (let i = 0; i < 30 && result.status === 'initializing'; ++i) {
    await delay(500);
    result = await biometrics.capabilities();
  }
  log('defaults', result);
  for (const type of Object.values(BiometricType)) {
    for (const provider of Object.values(BiometricProviderType)) {
      log(type+'-'+provider, await biometrics.capabilities({type, provider}));
    }
  }
  log('idle', await biometrics.cancel());
  const auth = biometrics.authenticate({type: BiometricType.fingerprint, provider: BiometricProviderType.hardware, title: 'Integration check'});
  await delay(1200);
  log('concurrent', await biometrics.capabilities());
  log('cancel', await biometrics.cancel());
  log('auth', await auth);
  log('done', await biometrics.capabilities());
}
export default function App() {
  useEffect(() => { verify().catch(e => console.log('ABPCQA FAIL '+e.name)); }, []);
  return <View style={{padding:48}}><Text>Biometric integration check</Text></View>;
}
