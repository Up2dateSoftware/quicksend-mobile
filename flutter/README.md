# QuickSend for Flutter

Events, customer recognition, phone registration for push notifications, and in-app messages, on iOS and Android. Dart only; it keeps its state with `shared_preferences`.

```dart
import 'package:quicksend/quicksend.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  QuickSend.start(key: 'YOUR_TRACKING_KEY', appId: 'com.example.shop', version: '3.2.0');
  runApp(const ShopApp());
}

QuickSend.screen('Product', {'product_id': '755'});
QuickSend.track('add_to_cart', {'product_id': '755', 'price': 49.9, 'quantity': 1});
QuickSend.identify(email: 'ann@example.com');
QuickSend.reset();
```

## Push notifications

With `firebase_messaging`:

```dart
FirebaseMessaging.instance.onRegistered.listen((fid) => QuickSend.setPush(fid, enabled: allowed));
FirebaseMessaging.onMessageOpenedApp.listen((message) => open(QuickSend.pushOpened(message.data)));
final first = await FirebaseMessaging.instance.getInitialMessage();
if (first != null) open(QuickSend.pushOpened(first.data));
```

For apps still on tokens: `QuickSend.setPushToken(token)`. On iOS, give it Apple’s token (`getAPNSToken()`) the same way if your notifications go straight through Apple.

## In-app messages

From 1.1.0 on, the messages you write in QuickSend appear over your app:

```dart
runApp(QuickSendMessages(
  onLink: (url) => router.open(url), // a screen of your app or the browser, with url_launcher
  child: const ShopApp(),
));
```

While the customer is paying: `QuickSend.holdMessages(true)`, then `false`. How to try messages: [documentation](https://quicksend.ro/en/docs/in-app-messages).

## Methods

| Method | What it does |
| --- | --- |
| `start` | starts the SDK, once, when the app opens |
| `screen` | a screen (`screen_view`) |
| `track` | any other event: `product_view`, `add_to_cart`, `order`… or one of your own |
| `identify` | who the customer is, on sign-in or when they order |
| `reset` | on sign-out: what follows belongs to someone else |
| `consent` | the answer to the consent request; “no” deletes everything not sent yet |
| `openedUrl` | the app was opened from a link: the visit gets its source from the UTM parameters |
| `setPush` | registers the phone for notifications |
| `pushOpened` | counts the click on a notification and returns the link to open |
| `holdMessages` | holds messages back, for example during payment |

The standard events and their properties are in the [documentation](https://quicksend.ro/en/docs/events).

## Good to know

- **The tracking key is public.** Never put the REST key (`sk_live_…`) in an app.
- **The app ID** has to be added first, in Settings › Technical setup & API. Otherwise the events are refused.
- **Without a network,** events wait on the phone, at most 1,000 of them and for at most 7 days.
- **Consent:** started with `wait`, the SDK keeps and sends nothing until `consent(true)`.
- **Test mode** (`test: true`) marks the events and writes in the console why one was refused.

Documentația în română: [quicksend.ro/docs/aplicatii](https://quicksend.ro/docs/aplicatii).
