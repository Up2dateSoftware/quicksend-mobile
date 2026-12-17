## 1.4.0

- `subscribe` and `unsubscribe`, for a subscription screen in your app: email, SMS, WhatsApp and this app’s notifications, with the status of each one.
- `subscriptions` tells what a customer signed by your server is subscribed to, for a preferences screen.

## 1.3.0

- The close button and “Copied”, in in-app messages, are in the language of your shop in QuickSend.
- What the SDK writes in the console is in English, and so is the documentation of the package.

## 1.2.1

- Events are sent 3 seconds after the first one that is waiting. Before, every new event put off sending by another 10 seconds.

## 1.2.0

- In-app messages are drawn with the whole style chosen in QuickSend: a background with a color, a gradient or an image, the font, sizes, alignment, corners, border, shadow and buttons.
- On iPhone, the text of the bar wraps to the next line instead of being cut off (Swift). On Android 15 and newer, the top bar sits below the clock (Kotlin).

## 1.1.0

- In-app messages: a window, a bar or the whole screen, with `QuickSendMessages` over the app.
- `holdMessages`, while the customer is paying.

## 1.0.0

- Events, the visitor and the offline queue, phone registration for push.
