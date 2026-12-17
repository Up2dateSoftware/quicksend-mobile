import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:quicksend/src/engine.dart';
import 'package:quicksend/src/messages.dart';

typedef Json = Map<String, dynamic>;

class _Request {
  _Request(this.path, this.body, this.done);

  final String path;
  final Json body;
  final void Function(Answer) done;
}

/// cases.json: what every mobile SDK does, step by step.
void main() {
  final cases = ((jsonDecode(_file().readAsStringSync()) as Json)['cases'] as List<dynamic>).cast<Json>();
  test('there are cases', () => expect(cases.length, greaterThan(30)));
  for (final item in cases) {
    test(item['name'] as String, () => _Runner(item).run());
  }
}

/// In the project it is next to the SDKs (sdk/cases.json); in the published code, at its root.
File _file() {
  var folder = Directory.current;
  while (!File('${folder.path}/cases.json').existsSync()) {
    if (folder.parent.path == folder.path) throw StateError('cases.json');
    folder = folder.parent;
  }

  return File('${folder.path}/cases.json');
}

class _Runner {
  _Runner(this.item) : options = (item['start'] as Json?) ?? const {};

  final Json item;
  final Json options;
  int step = 0;
  int clock = DateTime.utc(2026, 12, 14, 10).millisecondsSinceEpoch;
  String? saved;
  List<_Request> requests = [];
  _Request? looked;
  List<String> ids = [];
  final Map<String, String> visitors = {};
  final Map<String, String> uids = {};
  final List<Message> shows = [];
  final List<QuickSendSubscriptions> heard = [];
  late Engine engine;

  void open() {
    requests = [];
    engine = Engine(
      key: 'qstestkey000000000000001',
      app: const AppInfo(id: 'ro.magazin.app', version: '3.2.0', platform: 'ios', device: 'mobile'),
      consent: options['consent'] != 'wait',
      test: options['test'] == true,
      saved: Saved.read(saved),
      now: () => clock,
      save: (state) => saved = state?.write(),
      send: (path, body, done) => requests.add(_Request(path, jsonDecode(body) as Json, done)),
      log: (_) {},
      show: options['messages'] == true ? shows.add : null,
    );
  }

  void run() {
    open();
    for (final of in (item['steps'] as List<dynamic>).cast<Json>()) {
      step++;
      if (of['call'] case final String name) {
        for (var i = 0; i < ((of['times'] as int?) ?? 1); i++) {
          call(name, of);
        }
      } else if (of['advance'] case final int seconds) {
        clock += seconds * 1000;
        engine.tick();
      } else if (of.containsKey('queue')) {
        equal(engine.queued, of['queue'], 'queue');
      } else if (of.containsKey('stored')) {
        equal(saved != null, of['stored'], 'stored');
      } else if (of.containsKey('restart')) {
        open();
      } else if (of['answer'] case final Json answer) {
        final status = answer['status'] as int;
        final body = (answer['body'] as String?) ?? (status == 200 ? '{"accepted":1,"refused":[]}' : '');
        looked!.done(Answer(status, body: body, retryAfter: answer['retryAfter'] as num?));
      } else if (of.containsKey('shows')) {
        show(of['shows'] as Json?);
      } else if (of.containsKey('heard')) {
        hear(of['heard'] as Json?);
      } else if (of.containsKey('sent')) {
        sent(of['sent'] as Json?);
      } else {
        fail('step $step: unknown');
      }
    }
  }

  void call(String name, Json of) {
    final args = (of['args'] as Json?) ?? const {};
    final properties = {
      for (final MapEntry(:key, :value) in ((args['properties'] as Json?) ?? const {}).entries)
        key: value is String && value.startsWith('REPEAT:') ? 'a' * int.parse(value.substring(7)) : value as Object?,
    };
    switch (name) {
      case 'track':
        engine.track(args['name'] as String, properties);
      case 'screen':
        engine.screen(args['name'] as String, properties);
      case 'identify':
        engine.identify(email: args['email'] as String?, phone: args['phone'] as String?);
      case 'reset':
        engine.reset();
      case 'openedUrl':
        engine.openedUrl(args['url'] as String);
      case 'consent':
        engine.consent(args['given'] as bool);
      case 'flush':
        engine.flush();
      case 'foreground':
        engine.foreground();
      case 'background':
        engine.background();
      case 'hold':
        engine.hold(args['on'] as bool);
      case 'shown':
        engine.shown();
      case 'clicked':
        engine.clicked(args['button'] as int);
      case 'closed':
        engine.closed();
      case 'dropped':
        engine.dropped();
      case 'setPush':
        final kind = args.containsKey('fid') ? 'fid' : 'token';
        engine.setPush(kind, args[kind] as String, enabled: (args['enabled'] as bool?) ?? true);
      case 'subscribe':
        engine.subscribe(who(args), heard.add);
      case 'unsubscribe':
        engine.unsubscribe(who(args), heard.add);
      case 'subscriptions':
        engine.subscriptions(who(args).customer!, heard.add);
      case 'pushOpened':
        equal(engine.pushOpened(args['data'] as Json), of['returns'], 'returns');
      default:
        fail('step $step: unknown call $name');
    }
  }

