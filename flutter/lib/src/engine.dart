import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';

import 'messages.dart';

/// The app the events come from.
class AppInfo {
  const AppInfo({required this.id, required this.version, required this.platform, required this.device});

  final String id;
  final String version;
  final String platform;
  final String device;
}

/// What the server said; status 0 is no network, [retryAfter] is in seconds.
class Answer {
  const Answer(this.status, {this.body, this.retryAfter});

  final int status;
  final String? body;
  final num? retryAfter;
}

/// Whom your own server signed for, as for the loyalty widget: [at] in seconds, [signature] the HMAC-SHA256 of `email|at`.
class QuickSendCustomer {
  const QuickSendCustomer({required this.email, required this.at, required this.signature});

  final String email;
  final int at;
  final String signature;
}

/// What became of a subscription.
class QuickSendSubscriptions {
  const QuickSendSubscriptions({
    required this.ok,
    this.channels = const {},
    this.whatsappUrl,
    this.errors = const {},
  });

  final bool ok;

  /// The status of each channel: `subscribed`, `pending` (a link to tap, in an email or an SMS), `open` (WhatsApp, at
  /// [whatsappUrl]), `unsubscribed`, `none`, `unavailable`, `refused`, `denied`.
  final Map<String, String> channels;

  /// The chat with the shop, with the word already written: open it (url_launcher), and who sends it is subscribed.
  final Uri? whatsappUrl;

  /// The words to show, by field, in the shop's language; `network` and `server` are the SDK's own.
  final Map<String, String> errors;
}

/// Who comes in or leaves, and on what: email, sms, whatsapp, push. [text] is what they read and agreed to.
class Subscriber {
  const Subscriber({
    this.email,
    this.phone,
    this.firstName,
    this.lastName,
    this.channels = const [],
    this.text,
    this.customer,
  });

  final String? email;
  final String? phone;
  final String? firstName;
  final String? lastName;
  final List<String> channels;
  final String? text;
  final QuickSendCustomer? customer;
}

class SavedEvent {
  const SavedEvent(this.visitor, this.id, this.at, this.json);

  final String visitor;
  final String id;
  final int at;
  final String json;
}

/// A phone's registration; [sent] is what the server knows about it.
class SavedDevice {
  SavedDevice(this.kind, this.id, {required this.enabled, this.sent, this.sentAt});

  final String kind;
  final String id;
  final bool enabled;
  String? sent;
  int? sentAt;
}

/// What became of a message shown in the app, until the server knows it; [did] is shown, clicked or closed.
class SavedSeen {
  const SavedSeen(this.uid, this.visitor, this.id, this.did, this.at, this.button);

  final String uid;
  final String visitor;
  final int id;
  final String did;
  final int at;
  final int? button;
}

/// What stays on the disk between two openings of the app.
class Saved {
  Saved();

  /// Null when it isn't ours or it can't be read.
  static Saved? read(String? text) {
    try {
      final json = jsonDecode(text ?? 'null') as Map<String, dynamic>;
      final device = json['device'] as Map<String, dynamic>?;

      return Saved()
        ..visitor = json['visitor'] as String
        ..email = json['email'] as String?
        ..phone = json['phone'] as String?
        ..lastEvent = json['lastEvent'] as int?
        ..openedUrl = json['openedUrl'] as String?
        ..muted = json['muted'] == true
        ..queue = [
          for (final e in (json['queue'] as List<dynamic>).cast<Map<String, dynamic>>())
            SavedEvent(e['visitor'] as String, e['id'] as String, e['at'] as int, e['json'] as String),
        ]
        ..seen = [
          // Missing in what the older versions kept.
          for (final s in ((json['seen'] ?? const <dynamic>[]) as List<dynamic>).cast<Map<String, dynamic>>())
            SavedSeen(
              s['uid'] as String,
              s['visitor'] as String,
              s['id'] as int,
              s['did'] as String,
              s['at'] as int,
              s['button'] as int?,
            ),
        ]
        ..device = device == null
            ? null
            : SavedDevice(
                device['kind'] as String,
                device['id'] as String,
                enabled: device['enabled'] as bool,
                sent: device['sent'] as String?,
                sentAt: device['sentAt'] as int?,
              );
    } catch (_) {
      return null;
    }
  }

  String visitor = '';
  String? email; // SHA-256, to notice another person
  String? phone;
  int? lastEvent;
  String? openedUrl;
  List<SavedEvent> queue = [];
  SavedDevice? device;

