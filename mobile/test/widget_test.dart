import 'package:flutter_test/flutter_test.dart';
import 'package:mobile/main.dart';

void main() {
  testWidgets('Sahaj entry screen displays its name and introduction', (tester) async {
    await tester.pumpWidget(const SahajApp());

    expect(find.text('Sahaj'), findsOneWidget);
    expect(
      find.text('A little help finding your way around your phone.'),
      findsOneWidget,
    );
  });
}
