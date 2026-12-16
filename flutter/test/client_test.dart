import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:quicksend/src/client.dart';
import 'package:quicksend/src/engine.dart';

class _Memory implements QuickSendStorage {
  final Map<String, String> kept = {};

  @override
  Future<String?> read(String name) async => kept[name];

  @override
  Future<void> write(String name, String? value) async => value == null ? kept.remove(name) : kept[name] = value;
}

typedef _Seen = ({String path, String? type, Map<String, dynamic> body});

/// The client around the engine: a real server, the storage, the timer.
void main() {
  late HttpServer server;
  late _Memory storage;
  late List<_Seen> seen;
  late int status;
  final open = <Client>[];

  setUp(() async {
    seen = [];
    status = 200;
    storage = _Memory();
    server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      final body = await utf8.decodeStream(request);
      seen.add((
        path: request.uri.path,
        type: request.headers.contentType?.mimeType,
        body: jsonDecode(body) as Map<String, dynamic>
      ));
      request.response
        ..statusCode = status
        ..write('{"accepted":1,"refused":[]}');
      await request.response.close();
    });
  });
  tearDown(() async {
    for (final client in open) {
      client.close();
    }
    open.clear();
    await server.close(force: true);
  });

  Client client({Uri? at, String key = 'cheie'}) {
    final made = Client(
      key: key,
      app: const AppInfo(id: 'ro.magazin.app', version: '3.2.0', platform: 'android', device: 'mobile'),
      consent: true,
      test: false,
      server: at ?? Uri.parse('http://127.0.0.1:${server.port}'),
      storage: storage,
      print: (_) {},
    );
    open.add(made);

    return made;
  }

  Future<void> until(String what, bool Function() check, {int seconds = 5}) async {
    final end = DateTime.now().add(Duration(seconds: seconds));
    while (!check()) {
      expect(DateTime.now().isBefore(end), isTrue, reason: 'timp depășit: $what');
      await Future<void>.delayed(const Duration(milliseconds: 10));
    }
  }

  test('an order said before the disk is read reaches the server and leaves the disk', () async {
    final c = client()
      ..run((e) => e.track('order', {
            'order_id': '1001',
            'total': 249.9,
            'items': [
              {'product_id': '7', 'name': 'Șosete „calde”'}
            ]
          }));
    await until('trimis', () => seen.length == 1 && c.idle);

    expect(seen.single.path, '/t/cheie/app');
    expect(seen.single.type, 'application/json');
    expect(seen.single.body['events'][0]['p']['items'][0]['name'], 'Șosete „calde”');
    expect(Saved.read(storage.kept['quicksend:cheie'])!.queue, isEmpty);
  });

  test('who keeps tapping is seen in about 3 seconds', () async {
    final c = client();
    final watch = Stopwatch()..start();
    while (seen.isEmpty) {
      expect(watch.elapsedMilliseconds, lessThan(5000), reason: 'timp depășit');
      c.run((e) => e.track('product_view', {'product_id': '7'}));
      await Future<void>.delayed(const Duration(milliseconds: 400));
    }
    expect(watch.elapsedMilliseconds, greaterThan(2500));
    expect((seen.first.body['events'] as List).length, greaterThan(3));
  });

  test('the queue survives the app and the visitor stays; a refused consent empties the disk', () async {
    status = 403;
    final first = client()..run((e) => e.track('order', {'order_id': '1', 'total': 10}));
    await until('refuzat', () => seen.length == 1);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    first.close();

    status = 200;
    final second = client();
    await until('a doua oară', () => seen.length == 2 && second.idle);
    expect(seen[1].body['v'], seen[0].body['v']);
    expect(seen[1].body['events'][0]['id'], seen[0].body['events'][0]['id']);
    second.run((e) => e.consent(false));
    await until('șters', () => storage.kept.isEmpty);
  });

  test('without a server, or with a broken disk, the app goes on', () async {
    storage.kept['quicksend:cheie'] = '{"visitor": 5';
    var left = 0;
    final c = client(at: Uri.parse('http://127.0.0.1:1'))..run((e) => e.track('order', {'order_id': '1', 'total': 10}));
    await Future<void>.delayed(const Duration(milliseconds: 200));
    c
      ..run((e) => e.track('nota', {'cand': DateTime.now()}))
      ..run((e) => e.track('nota', {'numar': double.nan}))
      ..run((e) => throw StateError("never the app's"))
      ..run((e) => left = e.queued);
    expect(left, 1);
  });

  test('a notification gives its link at once', () {
    final c = client();
    expect(c.pushOpened({'qs_id': 'abcdefgh12345678', 'qs_url': 'https://magazin.ro/oferte'}),
        'https://magazin.ro/oferte');
    expect(c.pushOpened({'altceva': '1'}), isNull);
  });

  // Against a running QuickSend: QUICKSEND_URL, QUICKSEND_KEY and QUICKSEND_EMAIL (a contact's), with
  // ro.magazin.app among the account's apps.
  final url = Platform.environment['QUICKSEND_URL'];
  final key = Platform.environment['QUICKSEND_KEY'];
  final email = Platform.environment['QUICKSEND_EMAIL'];
  test('a real server takes everything', () async {
    final c = client(at: Uri.parse(url!), key: key!)
      ..run((e) => e.screen('Produs', {'product_id': '755'}))
      ..run((e) => e.track('add_to_cart', {'product_id': '755', 'name': 'Șosete calde', 'price': 49.9, 'quantity': 2}))
      ..run((e) => e.identify(email: email))
      ..run((e) => e.setPush('fid', 'fid-flutter-${DateTime.now().microsecondsSinceEpoch}'));
    await until('totul trimis', () => c.idle, seconds: 20);
  }, skip: url == null || key == null || email == null);
}
