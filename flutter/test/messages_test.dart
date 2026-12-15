import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:quicksend/quicksend.dart';
import 'package:quicksend/src/messages.dart';
import 'package:quicksend/src/stage.dart';

Message _message(String shape, List<Map<String, Object?>> buttons) => Message.read({
      'id': 1,
      'shape': shape,
      'title': 'Livrare gratuită',
      'body': 'Până duminică.',
      'buttons': buttons,
      'on': 'open',
    }, 0)!;

void main() {
  final opened = <Uri>[];
  var taps = 0;
  Future<void> app(WidgetTester tester) => tester.pumpWidget(
        QuickSendMessages(
          onLink: opened.add,
          child: WidgetsApp(
            color: const Color(0xFFFFFFFF),
            builder: (_, __) => GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () => taps++,
              child: const Align(alignment: Alignment.topLeft, child: Text('aplicația')),
            ),
          ),
        ),
      );
  const link = {'n': 1, 'label': 'Vezi', 'action': 'link', 'url': 'magazin://oferte'};

  testWidgets('a window covers the app, opens its link and goes', (tester) async {
    await app(tester);
    stage.present(_message('modal', [link]));
    await tester.pumpAndSettle();
    expect(find.text('Livrare gratuită'), findsOneWidget);
    await tester.tap(find.text('Vezi'));
    await tester.pumpAndSettle();
    expect(opened, [Uri.parse('magazin://oferte')]);
    expect(find.text('Livrare gratuită'), findsNothing);
    expect(find.text('aplicația'), findsOneWidget);
  });

  testWidgets('the back button closes it, not the screen under it', (tester) async {
    await app(tester);
    stage.present(_message('full', []));
    await tester.pumpAndSettle();
    expect(await tester.binding.handlePopRoute(), isTrue);
    await tester.pumpAndSettle();
    expect(find.text('Livrare gratuită'), findsNothing);
  });

  testWidgets('under a bar the app goes on working', (tester) async {
    await app(tester);
    stage.present(_message('banner', [link]));
    await tester.pumpAndSettle();
    taps = 0;
    await tester.tap(find.text('aplicația'));
    expect(taps, 1);
    await tester.fling(find.text('Livrare gratuită'), const Offset(0, 120), 800);
    await tester.pumpAndSettle();
    expect(find.text('Livrare gratuită'), findsNothing);
  });
}
