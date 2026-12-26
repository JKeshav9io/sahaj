import 'dart:async';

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
  Map<String, Object?>? _status;
  Timer? _poll;
  String? _error;
  bool _busy = false;
  bool _refreshing = false;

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

  Future<void> _run(String method) async {
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await _bridge.invokeMethod<void>(method);
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _refresh();
      }
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _poll?.cancel();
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
        if (active) ...[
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
        const Text('Audio stays on the phone and is discarded immediately.'),
      ],
    );
  }
}
