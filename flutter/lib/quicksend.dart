/// QuickSend in a Flutter app: the same events as on the site, who the customer is, the phone's
/// registration for push, and the messages shown in the app.
library;

import 'dart:convert';
import 'dart:io';

import 'package:flutter/widgets.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'src/client.dart';
import 'src/engine.dart';
import 'src/stage.dart';

export 'src/client.dart' show QuickSendStorage;
export 'src/engine.dart' show QuickSendCustomer, QuickSendSubscriptions;
export 'src/messages_view.dart' show QuickSendMessages;

enum QuickSendConsent {
  /// The user agreed, or the app doesn't have to ask.
  given,

  /// Nothing is kept or sent until `QuickSend.consent(true)`.
  wait,
}

/// What somebody can subscribe to. [push] is this phone's notifications.
enum QuickSendChannel { email, sms, whatsapp, push }

/// Nothing here throws; only the subscriptions have an answer to wait for.
///
/// ```dart
/// QuickSend.start(key: 'CHEIA_DE_TRACKING', appId: 'ro.magazin.app', version: '3.2.0');
/// QuickSend.screen('Produs', {'product_id': '755'});
/// QuickSend.track('add_to_cart', {'product_id': '755', 'price': 49.9, 'quantity': 1});
/// QuickSend.identify(email: 'ana@exemplu.ro');
/// ```
///
/// The tracking key is public; the REST key (sk_live_…) never goes in an app.
abstract final class QuickSend {
  static Client? _client;

  // Kept: a listener that nobody holds is collected.
  // ignore: unused_field
  static AppLifecycleListener? _lifecycle;

  /// Once, in main(), after `WidgetsFlutterBinding.ensureInitialized()`.
  ///
  /// [key] is the tracking key and [appId] the app's ID (the bundle ID on iOS, the applicationId on
  /// Android), both as in Settings › Technical setup & API. With [test] the events don't count in the
  /// reports, and the refusals are written to the console.
  static void start({
    required String key,
    required String appId,
    String version = '',
    QuickSendConsent consent = QuickSendConsent.given,
    bool test = false,
    String server = 'https://quicksend.ro',
    QuickSendStorage? storage,
  }) {
    if (_client != null) return;
    WidgetsFlutterBinding.ensureInitialized();
    final client = _client = Client(
      key: key,
      app: AppInfo(
        id: appId,
        version: version,
        platform: Platform.isIOS ? 'ios' : 'android',
        device: _tablet ? 'tablet' : 'mobile',
      ),
      consent: consent == QuickSendConsent.given,
      test: test,
      server: Uri.parse(server),
      storage: storage ?? _Preferences(),
      print: debugPrint,
      show: stage.present,
    );
    stage.open(client);
    // The app goes to the background or comes back: what waits leaves now.
    void move({required bool front}) {
      client.run((engine) => engine.flush());
      stage.move(front: front);
    }

    _lifecycle = AppLifecycleListener(onHide: () => move(front: false), onShow: () => move(front: true));
  }

  /// The answer of the consent window. `false` deletes the visitor and what wasn't sent yet.
  static void consent(bool given) => _run((engine) => engine.consent(given));

  /// A screen of the app: `screen_view`.
  static void screen(String name, [Map<String, Object?> properties = const {}]) {
    final kept = _copy(properties);
    if (kept != null) _run((engine) => engine.screen(name, kept));
  }

  /// An event: the standard ones (product_view, add_to_cart, order…) or one of your own.
  static void track(String name, [Map<String, Object?> properties = const {}]) {
    final kept = _copy(properties);
    if (kept != null) _run((engine) => engine.track(name, kept));
  }

  /// Who the customer is, at login or at an order.
  static void identify({String? email, String? phone}) => _run((engine) => engine.identify(email: email, phone: phone));

  /// At logout: what follows is someone else's, and so are this phone's notifications.
  static void reset() => _run((engine) => engine.reset());

  /// A link opened the app: a visit starts, with the source in its UTM.
  static void openedUrl(String url) => _run((engine) => engine.openedUrl(url));

