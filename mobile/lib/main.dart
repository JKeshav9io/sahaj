import 'package:flutter/material.dart';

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
      body: const Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Text(
            'A little help finding your way around your phone.',
            textAlign: TextAlign.center,
          ),
        ),
      ),
    );
  }
}