  Subscriber who(Json args) {
    final customer = args['customer'] as Json?;

    return Subscriber(
      email: args['email'] as String?,
      phone: args['phone'] as String?,
      firstName: args['first_name'] as String?,
      lastName: args['last_name'] as String?,
      channels: ((args['channels'] as List<dynamic>?) ?? const <dynamic>[]).cast<String>(),
      text: args['text'] as String?,
      customer: customer == null
          ? null
          : QuickSendCustomer(
              email: customer['email'] as String,
              at: customer['at'] as int,
              signature: customer['signature'] as String,
            ),
    );
  }

  void hear(Json? expected) {
    final all = [
      for (final s in heard)
        {'ok': s.ok, 'channels': s.channels, 'whatsapp_url': s.whatsappUrl?.toString(), 'errors': s.errors},
    ];
    heard.clear();
    equal(all, [if (expected != null) expected], 'heard');
  }

  void show(Json? expected) {
    if (expected == null) return equal([for (final m in shows) m.id], <int>[], 'nothing shown');
    expect(shows, isNotEmpty, reason: 'step $step: nothing was shown');
    final message = shows.removeAt(0);
    fields(expected, {'id': message.id, 'title': message.title, 'shape': message.shape}, 'shows');
    equal(shows.length, 0, 'one at a time');
  }

  void sent(Json? expected) {
    if (expected == null) return equal([for (final r in requests) r.path], <String>[], 'nothing sent');
    expect(requests, isNotEmpty, reason: 'step $step: nothing was sent');
    final request = looked = requests.removeAt(0);
    if (expected['path'] != null) equal(request.path, expected['path'], 'path');
    if (expected['visitor'] case final String alias) {
      final actual = (request.body['v'] ?? request.body['visitor']) as String;
      expect(actual, matches(RegExp(r'^[0-9a-f]{32}$')), reason: 'step $step: visitor');
      final known = visitors[alias];
      if (known != null) {
        equal(actual, known, 'visitor $alias');
      } else {
        expect(visitors.values, isNot(contains(actual)), reason: 'step $step: $alias is not a new visitor');
        visitors[alias] = actual;
      }
    }
    fields((expected['body'] as Json?) ?? const {}, request.body, 'body');
    final told = ((request.body['seen'] as List<dynamic>?) ?? const <dynamic>[]).cast<Json>();
    final tell = ((expected['seen'] as List<dynamic>?) ?? const <dynamic>[]).cast<Json>();
    equal(told.length, tell.length, 'seen');
    for (final (i, want) in tell.indexed) {
      final alias = want['uid'] as String;
      final actual = told[i]['uid'] as String;
      equal(actual, uids[alias] ?? actual, 'uid $alias');
      equal(uids.keys.where((k) => uids[k] == actual).firstOrNull ?? alias, alias, 'uid $alias is another one');
      uids[alias] = actual;
      fields({...want}..remove('uid'), told[i], 'seen');
    }
    final events = (request.body['events'] as List<dynamic>?)?.cast<Json>();
    final wanted = (expected['events'] as List<dynamic>?)?.cast<Json>();
    if (events == null) return expect(wanted, isNull, reason: 'step $step: no events');
    final now = [for (final e in events) e['id'] as String];
    equal(now.toSet().length, now.length, 'different IDs');
    if (expected['same'] == true) equal(now, ids, 'the same events');
    ids = now;
    final count = expected['count'] ?? wanted?.length;
    if (count != null) equal(events.length, count, 'count');
    for (final (i, want) in (wanted ?? const <Json>[]).indexed) {
      fields(want, events[i], 'event ${i + 1}');
    }
  }

  void fields(Json wanted, Json actual, String what) {
    for (final MapEntry(:key, :value) in wanted.entries) {
      if (value == null) {
        expect(actual.containsKey(key), isFalse, reason: 'step $step: $what has $key');
      } else if (key == 'app') {
        fields(value as Json, actual[key] as Json, 'app');
      } else {
        equal(actual[key], value, '$what.$key');
      }
    }
  }

  void equal(Object? actual, Object? wanted, String what) =>
      expect(actual, equals(wanted), reason: 'step $step: $what');
}
