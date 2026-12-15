import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';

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
        ..queue = [
          for (final e in (json['queue'] as List<dynamic>).cast<Map<String, dynamic>>())
            SavedEvent(e['visitor'] as String, e['id'] as String, e['at'] as int, e['json'] as String),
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

  String write() {
    final device = this.device;

    return jsonEncode({
      'visitor': visitor,
      'email': email,
      'phone': phone,
      'lastEvent': lastEvent,
      'openedUrl': openedUrl,
      'queue': [
        for (final e in queue) {'visitor': e.visitor, 'id': e.id, 'at': e.at, 'json': e.json},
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
  const _Event(this.name, this.properties);
  final String name;
  final String? properties;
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
  })  : _state = saved ?? Saved(),
        _waiting = !consent {
    _hurry = _state.queue.isNotEmpty;
    _work();
  }

  static const _sdk = 'flutter/1.0.0';
  static const _batchEvents = 50;
  static const _batchBytes = 240000;
  static const _maxProperties = 8000;
  static const _maxEvents = 1000;
  static const _flushCount = 20;
  static const _flushAfter = 10000;
  static const _keepFor = 7 * 86400000;
  static const _visitGap = 30 * 60000;
  static const _deviceRefresh = 7 * 86400000;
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

  int get queued => _state.queue.length;

  /// A request is on its way.
  bool get busy => _inFlight || _deviceInFlight;

  // What the app says

  void track(String name, [Map<String, Object?> properties = const {}]) {
    if (name == 'identify' || !_name.hasMatch(name)) {
      return log('„$name” nu poate fi numele unui eveniment: litere mici, cifre și „_”, începând cu o literă.');
    }
    String? json;
    if (properties.isNotEmpty) {
      try {
        json = jsonEncode(properties);
      } catch (_) {
        return log('Proprietățile lui „$name” nu se pot scrie ca JSON.');
      }
      if (json.length > _maxProperties) {
        return log('Proprietățile lui „$name” au peste 8.000 de caractere.');
      }
    }
    _take(_Event(name, json));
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
    _state = Saved()..device = device;
    _hurry = false;
    _flushAt = _retryAt = _failures = 0;
    if (device != null) _state.visitor = _newVisitor();
    save(device == null ? null : _state);
    _work();
  }

  /// Sends what waits now, even after a failure.
  void flush() {
    _hurry = _state.queue.isNotEmpty;
    _retryAt = _deviceRetryAt = 0;
    _work();
  }

  /// The moment when there is something to do (milliseconds), for the timer.
  int? get nextWake {
    final times = [
      if (!_waiting && !_refused && !_inFlight && !_halted && _state.queue.isNotEmpty)
        max(_hurry ? 0 : _flushAt, _retryAt),
      if (!_waiting && !_deviceInFlight && !_deviceHalted && _deviceDue) _deviceRetryAt,
    ];

    return times.isEmpty ? null : times.reduce(min);
  }

  void tick() => _work();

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
      case _Event(:final name, :final properties):
        _add(name, properties, const {}, at);
        if (name == 'order') _hurry = true;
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
    _flushAt = now() + _flushAfter;
    save(_state);
  }

  void _newPerson() {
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
        log('Eveniment refuzat: ${refusal is Map ? refusal['reason'] : refusal}');
      }
      _done(ids);
    } else if (_unreadable.contains(answer.status)) {
      log('Serverul nu a putut citi lotul (${answer.status}): evenimentele lui s-au pierdut.');
      _done(ids);
    } else if (answer.status == 403 || answer.status == 404) {
      _halted = true;
      log(answer.status == 403
          ? 'Aplicația ${app.id} nu e în Setări › Integrare tehnică și API.'
          : 'Cheia de tracking nu e bună sau contul e oprit.');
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

    return device == null ? '' : '${device.kind}:${device.id}|${device.enabled}|${app.version}|${_state.visitor}';
  }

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
        'enabled': device.enabled,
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
      log('Telefonul nu a fost înregistrat pentru push (${answer.status}).');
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
