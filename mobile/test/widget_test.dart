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

  testWidgets(
    'Settings test waits for permissions and an explicit start',
    (tester) async {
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
        await tester.pumpWidget(const SahajApp());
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
    },
    variant: TargetPlatformVariant.only(TargetPlatform.android),
  );

  testWidgets(
    'Text-only press submits its native binding before Settings opens',
    (tester) async {
      const channel = MethodChannel('com.sahaj.mobile/settings_probe');
      const binding = {'session': 7, 'epoch': 1, 'turn_id': 2, 'stream_id': 3};
      var active = false;
      var ready = false;
      var opened = false;
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'startText':
            active = true;
            return null;
          case 'sampleBegin':
            return binding;
          case 'sampleEnd':
            expect(call.arguments, binding);
            ready = true;
            return null;
          case 'openDisplay':
            opened = true;
            return null;
          default:
            return {
              'supported': true,
              'accessibility': true,
              'microphonePermission': true,
              'notifications': true,
              'active': active,
              'ready': ready,
              'textOnly': active,
              'acceptsSample': active && !ready,
              'message': 'Test status',
              'inspections': 0,
              'audioFrames': 0,
            };
        }
      });
      try {
        await tester.pumpWidget(
          const MaterialApp(home: Scaffold(body: SettingsProbePanel())),
        );
        await tester.pump();
        await tester.tap(find.text('Start text-only test'));
        await tester.pumpAndSettle();
        final open = find.widgetWithText(FilledButton, 'Open Display Settings');
        expect(tester.widget<FilledButton>(open).onPressed, null);

        await tester.longPress(find.text('Hold, then release to submit'));
        await tester.pumpAndSettle();
        expect(tester.widget<FilledButton>(open).onPressed != null, true);
        expect(opened, false);
        await tester.tap(open);
        expect(opened, true);
      } finally {
        await tester.pumpWidget(const SizedBox.shrink());
        messenger.setMockMethodCallHandler(channel, null);
      }
    },
  );

  testWidgets(
    'Saaras press uses its binding and shows only native final text',
    (tester) async {
      const channel = MethodChannel('com.sahaj.mobile/settings_probe');
      const binding = {'session': 9, 'epoch': 1, 'turn_id': 7, 'stream_id': 7};
      var released = false;
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'voiceBegin':
            return binding;
          case 'voiceEnd':
            expect(call.arguments, binding);
            released = true;
            return null;
          default:
            return {
              'supported': true,
              'accessibility': true,
              'microphonePermission': true,
              'notifications': true,
              'active': true,
              'voiceMode': true,
              'acceptsVoice': true,
              'transcript': released ? 'Increase font size' : '',
              'message': 'Voice test',
              'inspections': 0,
              'audioFrames': 0,
            };
        }
      });
      try {
        await tester.pumpWidget(
          const MaterialApp(home: Scaffold(body: SettingsProbePanel())),
        );
        await tester.pump();
        expect(find.text('Increase font size'), findsNothing);
        await tester.longPress(
          find.text('Hold to talk. Release to transcribe.'),
        );
        await tester.pumpAndSettle();
        expect(released, true);
        expect(find.text('Increase font size'), findsOneWidget);
        expect(find.text('Open Display Settings'), findsNothing);
      } finally {
        await tester.pumpWidget(const SizedBox.shrink());
        messenger.setMockMethodCallHandler(channel, null);
      }
    },
  );

  testWidgets(
    'USB voice controls stay reachable with large text and keyboard',
    (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(360, 640);
      tester.platformDispatcher.textScaleFactorTestValue = 2;
      addTearDown(tester.view.reset);
      addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);

      const channel = MethodChannel('com.sahaj.mobile/settings_probe');
      const sampleToken = 'WidgetTestTokenOnly123456';
      final messenger = tester.binding.defaultBinaryMessenger;
      var active = false;
      var starts = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'startVoice':
            expect(call.arguments, {'token': sampleToken});
            starts++;
            active = true;
            return null;
          case 'status':
            return {
              'supported': true,
              'accessibility': true,
              'microphonePermission': true,
              'notifications': true,
              'active': active,
              'voiceMode': active,
              'acceptsVoice': active,
              'message': 'Test status',
              'inspections': 0,
              'audioFrames': 0,
            };
          default:
            fail('Unexpected native call ${call.method}');
        }
      });
      try {
        await tester.pumpWidget(const SahajApp());
        await tester.pump();

        final field = find.byType(TextField);
        await tester.ensureVisible(field);
        await tester.enterText(field, sampleToken);
        tester.view.viewInsets = const FakeViewPadding(bottom: 300);
        await tester.pumpAndSettle();
        expect(tester.testTextInput.isVisible, isTrue);

        await tester.pump(const Duration(milliseconds: 500));
        expect(tester.widget<TextField>(field).controller!.text, sampleToken);
        expect(starts, 0);

        final start = find.widgetWithText(
          OutlinedButton,
          'Start Saaras voice test',
        );
        await tester.ensureVisible(start);
        await tester.pumpAndSettle();
        expect(start.hitTestable(), findsOneWidget);
        await tester.tap(start);
        tester.view.resetViewInsets();
        await tester.pumpAndSettle();
        expect(starts, 1);

        final stop = find.widgetWithText(OutlinedButton, 'Stop');
        await tester.ensureVisible(stop);
        await tester.pumpAndSettle();
        expect(stop.hitTestable(), findsOneWidget);

        active = false; // The notification ended the session outside Flutter.
        await tester.pump(const Duration(milliseconds: 500));
        await tester.pumpAndSettle();
        expect(stop, findsNothing);
        expect(tester.widget<TextField>(field).controller!.text, isEmpty);
        expect(tester.takeException(), isNull);
      } finally {
        await tester.pumpWidget(const SizedBox.shrink());
        messenger.setMockMethodCallHandler(channel, null);
      }
    },
    variant: TargetPlatformVariant.only(TargetPlatform.android),
  );

  testWidgets(
    '105B guidance opens Settings only after the native goal is accepted',
    (tester) async {
      const channel = MethodChannel('com.sahaj.mobile/settings_probe');
      const sampleToken = 'WidgetTestTokenOnly123456';
      final messenger = tester.binding.defaultBinaryMessenger;
      var active = false;
      var goalAccepted = false;
      var opened = false;
      messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'startGuidance':
            expect(call.arguments, {'token': sampleToken});
            active = true;
            return null;
          case 'openDisplay':
            opened = true;
            return null;
          case 'status':
            return {
              'supported': true,
              'accessibility': true,
              'microphonePermission': true,
              'notifications': true,
              'active': active,
              'voiceMode': active,
              'guidanceMode': active,
              'acceptsVoice': active,
              'ready': goalAccepted,
              'message': 'Guidance test',
              'inspections': 0,
              'audioFrames': 0,
            };
          default:
            fail('Unexpected native call ${call.method}');
        }
      });
      try {
        await tester.pumpWidget(const SahajApp());
        await tester.pump();
        final field = find.byType(TextField);
        await tester.ensureVisible(field);
        await tester.enterText(field, sampleToken);
        final start = find.text('Start 105B guidance test');
        await tester.ensureVisible(start);
        await tester.pumpAndSettle();
        await tester.tap(start);
        await tester.pumpAndSettle();

        final open = find.widgetWithText(FilledButton, 'Open Display Settings');
        expect(tester.widget<FilledButton>(open).onPressed, isNull);
        expect(opened, isFalse);

        goalAccepted = true;
        await tester.pump(const Duration(milliseconds: 500));
        await tester.pumpAndSettle();
        expect(tester.widget<FilledButton>(open).onPressed, isNotNull);
        await tester.tap(open);
        expect(opened, isTrue);
      } finally {
        await tester.pumpWidget(const SizedBox.shrink());
        messenger.setMockMethodCallHandler(channel, null);
      }
    },
    variant: TargetPlatformVariant.only(TargetPlatform.android),
  );
}