  /// They turned the notifications off in the app: the phone still allows them.
  bool muted = false;
  List<SavedSeen> seen = [];

  String write() {
    final device = this.device;

    return jsonEncode({
      'visitor': visitor,
      'email': email,
      'phone': phone,
      'lastEvent': lastEvent,
      'openedUrl': openedUrl,
      if (muted) 'muted': true,
      'queue': [
        for (final e in queue) {'visitor': e.visitor, 'id': e.id, 'at': e.at, 'json': e.json},
      ],
      'seen': [
        for (final s in seen)
          {'uid': s.uid, 'visitor': s.visitor, 'id': s.id, 'did': s.did, 'at': s.at, 'button': s.button},
      ],
      'device': device == null
          ? null
          : {
              'kind': device.kind,
              'id': device.id,
              'enabled': device.enabled,
              'sent': device.sent,
              'sentAt': device.sentAt,
            },
    });
  }
}

sealed class _Call {
  const _Call();
}

class _Event extends _Call {
  const _Event(this.name, this.properties, this.screen);
  final String name;
  final String? properties;
  final String screen;
}

class _Identify extends _Call {
  const _Identify(this.email, this.phone);
  final String? email;
  final String? phone;
}

class _Reset extends _Call {
  const _Reset();
}

class _Opened extends _Call {
  const _Opened(this.url);
  final String url;
}

class _Push extends _Call {
  const _Push(this.kind, this.id, {required this.enabled});
  final String kind;
  final String id;
  final bool enabled;
}

/// The rules of the SDK (quicksend.ro/docs/api#aplicatii), the same on every platform
/// (cases.json): the queue, the visitor, the batches and their retries. No clock, timer, disk or
/// network of its own: the client gives them.
class Engine {
  Engine({
    required this.key,
    required this.app,
    required bool consent,
    required this.test,
    required Saved? saved,
    required this.now,
    required this.save,
    required this.send,
    required this.log,
    // Without it, the app shows no messages.
    void Function(Message message)? show,
  })  : _state = saved ?? Saved(),
        _messages = show == null ? null : Messages(show),
        _waiting = !consent {
    _hurry = _state.queue.isNotEmpty;
    _work();
  }

  static const _sdk = 'flutter/1.4.0';
  static const _batchEvents = 50;
  static const _batchBytes = 240000;
  static const _maxProperties = 8000;
  static const _maxEvents = 1000;
  static const _flushCount = 20;
  static const _flushAfter = 3000;
  static const _keepFor = 7 * 86400000;
  static const _visitGap = 30 * 60000;
  static const _deviceRefresh = 7 * 86400000;
  static const _maxSeen = 200;
  static const _retries = [5000, 30000, 120000, 600000];
  static const _unreadable = [400, 413, 422];
  static final _name = RegExp(r'^[a-z][a-z0-9_]{0,63}$');
  static final _pushId = RegExp(r'^[A-Za-z0-9]{8,64}$');
  static final _random = Random.secure();

  final String key;
  final AppInfo app;
  final bool test;
  final int Function() now;
  final void Function(Saved? saved) save;
  final void Function(String path, String body, void Function(Answer answer) done) send;
  final void Function(String message) log;

  Saved _state;
  bool _waiting; // for the consent: the calls stay in memory
  bool _refused = false;
  List<(int, _Call)> _held = [];

  bool _inFlight = false;
  bool _halted = false; // the server doesn't know the app or the key: until the next start
  bool _hurry = false;
  int _flushAt = 0;
  int _retryAt = 0;
  int _failures = 0;

  bool _deviceInFlight = false;
  bool _deviceHalted = false;
  int _deviceRetryAt = 0;
  int _deviceFailures = 0;

  final Messages? _messages;
  bool _active = false; // the app is in front
  int? _away; // since when it isn't
  bool _asking = false;
  bool _askHalted = false;
  (int, String)? _asked; // when, and for whom
  int _ttl = 0;
  int _askRetryAt = 0;
  int _askFailures = 0;
  String _showingUid = '';
  bool _telling = false;
  bool _tellHalted = false;
  int _tellRetryAt = 0;
  int _tellFailures = 0;
  int _changing = 0; // the subscriptions on their way

  int get queued => _state.queue.length;

  /// A request is on its way.
  bool get busy => _inFlight || _deviceInFlight || _telling || _changing > 0;

