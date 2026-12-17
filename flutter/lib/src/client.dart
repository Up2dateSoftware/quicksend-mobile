import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'engine.dart';
import 'messages.dart';

/// Where the client keeps its state: shared_preferences, or anything that keeps a text by a name.
abstract interface class QuickSendStorage {
  Future<String?> read(String name);

  Future<void> write(String name, String? value);
}

/// The engine with a real clock, disk and network. What the app says before the disk is read waits.
class Client {
  Client({
    required this.key,
    required this.app,
    required this.consent,
    required this.test,
    required this.server,
    required this.storage,
    required this.print,
    this.show,
  }) {
    unawaited(_open());
  }

  final String key;
  final AppInfo app;
  final bool consent;
  final bool test;
  final Uri server;
  final QuickSendStorage storage;
  final void Function(String message) print;

  /// Where the messages in the app are drawn.
  final void Function(Message message)? show;

  final HttpClient _http = HttpClient()..connectionTimeout = const Duration(seconds: 15);
  Engine? _engine;
  List<void Function(Engine)> _early = [];
  Timer? _timer;
  bool _writing = false;
  bool _unsaved = false;
  String? _state;

  String get _name => 'quicksend:$key';

  Future<void> _open() async {
    Saved? saved;
    try {
      saved = Saved.read(await storage.read(_name));
    } catch (_) {
      // Nothing there, or not readable: a new visitor.
    }
    final engine = Engine(
      key: key,
      app: app,
      consent: consent,
      test: test,
      saved: saved,
      now: () => DateTime.now().millisecondsSinceEpoch,
      save: _save,
      send: (path, body, done) => unawaited(_post(path, body).then((answer) => _safely(() => done(answer)))),
      log: _log,
      show: show,
    );
    _engine = engine;
    final early = _early;
    _early = [];
    for (final work in early) {
      _safely(() => work(engine));
    }
    _arm();
  }

  void run(void Function(Engine engine) work) {
    final engine = _engine;
    if (engine == null) {
      _early.add(work);
    } else {
      _safely(() => work(engine));
    }
  }

  /// What the app waits for: the answer always comes, also without a network.
  Future<QuickSendSubscriptions> asks(
    void Function(Engine engine, void Function(QuickSendSubscriptions said) done) ask,
  ) {
    final done = Completer<QuickSendSubscriptions>();
    run((engine) => ask(engine, done.complete));

    return done.future;
  }

  String? pushOpened(Map<String, Object?> data) {
    final push = Engine.readPush(data);
    if (push != null) run((engine) => engine.pushOpened(data));

    return push?.$2;
  }

  /// For the tests: whether nothing waits.
  bool get idle {
    final engine = _engine;

    return engine != null && engine.queued == 0 && !engine.busy && engine.nextWake == null && !_writing;
  }

  void close() {
    _timer?.cancel();
    _http.close(force: true);
  }

  /// Never the app's problem.
  void _safely(void Function() work) {
    try {
      work();
    } catch (error) {
      _log('Error: $error');
    }
    _arm();
  }

  void _log(String message) {
    if (test) print('QuickSend: $message');
  }

  void _arm() {
    _timer?.cancel();
    final wake = _engine?.nextWake;
    if (wake == null) return;
    final wait = wake - DateTime.now().millisecondsSinceEpoch;
    _timer = Timer(Duration(milliseconds: (wait < 0 ? 0 : wait) + 5), () => run((engine) => engine.tick()));
  }

  /// One write at a time, the last state wins.
  void _save(Saved? saved) {
    _state = saved?.write();
    _unsaved = true;
    if (!_writing) unawaited(_write());
  }

  Future<void> _write() async {
    _writing = true;
    while (_unsaved) {
      _unsaved = false;
      try {
        await storage.write(_name, _state);
      } catch (error) {
        _log('Can’t write to disk: $error');
      }
    }
    _writing = false;
  }

  Future<Answer> _post(String path, String body) async {
    try {
      return await _request(path, body).timeout(const Duration(seconds: 30));
    } catch (_) {
      return const Answer(0);
    }
  }

  Future<Answer> _request(String path, String body) async {
    final request = await _http.postUrl(server.resolve(path));
    final bytes = utf8.encode(body);
    request.headers
      ..contentType = ContentType.json
      ..set(HttpHeaders.acceptHeader, 'application/json');
    request.contentLength = bytes.length;
    request.add(bytes);
    final response = await request.close();

    return Answer(
      response.statusCode,
      body: await utf8.decodeStream(response),
      retryAfter: num.tryParse(response.headers.value(HttpHeaders.retryAfterHeader) ?? ''),
    );
  }
}
