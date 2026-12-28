# Advanced biometric prompt for React Native

Android only, React Native 0.82+ with the New Architecture. Rebuild the Android
app for autolinking and Codegen. Choose one install method.

```sh
# Local preview
npm install --install-links ../AdvancedBiometricPromptCompat/bindings/react-native

# Once available on npm
npm install react-native-advanced-biometric-prompt@0.1.0-rc.1
```

Android API 24+, Java 17 and compile SDK 36.1 are required. Configure `google()`
and `mavenCentral()`. The package automatically resolves
`dev.skomlach:biometric-bridge:2.4.rc-57`. Until the Maven release, use
[local Android artifacts](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#resolving-android-libraries).

All optional providers are off by default. For the software face example add
`advancedBiometricProviders=face` to `android/gradle.properties` and rebuild.
Other keys are `voice`, `behavior` (experimental, supplemental only), `sherpa`
and `zkfinger`. Combine keys with commas. The last two require separate vendor
runtimes. See [provider setup](https://github.com/sergeykomlach/AdvancedBiometricPromptCompat/blob/main/bindings/README.md#optional-android-providers).
Set `advancedBiometricVersion` only to override the default for all Android artifacts.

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