  // What the app says

  void track(String name, [Map<String, Object?> properties = const {}]) {
    if (name == 'identify' || !_name.hasMatch(name)) {
      return log('“$name” can’t be an event’s name: lowercase letters, digits and “_”, starting with a letter.');
    }
    String? json;
    if (properties.isNotEmpty) {
      try {
        json = jsonEncode(properties);
      } catch (_) {
        return log('The properties of “$name” can’t be written as JSON.');
      }
      if (json.length > _maxProperties) {
        return log('The properties of “$name” have more than 8,000 characters.');
      }
    }
    final screen = name == 'screen_view' ? properties['screen'] : null;
    _take(_Event(name, json, screen is String ? screen : ''));
  }

  void screen(String name, [Map<String, Object?> properties = const {}]) =>
      track('screen_view', {...properties, 'screen': name});

  void identify({String? email, String? phone}) {
    final e = _filled(email);
    final p = _filled(phone);
    if (e != null || p != null) _take(_Identify(e, p));
  }

  void reset() => _take(const _Reset());

  void openedUrl(String url) => _take(_Opened(url));

  void setPush(String kind, String id, {bool enabled = true}) {
    if (id.isNotEmpty) _take(_Push(kind, id, enabled: enabled));
  }

  void subscribe(Subscriber who, void Function(QuickSendSubscriptions said) done) => _change('subscribe', who, done);

  void unsubscribe(Subscriber who, void Function(QuickSendSubscriptions said) done) =>
      _change('unsubscribe', who, done);

  /// What the customer the shop's server signed for is subscribed to.
  void subscriptions(QuickSendCustomer customer, void Function(QuickSendSubscriptions said) done) =>
      _change('state', Subscriber(customer: customer), done);

  /// Asked for at once and never again by itself: somebody looks at the screen and waits for the answer.
  void _change(String action, Subscriber who, void Function(QuickSendSubscriptions said) done) {
    final others = who.channels.where((c) => c != 'push').toList();
    final push = {if (who.channels.contains('push')) 'push': _mute(action == 'unsubscribe')};
    if (who.channels.isNotEmpty && others.isEmpty) return done(QuickSendSubscriptions(ok: true, channels: push));
    final email = _filled(who.email);
    final phone = _filled(who.phone);
    final body = {
      'key': key,
      'app_id': app.id,
      'email': email,
      'phone': phone,
      'first_name': _filled(who.firstName),
      'last_name': _filled(who.lastName),
      'channels': others.isEmpty ? null : others,
      'text': _filled(who.text),
      'customer': switch (who.customer) {
        null => null,
        final c => {'email': c.email, 'at': c.at, 'signature': c.signature},
      },
    }..removeWhere((_, value) => value == null);
    _changing++;
    send('/api/app/subscriptions/$action', jsonEncode(body), (answer) {
      _changing--;
      final said = _subscriptions(answer);
      if (said.ok && action == 'subscribe') {
        final byPhone = others.contains('sms') || others.contains('whatsapp');
        identify(email: others.contains('email') ? email : null, phone: byPhone ? phone : null);
      }
      final wrong = said.errors['server'];
      if (wrong != null) log('The subscription wasn’t taken ($wrong).');
      done(QuickSendSubscriptions(
        ok: said.ok,
        channels: {...said.channels, ...push},
        whatsappUrl: said.whatsappUrl,
        errors: said.errors,
      ));
    });
  }

  /// The notifications of this phone, which only the app can turn off without its settings.
  String _mute(bool muted) {
    _state.muted = muted;
    if (_state.device != null) {
      save(_state);
      _work();
    }
    if (muted) return 'unsubscribed';
    final device = _state.device;

    return device == null
        ? 'unavailable'
        : device.enabled
            ? 'subscribed'
            : 'denied';
  }

  static QuickSendSubscriptions _subscriptions(Answer answer) {
    final reply = _read(answer.body);
    final channels = reply?['channels'];
    if (answer.status == 200 && channels is Map<String, dynamic>) {
      final url = channels.values.map((of) => of is Map ? _filled(of['url']) : null).nonNulls.firstOrNull;

      return QuickSendSubscriptions(
        ok: true,
        channels: {
          for (final MapEntry(:key, :value) in channels.entries)
            if (value is Map) key: '${value['status'] ?? ''}',
        },
        whatsappUrl: url == null ? null : Uri.tryParse(url),
      );
    }
    final said = reply?['errors'];
    final errors = {
      if (said is Map<String, dynamic>)
        for (final MapEntry(:key, :value) in said.entries)
          if (value is String) key: value,
    };

    return QuickSendSubscriptions(
      ok: false,
      errors: errors.isNotEmpty
          ? errors
          : answer.status == 0
              ? const {'network': 'No internet connection.'}
              : {'server': 'HTTP ${answer.status}'},
    );
  }

