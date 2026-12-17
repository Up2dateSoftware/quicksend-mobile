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

  test('the style is taken as the server says it, and has a value where it says nothing', () {
    final s = MessageStyle(const {
      'background': '#0F172A',
      'background_to': '#7C3AED',
      'veil': 40,
      'font': 'Georgia',
      'title_size': 26,
      'align': 'left',
      'radius': 0,
      'border': 2,
      'button_radius': 999,
      'second_background': '#FED7AA',
      'second_border': null,
    });
    expect([s.background, s.backgroundTo, s.font, s.align, s.secondBackground],
        ['#0F172A', '#7C3AED', 'Georgia', 'left', '#FED7AA']);
    expect([s.veil, s.titleSize, s.radius, s.border, s.buttonRadius], [40, 26, 0, 2, 999]);
    expect(s.secondBorder, isNull);
    final plain = MessageStyle(null, banner: true);
    expect([plain.titleSize, plain.bodySize, plain.radius, plain.padding], [15, 13, 16, 14]);
    expect(plain.secondBorder, isNotNull);
    final wrong = MessageStyle(const {'background': 7, 'title_size': 'mare', 'radius': -5});
    expect([wrong.background, wrong.titleSize, wrong.radius], ['#FFFFFF', 20, 0]);
  });

  test('our words are the server\'s, or in Romanian', () {
    MessageWords words(Object? said) => Message.read({'id': 1, 'shape': 'modal', 'words': said}, 0)!.words;
    final english = words({'close': 'Close', 'copied': 'Copied'});
    expect([english.close, english.copied], ['Close', 'Copied']);
    for (final said in [
      null,
      'x',
      <String, Object?>{'close': '', 'copied': 7}
    ]) {
      expect([words(said).close, words(said).copied], ['Închide', 'Copiat']);
    }
  });

  testWidgets('it is drawn in its style', (tester) async {
    await app(tester);
    stage.present(Message.read({
      'id': 1,
      'shape': 'modal',
      'title': 'Colecția de iarnă',
      'body': 'A sosit.',
      'buttons': [
        link,
        {'n': 2, 'label': 'Mai târziu', 'action': 'close'},
      ],
      'style': {
        'title': '#FFFFFF',
        'title_size': 28,
        'weight': 700,
        'align': 'left',
        'background': '#0F172A',
        'font': 'Georgia',
        'second_text': '#C2410C'
      },
    }, 0)!);
    await tester.pumpAndSettle();
    final title = tester.widget<Text>(find.text('Colecția de iarnă'));
    expect(title.style?.fontSize, 28);
    expect(title.style?.color, const Color(0xFFFFFFFF));
    expect(title.textAlign, TextAlign.left);
    expect(tester.widget<Text>(find.text('Mai târziu')).style?.color, const Color(0xFFC2410C));
    expect(tester.getTopLeft(find.text('Colecția de iarnă')).dx, tester.getTopLeft(find.text('A sosit.')).dx);
  });

  testWidgets('our words are drawn in the language of the shop', (tester) async {
    final semantics = tester.ensureSemantics();
    await app(tester);
    stage.present(Message.read({
      'id': 1,
      'shape': 'modal',
      'title': 'Free shipping',
      'code': 'SUMMER10',
      'buttons': [
        {'n': 1, 'label': 'Copy the code', 'action': 'copy'},
      ],
      'words': {'close': 'Close', 'copied': 'Copied'},
    }, 0)!);
    await tester.pumpAndSettle();
    expect(find.bySemanticsLabel('Close'), findsOneWidget);
    await tester.tap(find.text('Copy the code'));
    await tester.pump();
    expect(find.text('Copied'), findsOneWidget);
    expect(find.bySemanticsLabel('Închide'), findsNothing);
    await tester.pumpAndSettle(const Duration(seconds: 3));
    semantics.dispose();
  });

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