  /// The phone's Firebase Installation ID (`onRegistered`), and whether the user allows notifications.
  static void setPush(String fid, {bool enabled = true}) =>
      _run((engine) => engine.setPush('fid', fid, enabled: enabled));

  /// The old Firebase registration token, for apps that still use it.
  static void setPushToken(String token, {bool enabled = true}) =>
      _run((engine) => engine.setPush('token', token, enabled: enabled));

  /// Somebody subscribes, from a screen of the app. [text] is what they read and agreed to, kept as the proof. The email may
  /// ask for a click, and an SMS always does. For WhatsApp open `whatsappUrl` from the answer, with url_launcher: the chat
  /// has the word already written, and who sends it is subscribed.
  static Future<QuickSendSubscriptions> subscribe({
    required List<QuickSendChannel> channels,
    String? email,
    String? phone,
    String? firstName,
    String? lastName,
    String? text,
    QuickSendCustomer? customer,
  }) {
    final who = Subscriber(
      email: email,
      phone: phone,
      firstName: firstName,
      lastName: lastName,
      channels: [for (final c in channels) c.name],
      text: text,
      customer: customer,
    );

    return _asks((engine, done) => engine.subscribe(who, done));
  }

  /// Somebody leaves, at once: from the [channels] named, or from all of the email or the phone given.
  static Future<QuickSendSubscriptions> unsubscribe({
    String? email,
    String? phone,
    List<QuickSendChannel> channels = const [],
    QuickSendCustomer? customer,
  }) {
    final who = Subscriber(
      email: email,
      phone: phone,
      channels: [for (final c in channels) c.name],
      customer: customer,
    );

    return _asks((engine, done) => engine.unsubscribe(who, done));
  }

  /// What the customer your server signed for is subscribed to, for a screen of preferences.
  static Future<QuickSendSubscriptions> subscriptions(QuickSendCustomer customer) =>
      _asks((engine, done) => engine.subscriptions(customer, done));

  /// A notification was opened: the click is counted. Gives the link to show in the app, or null when
  /// the notification isn't from QuickSend. [data] is the message's data.
  static String? pushOpened(Map<String, Object?> data) => _client?.pushOpened(data);

  /// While the customer pays or films, for example: the message that would show waits for
  /// `holdMessages(false)`.
  static void holdMessages(bool on) => _run((engine) => engine.hold(on));

  /// Sends what waits now. The SDK does it by itself; useful in tests.
  static void flush() => _run((engine) => engine.flush());

  static Future<QuickSendSubscriptions> _asks(
    void Function(Engine engine, void Function(QuickSendSubscriptions said) done) ask,
  ) {
    _run((_) {}); // says in the console when nothing started

    return _client?.asks(ask) ??
        Future.value(const QuickSendSubscriptions(ok: false, errors: {'server': 'QuickSend.start was not called.'}));
  }

  static void _run(void Function(Engine engine) work) {
    final client = _client;
    if (client == null) {
      debugPrint('QuickSend: call QuickSend.start(key: …, appId: …) first.');
    } else {
      client.run(work);
    }
  }

  /// A copy: the app may change its map later. Null when it can't be JSON.
  static Map<String, Object?>? _copy(Map<String, Object?> properties) {
    try {
      return jsonDecode(jsonEncode(properties)) as Map<String, Object?>;
    } catch (_) {
      debugPrint('QuickSend: the event’s properties can’t be written as JSON.');

      return null;
    }
  }

  static bool get _tablet {
    final displays = WidgetsBinding.instance.platformDispatcher.displays;
    if (displays.isEmpty) return false;
    final display = displays.first;

    return display.size.shortestSide / display.devicePixelRatio >= 600;
  }
}

class _Preferences implements QuickSendStorage {
  @override
  Future<String?> read(String name) async => (await SharedPreferences.getInstance()).getString(name);

  @override
  Future<void> write(String name, String? value) async {
    final preferences = await SharedPreferences.getInstance();
    await (value == null ? preferences.remove(name) : preferences.setString(name, value));
  }
}