  /// Counts the click and gives the link of the notification; null when it isn't one of ours.
  String? pushOpened(Map<String, Object?> data) {
    final push = readPush(data);
    if (push == null) return null;
    send('/push/c/${push.$1}', '{}', (_) {});
    final link = push.$2;
    if (link != null) openedUrl(link);

    return link;
  }

  /// The ID and the link of one of our notifications, from its data; null when it isn't ours.
  static (String, String?)? readPush(Map<String, Object?> data) {
    final id = data['qs_id'];
    if (id is! String || !_pushId.hasMatch(id)) return null;

    return (id, _filled(data['qs_url']) ?? _filled(data['url']));
  }

  void consent(bool given) {
    final calls = _held;
    _held = [];
    _waiting = false;
    _refused = !given;
    _messages?.unload(keepMoments: given);
    if (given) {
      for (final (at, call) in calls) {
        _perform(call, at);
      }

      return _work();
    }
    // Only the phone's registration stays, tied to nobody: the notifications have their own permission.
    var device = _state.device;
    for (final (_, call) in calls) {
      if (call is _Push) device = SavedDevice(call.kind, call.id, enabled: call.enabled);
    }
    _state = Saved()
      ..device = device
      ..muted = device != null && _state.muted;
    _hurry = false;
    _flushAt = _retryAt = _failures = 0;
    if (device != null) _state.visitor = _newVisitor();
    save(device == null ? null : _state);
    _work();
  }

  /// Sends what waits now, even after a failure.
  void flush() {
    _hurry = _state.queue.isNotEmpty;
    _retryAt = _deviceRetryAt = _askRetryAt = _tellRetryAt = 0;
    _work();
  }

  /// The moment when there is something to do (milliseconds), for the timer.
  int? get nextWake {
    final times = [
      if (!_waiting && !_refused && !_inFlight && !_halted && _state.queue.isNotEmpty)
        max(_hurry ? 0 : _flushAt, _retryAt),
      if (!_waiting && !_deviceInFlight && !_deviceHalted && _deviceDue) _deviceRetryAt,
      if (_canTell) _tellRetryAt,
      if (_canAsk) max(_askRetryAt, _askDue),
      if (_messages?.wake case final int wake) wake,
    ];

    return times.isEmpty ? null : times.reduce(min);
  }

  void tick() {
    _messages?.tick(now());
    _work();
  }

  // The messages in the app

  /// The app is in front. The first time, and after half an hour away, it was opened.
  void foreground() {
    final messages = _messages;
    if (messages == null || _active) return;
    _active = true;
    final away = _away;
    if (away == null || now() - away >= _visitGap) {
      // What shows now is decided by what the server says now.
      if (_canAsk && now() >= _askDue) messages.unload(keepMoments: false);
      messages.happened('open', '', now());
    }
    _work();
  }

  void background() {
    if (!_active) return;
    _active = false;
    _away = now();
    _messages?.background();
  }

  /// While the customer pays, for example: what would show waits.
  void hold(bool on) {
    _messages?.held = on;
    tick();
  }

  void shown() {
    final message = _messages?.showing;
    if (message == null) return;
    _messages?.shown(now());
    _showingUid = _uuid();
    _tell(message.id, 'shown');
  }

  void clicked(int button) {
    final message = _messages?.showing;
    if (message == null) return;
    _messages?.gone(clicked: true);
    // The page or the screen it leads to is a visit that started here.
    for (final b in message.buttons) {
      final url = b.url;
      if (b.number == button && b.action == 'link' && url != null) openedUrl(url);
    }
    _tell(message.id, 'clicked', button);
  }

  void closed() {
    final message = _messages?.showing;
    if (message == null) return;
    _messages?.gone(clicked: false);
    _tell(message.id, 'closed');
  }

  /// It could not be shown: nothing to tell, it waits for its next moment.
  void dropped() => _messages?.gone(clicked: false);

