import 'dart:async';

import 'package:flutter/foundation.dart' show kDebugMode;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

class SettingsProbePanel extends StatefulWidget {
  const SettingsProbePanel({super.key});

  @override
  State<SettingsProbePanel> createState() => _SettingsProbePanelState();
}

class _SettingsProbePanelState extends State<SettingsProbePanel>
    with WidgetsBindingObserver {
  static const _bridge = MethodChannel('com.sahaj.mobile/settings_probe');
  static const _hostedOrigin = String.fromEnvironment('SAHAJ_HOSTED_ORIGIN');
  Map<String, Object?>? _status;
  Timer? _poll;
  String? _error;
  bool _busy = false;
  bool _refreshing = false;
  Future<Map<String, Object?>?>? _heldSample;
  bool _heldVoice = false;
  bool _hosted = false;
  bool _v2 = false;
  final _voiceToken = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _startPolling();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _startPolling();
    } else {
      _poll?.cancel();
    }
  }

  void _startPolling() {
    _poll?.cancel();
    unawaited(_refresh());
    _poll = Timer.periodic(
      const Duration(milliseconds: 500),
      (_) => unawaited(_refresh()),
    );
  }

  Future<void> _refresh() async {
    if (_refreshing) return;
    _refreshing = true;
    try {
      final status = await _bridge.invokeMapMethod<String, Object?>('status');
      if (mounted) setState(() => _status = status);
    } on MissingPluginException {
      _poll?.cancel();
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    } finally {
      _refreshing = false;
    }
  }

  Future<void> _run(String method, [Object? arguments]) async {
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await _bridge.invokeMethod<void>(method, arguments);
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _refresh();
      }
    }
  }

  void _startVoiceTest(String method) {
    final token = _voiceToken.text.trim();
    _voiceToken.clear();
    unawaited(
      _run(method, {
        'token': token,
        'v2': _v2,
        if (method == 'startHostedGuidance') 'origin': _hostedOrigin,
      }),
    );
  }

  void _beginSample({bool voice = false}) {
    if (_heldSample != null) return;
    _heldVoice = voice;
    _heldSample = _beginPress(voice);
  }

  Future<Map<String, Object?>?> _beginPress(bool voice) async {
    try {
      final binding = await _bridge.invokeMapMethod<String, Object?>(
        voice ? 'voiceBegin' : 'sampleBegin',
      );
      if (mounted) await _refresh();
      return binding;
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
      return null;
    }
  }

  Future<void> _finishSample({required bool cancelled}) async {
    final held = _heldSample;
    if (held == null) return;
    final voice = _heldVoice;
    _heldSample = null;
    try {
      final binding = await held;
      if (binding != null) {
        final prefix = voice ? 'voice' : 'sample';
        await _bridge.invokeMethod<void>(
          '$prefix${cancelled ? 'Cancel' : 'End'}',
          binding,
        );
      }
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    }
    if (mounted) await _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _poll?.cancel();
    _voiceToken.dispose();
    unawaited(_finishSample(cancelled: true));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final status = _status;
    if (status == null) return const SizedBox.shrink();
    if (status['supported'] != true) {
      return const Text('The Settings test requires Android 8 or later.');
    }
    final active = status['active'] == true;
    final permissionsReady =
        status['microphonePermission'] == true &&
        status['notifications'] == true;
    final accessReady = status['accessibility'] == true;
    final canStart = !_busy && !active && permissionsReady && accessReady;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const SizedBox(height: 24),
        Text(
          'Settings feasibility test',
          style: Theme.of(context).textTheme.titleLarge,
        ),
        const Text(
          'Enable accessibility, microphone access and notifications. Start '
          'the test, open Display Settings and find Font size. Speak briefly '
          'and move the highlighted slider. Use Stop in the notification.',
        ),
        const SizedBox(height: 12),
        if (!accessReady)
          OutlinedButton(
            onPressed: _busy ? null : () => _run('accessibilitySettings'),
            child: const Text('Enable accessibility'),
          ),
        if (!permissionsReady)
          OutlinedButton(
            onPressed: _busy ? null : () => _run('requestPermissions'),
            child: const Text('Allow microphone and notifications'),
          ),
        if (!active)
          FilledButton(
            onPressed: canStart ? () => _run('start') : null,
            child: const Text('Start test'),
          ),
        if (!active)
          OutlinedButton(
            onPressed: canStart ? () => _run('startText') : null,
            child: const Text('Start text-only test'),
          ),
        if (!active) ...[
          const Text(
            'The voice test sends your held microphone input to Sarvam. '
            'The 105B test also sends the transcript and verified Font size '
            'data during the test. Use a sample request and avoid sensitive information.',
          ),
          if (_hostedOrigin.isNotEmpty)
            SwitchListTile(
              title: const Text('Hosted Wi-Fi'),
              subtitle: Text(_hosted ? _hostedOrigin : 'USB loopback'),
              value: _hosted,
              onChanged: _busy
                  ? null
                  : (value) => setState(() {
                      _voiceToken.clear();
                      _hosted = value;
                    }),
            ),
          if (kDebugMode)
            SwitchListTile(
              title: const Text('Assistance v2'),
              subtitle: const Text('Use synthetic requests only'),
              value: _v2,
              onChanged: _busy ? null : (value) => setState(() => _v2 = value),
            ),
          TextField(
            controller: _voiceToken,
            obscureText: true,
            autocorrect: false,
            enableSuggestions: false,
            decoration: InputDecoration(
              labelText: _hosted ? 'Hosted demo invite' : 'USB test token',
            ),
          ),
          if (!_hosted)
            OutlinedButton(
              onPressed: canStart ? () => _startVoiceTest('startVoice') : null,
              child: const Text('Start Saaras voice test'),
            ),
          OutlinedButton(
            onPressed: canStart
                ? () => _startVoiceTest(
                    _hosted ? 'startHostedGuidance' : 'startGuidance',
                  )
                : null,
            child: Text(
              _hosted
                  ? 'Start hosted Settings test'
                  : 'Start 105B guidance test',
            ),
          ),
        ],
        if (active) ...[
          if (status['acceptsVoice'] == true)
            Semantics(
              button: true,
              child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onLongPressStart: (_) => _beginSample(voice: true),
                onLongPressEnd: (_) =>
                    unawaited(_finishSample(cancelled: false)),
                onLongPressCancel: () =>
                    unawaited(_finishSample(cancelled: true)),
                child: const Padding(
                  padding: EdgeInsets.all(16),
                  child: Text('Hold to talk. Release to transcribe.'),
                ),
              ),
            ),
          if (status['acceptsSample'] == true) ...[
            const Text(
              'Sample command: Increase Font size. No audio is recorded.',
            ),
            Semantics(
              button: true,
              child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onLongPressStart: (_) => _beginSample(),
                onLongPressEnd: (_) =>
                    unawaited(_finishSample(cancelled: false)),
                onLongPressCancel: () =>
                    unawaited(_finishSample(cancelled: true)),
                child: const Padding(
                  padding: EdgeInsets.all(16),
                  child: Text('Hold, then release to submit'),
                ),
              ),
            ),
          ],
          if (status['assistancePauseAvailable'] == true)
            OutlinedButton(
              onPressed: _busy ? null : () => _run('toggleAssistancePause'),
              child: Text(
                status['assistancePaused'] == true ? 'Resume' : 'Pause',
              ),
            ),
          if (status['voiceMode'] != true || status['guidanceMode'] == true)
            FilledButton(
              onPressed: !_busy && status['ready'] == true
                  ? () => _run('openDisplay')
                  : null,
              child: const Text('Open Display Settings'),
            ),
          OutlinedButton(
            onPressed: _busy ? null : () => _run('stop'),
            child: const Text('Stop'),
          ),
        ],
        const SizedBox(height: 12),
        Semantics(liveRegion: true, child: Text(status['message']! as String)),
        if (_error != null)
          Text(
            _error!,
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
        Text('Settings tree inspections  ${status['inspections']}'),
        Text('Microphone audio frames  ${status['audioFrames']}'),
        Text(
          'Font size change detected  ${status['changeDetected'] == true ? 'Yes' : 'No'}',
        ),
        if (status['voiceMode'] == true) ...[
          if (status['transcript'] case final String text when text.isNotEmpty)
            SelectableText(text),
          if (status['guidanceMode'] == true)
            Text(
              'Font size increase verified  ${status['goalComplete'] == true ? 'Yes' : 'No'}',
            ),
        ] else if (status['textOnly'] == true)
          Text(
            'Font size increase verified  ${status['goalComplete'] == true ? 'Yes' : 'No'}',
          )
        else
          const Text('Audio stays on the phone and is discarded immediately.'),
      ],
    );
  }
}
