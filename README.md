# QuickSend for mobile apps

The SDKs that send the events of a mobile app to [QuickSend](https://quicksend.ro/en): screens, viewed products, the cart, orders. They recognize the customer, register their phone for push notifications and, from 1.1.0 on, show the in-app messages written in QuickSend. From 1.4.0 on, customers can subscribe and unsubscribe from a screen of the app.

| For | Package | Folder |
| --- | --- | --- |
| Android (Kotlin, Java) | `ro.quicksend:quicksend` on Maven Central | [android](android) |
| React Native and Expo | `@quicksend.ro/react-native` on npm | [react-native](react-native) |
| Flutter | `quicksend` on pub.dev | [flutter](flutter) |
| iOS (Swift) | [quicksend-swift](https://github.com/Up2dateSoftware/quicksend-swift), through Swift Package Manager | its own repository |

They all have the same methods and behave the same way: `cases.json` says, step by step, what has to leave the phone, and the tests of every SDK run it.

Documentation: [quicksend.ro/en/docs/mobile-apps](https://quicksend.ro/en/docs/mobile-apps). Questions: office@up2date.ro.

Documentația în română: [quicksend.ro/docs/aplicatii](https://quicksend.ro/docs/aplicatii).