  void _tell(int id, String did, [int? button]) {
    if (_refused) return;
    final seen = [..._state.seen, SavedSeen(_showingUid, _state.visitor, id, did, now(), button)];
    _state.seen = seen.sublist(max(0, seen.length - _maxSeen));
    save(_state);
    _work();
  }

  /// Whom the messages are for: another person, or this one once they said who they are, has others.
  String get _whom => '${_state.visitor}|${_state.email ?? ''}|${_state.phone ?? ''}';

  int get _askDue {
    final asked = _asked;

    return asked != null && asked.$2 == _whom ? asked.$1 + _ttl : 0;
  }

  /// What was shown is told first, and who they are too: the answer depends on both.
  bool get _canAsk =>
      _messages != null &&
      _active &&
      !_waiting &&
      !_refused &&
      !_asking &&
      !_askHalted &&
      _state.seen.isEmpty &&
      !_state.queue.any((e) => e.json.contains('"e":"identify"'));

  void _ask() {
    final time = now();
    if (!_canAsk || time < _askRetryAt || time < _askDue) return;
    if (_state.visitor.isEmpty) {
      _state.visitor = _newVisitor();
      save(_state);
    }
    final about = _whom;
    final asked = _asked;
    if (asked != null && asked.$2 != about) _messages?.unload(keepMoments: true);
    _asking = true;
    send('/api/app/messages', jsonEncode(_phone(_state.visitor)), (answer) => _askAnswered(answer, about));
  }

  void _askAnswered(Answer answer, String about) {
    _asking = false;
    final reply = _read(answer.body);
    final list = reply?['messages'];
    if (answer.status == 200 && list is List) {
      _askFailures = _askRetryAt = 0;
      // Someone else took the phone meanwhile: theirs are asked for now.
      if (about == _whom && !_refused) {
        final ttl = reply?['ttl'];
        _asked = (now(), about);
        _ttl = max(60, ttl is num ? ttl.toInt() : 900) * 1000;
        _messages?.load([
          for (final m in list)
            if (Message.read(m, now()) case final Message message) message,
        ], now());
      }
    } else if (_unreadable.contains(answer.status) || answer.status == 403 || answer.status == 404) {
      _askHalted = true;
      log('The in-app messages couldn’t be asked for (${answer.status}).');
    } else {
      _askRetryAt = now() + _delay(_askFailures++, answer.retryAfter);
    }
    _work();
  }

  bool get _canTell => !_waiting && !_telling && !_tellHalted && _state.seen.isNotEmpty;

  void _sendSeen() {
    final time = now();
    if (!_canTell || time < _tellRetryAt) return;
    final fresh = [
      for (final s in _state.seen)
        if (time - s.at <= _keepFor) s,
    ];
    if (fresh.isEmpty) {
      _state.seen = [];

      return save(_state);
    }
    // A request is one visitor's.
    final visitor = fresh.first.visitor;
    final batch = fresh.take(_batchEvents).takeWhile((s) => s.visitor == visitor).toList();
    _telling = true;
    send(
      '/api/app/messages/seen',
      jsonEncode({
        ..._phone(visitor),
        'seen': [
          for (final s in batch)
            {'uid': s.uid, 'id': s.id, 'did': s.did, 'at': _time(s.at), if (s.button != null) 'button': s.button},
        ],
      }),
      (answer) => _told(answer, batch),
    );
  }

  void _told(Answer answer, List<SavedSeen> batch) {
    _telling = false;
    if ((answer.status == 200 && (_read(answer.body)?.containsKey('ok') ?? false)) ||
        _unreadable.contains(answer.status)) {
      _tellFailures = _tellRetryAt = 0;
      _state.seen = _state.seen.where((s) => !batch.contains(s)).toList();
      if (!_refused) save(_state);
    } else if (answer.status == 403 || answer.status == 404) {
      _tellHalted = true;
    } else {
      _tellRetryAt = now() + _delay(_tellFailures++, answer.retryAfter);
    }
    _work();
  }

  Map<String, Object?> _phone(String visitor) => {
        'key': key,
        'app_id': app.id,
        'app_version': app.version,
        'platform': app.platform,
        'visitor': visitor,
        'test': test,
        'sdk': _sdk,
      };

  // The calls

  void _take(_Call call) {
    if (_waiting) {
      _held.add((now(), call));
      if (_held.length > _maxEvents) _held.removeAt(0);

      return;
    }
    if (_refused && call is! _Push) return;
    _perform(call, now());
    _work();
  }

