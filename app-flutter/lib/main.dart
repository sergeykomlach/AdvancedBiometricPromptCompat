import 'dart:async';

import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

void main() => runApp(const DemoApp());

class DemoApp extends StatelessWidget {
  const DemoApp({super.key});

  @override
  Widget build(BuildContext context) {
    ThemeData theme(Brightness brightness) => ThemeData(
      colorScheme: ColorScheme.fromSeed(
        seedColor: const Color(0xff6200ee),
        brightness: brightness,
      ),
      filledButtonTheme: const FilledButtonThemeData(
        style: ButtonStyle(minimumSize: WidgetStatePropertyAll(Size(0, 48))),
      ),
    );
    return MaterialApp(
      title: 'Biometric · Flutter',
      theme: theme(MediaQuery.platformBrightnessOf(context)),
      home: const Dashboard(),
    );
  }
}

class Dashboard extends StatefulWidget {
  const Dashboard({super.key});

  @override
  State<Dashboard> createState() => _DashboardState();
}

class _DashboardState extends State<Dashboard> {
  static const demo = MethodChannel('biometric.demo');
  Map<Object?, Object?>? model;
  String status = '';
  int? statusVersion;
  bool running = false;
  bool waiting = false;
  bool _stateRequested = false;
  bool get disabled => waiting || running || model?['pending'] == true;

  @override
  void initState() {
    super.initState();
    demo.setMethodCallHandler((call) async {
      if (call.method == 'render' && mounted) {
        setState(() => model = call.arguments as Map<Object?, Object?>);
      }
    });
    // The first state request also creates the native dashboard and begins discovery.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      _stateRequested = true;
      unawaited(perform('state'));
    });
  }

  @override
  void dispose() {
    demo.setMethodCallHandler(null);
    if (running) unawaited(cancel());
    super.dispose();
  }

  Future<void> perform(String action, [String value = '']) async {
    if (disabled) return;
    setState(() {
      status = '';
      statusVersion = model?['version'] as int?;
      waiting = true;
    });
    try {
      if (await demo.invokeMethod<bool>(action, value) != true) {
        throw PlatformException(code: 'unavailable');
      }
    } on Exception {
      if (mounted) setState(() => status = 'Action unavailable. Try again.');
    } finally {
      if (mounted) setState(() => waiting = false);
    }
  }

  Future<void> cancel() async {
    try {
      await biometrics.cancel();
    } on Exception {
      if (mounted) setState(() => status = 'Cancellation unavailable');
    }
  }

  Future<void> authenticate(String key) async {
    if (disabled) return;
    setState(() {
      status = '';
      statusVersion = model?['version'] as int?;
      waiting = true;
    });
    try {
      final route = await demo.invokeMapMethod<String, Object?>('prepare', key);
      if (!mounted || route == null || statusVersion != model?['version']) {
        return;
      }
      setState(() => running = true);
      final options = BiometricOptions(
        type: BiometricModality.values.firstWhere(
          (v) => v.value == route['type'],
        ),
        api: BiometricApiMode.values.firstWhere((v) => v.value == route['api']),
        provider: BiometricProvider.values.firstWhere(
          (v) => v.value == route['provider'],
        ),
        confirmation: ConfirmationPolicy.values.firstWhere(
          (v) => v.value == route['confirmation'],
        ),
        allowDeviceCredential: route['allowDeviceCredential'] as bool,
        title: route['title'] as String,
        subtitle: route['subtitle'] as String,
        description: route['description'] as String,
      );
      final result = await biometrics.authenticate(options);
      final detail = result.factors
          .map(
            (factor) => [
              factor.type?.value,
              factor.reason,
              if (result is AuthenticationSuccess) factor.source.value,
            ].nonNulls.join(' '),
          )
          .join(', ');
      status = [result.status.name, if (detail.isNotEmpty) detail].join(' · ');
    } catch (_) {
      status = 'Authentication unavailable. Try again.';
    } finally {
      if (mounted) {
        setState(() {
          running = false;
          waiting = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final data = model;
    final settings = (data?['settings'] as List?)?.cast<Map>() ?? const [];
    final actions = data?['actions'] as Map?;
    final error = data?['message'] as String? ?? '';
    final message = disabled && actions != null
        ? actions['pending'] as String
        : error.isNotEmpty
        ? error
        : status.isNotEmpty && statusVersion == data?['version']
        ? status
        : data == null
        ? 'Loading…'
        : data['result'] as String;
    Widget action(String key) => FilledButton.tonal(
      onPressed: disabled ? null : () => perform(key),
      child: Text(actions![key] as String, textAlign: TextAlign.center),
    );

    return Scaffold(
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 640),
            child: ListView(
              padding: const EdgeInsets.all(16),
              children:
                  [
                        Semantics(
                          header: true,
                          child: Text(
                            'Biometric · Flutter',
                            style: Theme.of(context).textTheme.headlineSmall,
                          ),
                        ),
                        const SizedBox(height: 12),
                        if (data != null) Text(data['device'] as String),
                        for (final setting in settings)
                          CheckboxListTile(
                            key: ValueKey(setting['key']),
                            controlAffinity: ListTileControlAffinity.leading,
                            contentPadding: EdgeInsets.zero,
                            title: Text(setting['label'] as String),
                            value: setting['checked'] as bool,
                            onChanged: disabled
                                ? null
                                : (_) => perform(
                                    'toggle',
                                    setting['key'] as String,
                                  ),
                          ),
                        Semantics(
                          liveRegion: true,
                          child: Text(message, textAlign: TextAlign.center),
                        ),
                        if (running)
                          FilledButton.tonal(
                            onPressed: cancel,
                            child: Text(actions!['cancel'] as String),
                          ),
                        if (data == null) ...[
                          if (_stateRequested && !waiting)
                            FilledButton(
                              onPressed: () => perform('state'),
                              child: const Text('Retry'),
                            ),
                        ] else ...[
                          action('signature'),
                          action('setup'),
                          for (final route
                              in (data['requests'] as List).cast<Map>())
                            FilledButton(
                              key: ValueKey(route['key']),
                              onPressed: disabled
                                  ? null
                                  : () => authenticate(route['key'] as String),
                              child: Text(
                                "${route['api']}/${route['type']}",
                                textAlign: TextAlign.center,
                              ),
                            ),
                          action('refresh'),
                          action('logs'),
                          action('scan'),
                        ],
                      ]
                      .map(
                        (child) => Padding(
                          padding: const EdgeInsets.only(bottom: 6),
                          child: child,
                        ),
                      )
                      .toList(),
            ),
          ),
        ),
      ),
    );
  }
}
