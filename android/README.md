# QuickSend for Android

Events, customer recognition, phone registration for push notifications, and in-app messages. Android 6+ (API 23), with no other dependencies.

```kotlin
import ro.quicksend.sdk.QuickSend

class ShopApp : Application() {
    override fun onCreate() {
        super.onCreate()
        QuickSend.start(this, "YOUR_TRACKING_KEY")
    }
}

QuickSend.screen("Product", mapOf("product_id" to "755"))
QuickSend.track("add_to_cart", mapOf("product_id" to "755", "price" to 49.9, "quantity" to 1))
QuickSend.identify(email = "ann@example.com")
QuickSend.reset()
```

The app’s ID and version are read automatically. It works from Java too: `QuickSend.start(this, "YOUR_TRACKING_KEY")`.

## Push notifications

With Firebase Cloud Messaging, give the SDK the Firebase installation ID:

```kotlin
class FirebaseMessages : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) {
        QuickSend.setPush(installationId, enabled = NotificationManagerCompat.from(this).areNotificationsEnabled())
    }
}
```

For apps still on tokens, call `setPushToken(token)` in `onNewToken`. When a notification opens the app:

```kotlin
QuickSend.pushOpened(intent.extras)?.let { link -> /* open the screen for the link */ }
```

## In-app messages

From 1.1.0 on, the messages you write in QuickSend appear over your app by themselves, with Views and Compose. Say where their links go:

```kotlin
QuickSend.setMessageLinkListener { url -> router.open(url) } // true: you opened the screen; otherwise, Android opens the link
```

While the customer is paying: `QuickSend.holdMessages(true)`, then `false`. How to try messages: [documentation](https://quicksend.ro/en/docs/in-app-messages).

## Subscribing and unsubscribing

A subscription or preferences screen in your app. `text` is what the person read and agreed to; QuickSend keeps it as proof.

```kotlin
QuickSend.subscribe(listOf(QuickSend.Channel.EMAIL, QuickSend.Channel.SMS), email = "anna@example.com", phone = "0722123456",
    text = "Send me news and offers.") { said ->
    message.text = if (said.ok) "Done!" else said.errors.values.first()
}
QuickSend.unsubscribe(phone = "0722123456", channels = listOf(QuickSend.Channel.SMS))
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
| `setMessageLinkListener` | where the links in in-app messages go |
| `holdMessages` | holds messages back, for example during payment |

The standard events and their properties are in the [documentation](https://quicksend.ro/en/docs/events).

## Good to know

- **The tracking key is public.** Never put the REST key (`sk_live_…`) in an app.
- **The app ID** has to be added first, in Settings › Technical setup & API. Otherwise the events are refused.
- **Without a network,** events wait on the phone, at most 1,000 of them and for at most 7 days.
- **Consent:** started with `wait`, the SDK keeps and sends nothing until `consent(true)`.
- **Test mode** (`test: true`) marks the events and writes in the console why one was refused.

Documentația în română: [quicksend.ro/docs/aplicatii](https://quicksend.ro/docs/aplicatii).
