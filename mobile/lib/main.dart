import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import 'settings_probe_panel.dart';

void main() {
  runApp(const SahajApp());
}

class SahajApp extends StatelessWidget {
  const SahajApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Sahaj',
      theme: ThemeData(colorSchemeSeed: const Color(0xFF176B5B)),
      home: const SahajHomePage(),
    );
  }
}

class SahajHomePage extends StatelessWidget {
  const SahajHomePage({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Sahaj')),
      body: const SafeArea(
        child: Center(
          child: SingleChildScrollView(
            padding: EdgeInsets.all(24),
            child: _HomeContent(),
          ),
        ),
      ),
    );
  }
}

class _HomeContent extends StatelessWidget {
  const _HomeContent();

  @override
  Widget build(BuildContext context) {
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const Text(
          'A little help finding your way around your phone.',
          textAlign: TextAlign.center,
        ),
        if (kDebugMode &&
            !kIsWeb &&
            defaultTargetPlatform == TargetPlatform.android)
          const SettingsProbePanel(),
      ],
    );
  }
}
