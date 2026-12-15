# QuickSend pentru aplicații mobile

SDK-urile care trimit în [QuickSend](https://quicksend.ro) evenimentele dintr-o aplicație mobilă: ecranele, produsele văzute, coșul, comenzile. Recunosc clientul, îi înregistrează telefonul pentru notificări push și, de la 1.1.0, arată mesajele în aplicație scrise în QuickSend.

| Pentru | Pachetul | Folderul |
| --- | --- | --- |
| Android (Kotlin, Java) | `ro.quicksend:quicksend` pe Maven Central | [android](android) |
| React Native și Expo | `@quicksend.ro/react-native` pe npm | [react-native](react-native) |
| Flutter | `quicksend` pe pub.dev | [flutter](flutter) |
| iOS (Swift) | [quicksend-swift](https://github.com/Up2dateSoftware/quicksend-swift), prin Swift Package Manager | depozitul lui |

Toate au aceleași metode și se poartă la fel: `cases.json` spune, pas cu pas, ce trebuie să plece din telefon, iar testele fiecărui SDK îl rulează.

Documentația: [quicksend.ro/docs/api](https://quicksend.ro/docs/api#aplicatii). Întrebări: contact@quicksend.ro.
