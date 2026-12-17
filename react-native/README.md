# QuickSend for React Native

Events, customer recognition, phone registration for push notifications, and in-app messages. TypeScript only, with no native code of its own, so it works with Expo too. It keeps its state with `@react-native-async-storage/async-storage`.

```ts
import { QuickSend } from '@quicksend.ro/react-native';

QuickSend.start({ key: 'YOUR_TRACKING_KEY', appId: 'com.example.shop', version: '3.2.0' });

QuickSend.screen('Product', { product_id: '755' });
QuickSend.track('add_to_cart', { product_id: '755', price: 49.9, quantity: 1 });
QuickSend.identify({ email: 'ann@example.com' });
QuickSend.reset();
```

## Push notifications

With `@react-native-firebase/messaging` and installation IDs turned on (`"messaging_installation_id_enabled": true` in `firebase.json`):

```ts
onRegistered(messaging, (fid) => QuickSend.setPush({ fid, enabled: allowed }));
onNotificationOpenedApp(messaging, (message) => open(QuickSend.pushOpened(message.data)));
getInitialNotification(messaging).then((message) => message && open(QuickSend.pushOpened(message.data)));
```

For apps still on tokens: `QuickSend.setPush({ token, enabled })`. On iOS, give it Apple’s token the same way if your notifications go straight through Apple.

## In-app messages

From 1.1.0 on, the messages you write in QuickSend appear over your app. Add the component once, as the last child of the main screen:

```tsx
import { QuickSendMessages } from '@quicksend.ro/react-native';

<View style={{ flex: 1 }}>
    <Navigation />
    <QuickSendMessages onLink={(url) => openScreen(url)} onCopy={(code) => Clipboard.setString(code)} />
</View>;
```

`onLink` returns `true` when you opened the screen; otherwise, the phone opens the link. Without `onCopy`, the buttons that copy the code don’t appear: React Native has no clipboard of its own. While the customer is paying: `QuickSend.holdMessages(true)`, then `false`. How to try messages: [documentation](https://quicksend.ro/en/docs/in-app-messages).

## Subscribing and unsubscribing

A subscription or preferences screen in your app. `text` is what the person read and agreed to; QuickSend keeps it as proof.

```js
const said = await QuickSend.subscribe({ email: 'anna@example.com', phone: '0722123456', channels: ['email', 'sms'], text: 'Send me news and offers.' });
setMessage(said.ok ? 'Done!' : Object.values(said.errors)[0]);

await QuickSend.unsubscribe({ phone: '0722123456', channels: ['sms'] });
```

- **What comes back:** `channels` has the status of each one: `subscribed`, `pending` (a link to tap, in an email or an SMS), `unsubscribed`, `unavailable`. `errors` has the words to show, in the language of your shop.
- **The person confirms an SMS subscription** from the phone, always: the tracking key is public, so anyone could type someone else’s number. Unsubscribing is immediate.
- **WhatsApp**, if your account has it: the chat opens with the subscription word already written, and whoever sends it is subscribed.
- **`push`** turns this app’s notifications off and on, without changing the permission of the phone.
- **`subscriptions`** tells what a signed-in customer is subscribed to. Your server signs the address; the signing key never goes in the app.

More in the [documentation](https://quicksend.ro/en/docs/app-subscriptions).

## Methods

| Method | What it does |
| --- | --- |
| `start` | starts the SDK, once, when the app opens |
| `screen` | a screen (`screen_view`) |
| `track` | any other event: `product_view`, `add_to_cart`, `order`… or one of your own |
| `identify` | who the customer is, on sign-in or when they order |
| `reset` | on sign-out: what follows belongs to someone else |
| `consent` | the answer to the consent request; “no” deletes everything not sent yet |
| `subscribe`, `unsubscribe` | the customer comes in or leaves, on email, SMS, WhatsApp or push |
| `subscriptions` | what a customer signed by your server is subscribed to |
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