  void _perform(_Call call, int at) {
    switch (call) {
      case _Event(:final name, :final properties, :final screen):
        _add(name, properties, const {}, at);
        if (name == 'order') _hurry = true;
        name == 'screen_view'
            ? _messages?.happened('screen', screen, now())
            : _messages?.happened('event', name, now());
      case _Identify(:final email, :final phone):
        final e = email == null ? null : _hash(email.toLowerCase());
        final p = phone == null ? null : _hash(_lastDigits(phone));
        // A visitor is one contact: someone else on this phone is another visitor.
        if ((e != null && _state.email != null && e != _state.email) ||
            (p != null && _state.phone != null && p != _state.phone)) {
          _newPerson();
        }
        _state.email = e ?? _state.email;
        _state.phone = p ?? _state.phone;
        _add('identify', null, {if (email != null) 'email': email, if (phone != null) 'phone': phone}, at);
        _hurry = true;
      case _Reset():
        _newPerson();
        save(_state);
      case _Opened(:final url):
        _state.openedUrl = url.substring(0, min(url.length, 2000));
        save(_state);
      case _Push(:final kind, :final id, :final enabled):
        final old = _state.device;
        if (old?.id != id) _deviceHalted = false;
        _state.device = SavedDevice(kind, id, enabled: enabled, sent: old?.sent, sentAt: old?.sentAt);
        if (_state.visitor.isEmpty) _state.visitor = _newVisitor();
        save(_state);
    }
  }

  void _add(String name, String? properties, Map<String, String> fields, int at) {
    if (_state.visitor.isEmpty) _state.visitor = _newVisitor();
    final id = _uuid();
    final json = StringBuffer('{"id":"$id","e":"$name","at":"${_time(at)}"');
    if (properties != null) json.write(',"p":$properties');
    fields.forEach((field, value) => json.write(',"$field":${jsonEncode(value)}'));
    // identify isn't a visit: the next event starts it.
    if (name != 'identify') {
      final url = _state.openedUrl;
      final last = _state.lastEvent;
      if (url != null) json.write(',"u":${jsonEncode(url)}');
      if (url != null || last == null || at - last >= _visitGap) json.write(',"start":true');
      _state.openedUrl = null;
      _state.lastEvent = at;
    }
    json.write('}');
    _state.queue.add(SavedEvent(_state.visitor, id, at, json.toString()));
    if (_state.queue.length > _maxEvents) {
      _state.queue = _state.queue.sublist(_state.queue.length - _maxEvents);
    }
    // From the first one that waits: those after it don't put the sending off, nor does a clock set back.
    final latest = now() + _flushAfter;
    _flushAt = _state.queue.length == 1 ? latest : min(_flushAt, latest);
    save(_state);
  }

  void _newPerson() {
    _messages?.unload(keepMoments: true);
    _state
      ..visitor = _newVisitor()
      ..email = null
      ..phone = null
      ..lastEvent = null
      ..openedUrl = null;
  }

  // The sending

  void _work() {
    _sendEvents();
    _sendDevice();
    _sendSeen();
    _ask();
  }

  void _sendEvents() {
    if (_waiting || _refused || _inFlight || _halted || _state.queue.isEmpty) return;
    final time = now();
    if (time < _retryAt || !(_hurry || _state.queue.length >= _flushCount || time >= _flushAt)) return;
    final fresh = [
      for (final e in _state.queue)
        if (time - e.at <= _keepFor) e,
    ];
    if (fresh.length < _state.queue.length) {
      _state.queue = fresh;
      save(_state);
    }
    if (fresh.isEmpty) return;
    // A batch is one visitor's.
    final visitor = fresh.first.visitor;
    final batch = <SavedEvent>[];
    var size = 0;
    for (final event in fresh.take(_batchEvents)) {
      size += utf8.encode(event.json).length + 1;
      if (event.visitor != visitor || (batch.isNotEmpty && size > _batchBytes)) break;
      batch.add(event);
    }
    final about =
        jsonEncode({'id': app.id, 'version': app.version, 'platform': app.platform, 'device': app.device, 'sdk': _sdk});
    _hurry = true; // until the queue is empty
    _inFlight = true;
    final ids = {for (final e in batch) e.id};
    send(
      '/t/$key/app',
      '{"app":$about,"v":"$visitor","sent_at":"${_time(time)}","test":$test,"events":[${batch.map((e) => e.json).join(',')}]}',
      (answer) => _eventsAnswered(answer, ids),
    );
  }

