import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mobile/main.dart';
import 'package:mobile/settings_probe_panel.dart';

void main() {
  testWidgets('Sahaj entry screen displays its name and introduction', (
    tester,
  ) async {
    await tester.pumpWidget(const SahajApp());

    expect(find.text('Sahaj'), findsOneWidget);
    expect(
      find.text('A little help finding your way around your phone.'),
      findsOneWidget,
    );
  });

  testWidgets('Settings test waits for permissions and an explicit start', (
    tester,
  ) async {
    const channel = MethodChannel('com.sahaj.mobile/settings_probe');
    final calls = <String>[];
    var authorized = false;
    var active = false;
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'start') active = true;
      if (call.method == 'stop') active = false;
      if (call.method != 'status') return null;
      return {
        'supported': true,
        'accessibility': authorized,
        'microphonePermission': authorized,
        'notifications': authorized,
        'active': active,
        'ready': active,
        'message': 'Test status',
        'inspections': 12,
        'audioFrames': 640,
        'changeDetected': true,
      };
    });
    try {
      await tester.pumpWidget(
        const MaterialApp(home: Scaffold(body: SettingsProbePanel())),
      );
      await tester.pump();
      final start = find.widgetWithText(FilledButton, 'Start test');
      expect(tester.widget<FilledButton>(start).onPressed == null, true);
      expect(calls, ['status']);

      authorized = true;
      await tester.pump(const Duration(milliseconds: 500));
      await tester.pump();
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(calls.where((method) => method == 'start').length, 1);
      expect(find.text('Open Display Settings'), findsOneWidget);

      await tester.tap(find.text('Stop'));
      await tester.pumpAndSettle();
      expect(calls.where((method) => method == 'stop').length, 1);
      expect(start, findsOneWidget);

      await tester.tap(start);
      await tester.pumpAndSettle();
      active = false; // The notification ended the session outside Flutter.
      await tester.pump(const Duration(milliseconds: 500));
      await tester.pump();
      expect(start, findsOneWidget);
      expect(find.text('Stop'), findsNothing);
      expect(find.text('Settings tree inspections  12'), findsOneWidget);
      expect(find.text('Microphone audio frames  640'), findsOneWidget);
      expect(find.text('Font size change detected  Yes'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
      messenger.setMockMethodCallHandler(channel, null);
    }
  });
}
