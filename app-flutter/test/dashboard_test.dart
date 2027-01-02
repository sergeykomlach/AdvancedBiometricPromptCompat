import 'dart:async';

import 'package:advanced_biometric_prompt/advanced_biometric_prompt.dart';
import 'package:biometric_demo/main.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart' show Theme;

void main() {
  testWidgets('First frame precedes discovery and retry waits for a reply', (
    tester,
  ) async {
    const host = MethodChannel('biometric.demo');
    final messenger = tester.binding.defaultBinaryMessenger;
    final phases = <SchedulerPhase>[];
    final reply = Completer<bool>();
    messenger.setMockMethodCallHandler(host, (call) async {
      expect(call.method, 'state');
      phases.add(tester.binding.schedulerPhase);
      return phases.length == 1 ? reply.future : true;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(host, null));

    final dispatcher = tester.binding.platformDispatcher;
    addTearDown(dispatcher.clearPlatformBrightnessTestValue);
    dispatcher.platformBrightnessTestValue = Brightness.light;
    await tester.pumpWidget(const DemoApp());
    expect(phases, [SchedulerPhase.postFrameCallbacks]);
    expect(find.text('Loading…'), findsOneWidget);
    expect(find.text('Retry'), findsNothing);
    final loading = find.text('Loading…');
    expect(Theme.of(tester.element(loading)).brightness, Brightness.light);
    dispatcher.platformBrightnessTestValue = Brightness.dark;
    await tester.pumpAndSettle();
    expect(Theme.of(tester.element(loading)).brightness, Brightness.dark);
    expect(phases, hasLength(1));
    reply.complete(false);
    await tester.pumpAndSettle();
    expect(find.text('Action unavailable. Try again.'), findsOneWidget);
    await tester.tap(find.text('Retry'));
    await tester.pumpAndSettle();
    expect(phases, hasLength(2));
    // Acknowledgement without a render must not strand the user.
    expect(find.text('Retry'), findsOneWidget);
  });

  testWidgets(
    'Discovered request, cancellation and native crypto stay separate',
    (tester) async {
      const host = MethodChannel('biometric.demo');
      const plugin = MethodChannel('dev.skomlach.biometric/compat');
      final messenger = tester.binding.defaultBinaryMessenger;
      final calls = <MethodCall>[];
      var nativeCrypto = false;
      final toggle = Completer<bool>();
      final pending = Completer<Object?>();
      Completer<void>? preparing;
      messenger.setMockMethodCallHandler(host, (call) async {
        calls.add(call);
        if (call.method == 'toggle') return toggle.future;
        if (call.method == 'prepare') {
          if (preparing != null) await preparing.future;
          if (nativeCrypto) return null;
          return {
            'api': BiometricApi.auto,
            'type': BiometricType.face,
            'provider': BiometricProviderType.software,
            'confirmation': BiometricConfirmation.any,
            'allowDeviceCredential': false,
            'title': 'Demo',
            'subtitle': 'Test',
            'description': 'Face',
          };
        }
        return true;
      });
      messenger.setMockMethodCallHandler(plugin, (call) async {
        calls.add(call);
        if (call.method == 'authenticate') {
          if (!pending.isCompleted) return pending.future;
          return {
            'status': 'success',
            'factors': [
              {
                'type': BiometricType.face,
                'source': AuthenticationSource.softwareBiometric.value,
              },
            ],
          };
        }
        pending.complete({'status': 'canceled'});
        return {'status': 'canceled'};
      });
      await tester.pumpWidget(const DemoApp());

      var version = 1;
      Future<void> render(bool crypto, [String message = '']) async {
        final data = const StandardMethodCodec().encodeMethodCall(
          MethodCall('render', {
            'device': 'Test device',
            'message': message,
            'version': version,
            'pending': false,
            'result': '',
            'settings': [
              {'key': 'crypto', 'label': 'Crypto', 'checked': crypto},
            ],
            'requests': [
              {
                'key': 'route1',
                'api': BiometricApi.auto,
                'type': BiometricType.face,
              },
            ],
            'actions': {
              'setup': 'Dialog',
              'pending': 'Please wait',
              'cancel': 'Cancel',
              'signature': 'Sign',
              'refresh': 'Refresh',
              'logs': 'Logs',
              'scan': 'Scan',
            },
          }),
        );
        await messenger.handlePlatformMessage(
          host.name,
          data,
          (ByteData? _) {},
        );
        await tester.pumpAndSettle();
      }

      await render(false);
      final route = find.text('AUTO/BIOMETRIC_FACE');
      await tester.tap(route);
      await tester.pumpAndSettle();
      expect(calls.last.method, 'authenticate');
      expect(calls.last.arguments['provider'], 'SOFTWARE');
      expect(calls.last.arguments['allowDeviceCredential'], false);
      expect(calls.last.arguments.containsKey('key'), isFalse);
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
      expect(find.text('canceled'), findsOneWidget);
      await tester.tap(route);
      await tester.pumpAndSettle();
      const success = 'success · BIOMETRIC_FACE SOFTWARE_BIOMETRIC';
      expect(find.text(success), findsOneWidget);
      version++;
      await render(false, 'Sensor disconnected');
      expect(find.text('Sensor disconnected'), findsOneWidget);
      version++;
      await render(false);
      expect(find.text(success), findsNothing);
      preparing = Completer<void>();
      await tester.tap(route);
      await tester.pump();
      expect(calls.last.method, 'prepare');
      version++;
      await render(false);
      preparing.complete();
      await tester.pumpAndSettle();
      expect(calls.last.method, 'prepare');
      preparing = null;
      await tester.tap(find.text('Dialog'));
      expect(calls.last.method, 'setup');
      await tester.pumpAndSettle();
      expect(find.text('canceled'), findsNothing);
      await tester.tap(find.text('Crypto'));
      await tester.pump();
      await tester.tap(route);
      expect(calls.last.method, 'toggle');
      nativeCrypto = true;
      toggle.complete(true);
      await tester.pumpAndSettle();
      // Render still shows false, Android already owns the crypto operation.
      await tester.tap(route);
      await tester.pumpAndSettle();
      expect(calls.last.method, 'prepare');
      expect(calls.last.arguments, 'route1');
      expect(
        calls.where((call) => call.method == 'authenticate'),
        hasLength(2),
      );
    },
  );
}
