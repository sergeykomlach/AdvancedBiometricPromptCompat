# Advanced biometric prompt for React Native

Android preview for React Native 0.82+ with the New Architecture.
Follow [Android setup](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md) and use a matching Maven build
containing `biometric-bridge`. Rebuild the Android app for autolinking and Codegen.

```sh
npm install --install-links ../AdvancedBiometricPromptCompat/bindings/react-native
```

```ts
import {biometrics, BiometricType, BiometricProviderType}
  from 'react-native-advanced-biometric-prompt';

const result = await biometrics.authenticate();
if (result.status === 'success') {
  // Continue the current sign-in.
}

// Optional software face provider, after installing its Android module.
const face = await biometrics.authenticate({
  title: 'Verify your face',
  type: BiometricType.face,
  provider: BiometricProviderType.software,
});
```

Use `biometrics.capabilities()` for discovery and `biometrics.cancel()` to cancel.
`biometrics.enroll()` requires [native authorization](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#authorizing-enrollment).
An `enrolled` result only confirms setup. Handle rejected promises separately.
The original named functions, `Options` and `Result` remain available.

See [App.tsx](example/App.tsx) and the [runnable hosts](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#runnable-android-examples).
With TypeScript, React and React Native installed locally, run

```sh
npx tsc --strict --skipLibCheck --module commonjs --target es2020 --outDir build/js src/index.ts
npx tsc --strict --skipLibCheck --module commonjs --target es2020 --noEmit test/public-api.ts
node --test test/bridge.test.cjs test/selectors.test.cjs test/typed.test.cjs
```