  void _eventsAnswered(Answer answer, Set<String> ids) {
    _inFlight = false;
    final reply = _read(answer.body);
    if (answer.status == 200 && reply != null && reply.containsKey('accepted')) {
      final refused = reply['refused'];
      for (final refusal in refused is List ? refused : const <Object?>[]) {
        log('Event refused: ${refusal is Map ? refusal['reason'] : refusal}');
      }
      _done(ids);
    } else if (_unreadable.contains(answer.status)) {
      log('The server couldn’t read the batch (${answer.status}): its events are lost.');
      _done(ids);
    } else if (answer.status == 403 || answer.status == 404) {
      _halted = true;
      log(answer.status == 403
          ? 'The app ${app.id} isn’t in Settings › Technical setup & API.'
          : 'The tracking key is wrong or the account is stopped.');
    } else {
      _retryAt = now() + _delay(_failures++, answer.retryAfter);
    }
    _work();
  }

  void _done(Set<String> ids) {
    _failures = _retryAt = 0;
    final left = [
      for (final e in _state.queue)
        if (!ids.contains(e.id)) e,
    ];
    if (left.length < _state.queue.length) {
      _state.queue = left;
      save(_state);
    }
    _hurry = left.isNotEmpty;
  }

  String get _deviceSignature {
    final device = _state.device;

    return device == null ? '' : '${device.kind}:${device.id}|$_reachable|${app.version}|${_state.visitor}';
  }

  bool get _reachable => (_state.device?.enabled ?? false) && !_state.muted;

  bool get _deviceDue {
    final device = _state.device;

    return device != null && (device.sent != _deviceSignature || now() - (device.sentAt ?? 0) >= _deviceRefresh);
  }

  void _sendDevice() {
    final device = _state.device;
    if (device == null || _waiting || _deviceInFlight || _deviceHalted || now() < _deviceRetryAt || !_deviceDue) {
      return;
    }
    final signature = _deviceSignature;
    _deviceInFlight = true;
    send(
      '/api/push/devices',
      jsonEncode({
        'key': key,
        device.kind: device.id,
        'platform': app.platform,
        'enabled': _reachable,
        'app_id': app.id,
        'app_version': app.version,
        'visitor': _state.visitor,
        'test': test,
      }),
      (answer) => _deviceAnswered(answer, signature),
    );
  }

  void _deviceAnswered(Answer answer, String signature) {
    _deviceInFlight = false;
    if (answer.status == 200 && (_read(answer.body)?.containsKey('ok') ?? false)) {
      _deviceFailures = _deviceRetryAt = 0;
      _state.device
        ?..sent = signature
        ..sentAt = now();
      save(_state);
    } else if (_unreadable.contains(answer.status) || answer.status == 403 || answer.status == 404) {
      _deviceHalted = true;
      log('The phone wasn’t registered for push (${answer.status}).');
    } else {
      _deviceRetryAt = now() + _delay(_deviceFailures++, answer.retryAfter);
    }
    _work();
  }

  // Small things

  static int _delay(int failures, num? retryAfter) =>
      max(_retries[min(failures, _retries.length - 1)], (min(retryAfter ?? 0, 86400) * 1000).toInt());

  static String? _filled(Object? value) {
    final text = value is String ? value.trim() : '';

    return text.isEmpty ? null : text;
  }

  static Map<String, dynamic>? _read(String? body) {
    try {
      final value = jsonDecode(body ?? '');

      return value is Map<String, dynamic> ? value : null;
    } catch (_) {
      return null;
    }
  }

  static String _hash(String text) => sha256.convert(utf8.encode(text)).toString();

  static String _lastDigits(String phone) {
    final digits = phone.replaceAll(RegExp(r'\D'), '');

    return digits.substring(max(0, digits.length - 9));
  }

  /// 2026-12-14T10:15:02.120Z
  static String _time(int ms) => DateTime.fromMillisecondsSinceEpoch(ms, isUtc: true).toIso8601String();

  static String _newVisitor() => _hex(_bytes());

  static List<int> _bytes() => List.generate(16, (_) => _random.nextInt(256));

  static String _hex(List<int> bytes) => bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();

  static String _uuid() {
    final bytes = _bytes();
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    final h = _hex(bytes);

    return '${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}';
  }
}
