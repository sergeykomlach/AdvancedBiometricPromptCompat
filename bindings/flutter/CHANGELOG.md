## 0.1.0-rc.1

* Resolve biometric-bridge 2.4.rc-57 by default and support a matching Android version override.
* Select optional Android providers with advancedBiometricProviders. Vendor SDKs remain separate.

* Add typed Android authentication, capabilities and cancellation alongside the original API.
* Distinguish enrollment from authentication and require native authorization for typed enrollment.
* Support all Android provider selectors and keep defaults in the native library.
