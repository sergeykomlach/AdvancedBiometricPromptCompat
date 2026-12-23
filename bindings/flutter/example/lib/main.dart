import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:material_ui/material_ui.dart';

void main() => runApp(const MaterialApp(home: Example()));

class Example extends StatefulWidget {
  const Example({super.key});
  @override
  State<Example> createState() => _ExampleState();
}

class _ExampleState extends State<Example> {
  String status = 'Ready';
  bool busy = false;

  Future<void> run(Future<BiometricResult> Function() action) async {
    setState(() {
      busy = true;
      status = 'Waiting for Android';
    });
    try {
      final result = await action();
      if (mounted) {
        setState(() {
          status = switch (result) {
            AuthenticationSuccess() => 'Authenticated',
            EnrollmentSuccess() => 'Enrollment complete',
            BiometricCapabilities(:final readyForUsage) =>
              readyForUsage ? 'Ready for authentication' : 'Not ready',
            BiometricState(status: BiometricStatus.authorizationRequired) =>
              'Verify your account before enrollment.',
            BiometricState(status: BiometricStatus.initializing) =>
              'Biometrics are starting. Check again shortly.',
            _ => result.status.name,
          };
        });
      }
    } catch (_) {
      if (mounted) setState(() => status = 'Unable to start');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    body: SafeArea(
      child: ListView(
        padding: const EdgeInsets.all(24),
        children: [
          Semantics(liveRegion: true, child: Text(status)),
          FilledButton(
            onPressed: busy
                ? null
                : () => run(
                    () => biometrics.authenticate(
                      const BiometricOptions(title: 'Sign in'),
                    ),
                  ),
            child: const Text('Authenticate'),
          ),
          OutlinedButton(
            onPressed: busy ? null : () => run(biometrics.capabilities),
            child: const Text('Check availability'),
          ),
          OutlinedButton(
            onPressed: busy ? null : () => run(biometrics.enroll),
            child: const Text('Set up biometrics'),
          ),
          TextButton(
            onPressed: busy
                ? () async {
                    try {
                      await biometrics.cancel();
                    } catch (_) {
                      if (mounted) setState(() => status = 'Cannot cancel');
                    }
                  }
                : null,
            child: const Text('Cancel'),
          ),
        ],
      ),
    ),
  );
}
