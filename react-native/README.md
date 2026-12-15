# QuickSend pentru React Native

Evenimentele, clientul recunoscut, telefonul înregistrat pentru notificări push și mesajele în aplicație. Doar TypeScript, fără cod nativ propriu: merge și cu Expo. Starea se păstrează cu `@react-native-async-storage/async-storage`.

```ts
import { QuickSend } from '@quicksend.ro/react-native';

QuickSend.start({ key: 'CHEIA_DE_TRACKING', appId: 'ro.magazin.app', version: '3.2.0' });

QuickSend.screen('Produs', { product_id: '755' });
QuickSend.track('add_to_cart', { product_id: '755', price: 49.9, quantity: 1 });
QuickSend.identify({ email: 'ana@exemplu.ro' });
QuickSend.reset();
```

## Notificări push

Cu `@react-native-firebase/messaging` și ID-urile de instalare pornite (`"messaging_installation_id_enabled": true` în `firebase.json`):

```ts
onRegistered(messaging, (fid) => QuickSend.setPush({ fid, enabled: allowed }));
onNotificationOpenedApp(messaging, (message) => open(QuickSend.pushOpened(message.data)));
getInitialNotification(messaging).then((message) => message && open(QuickSend.pushOpened(message.data)));
```

Pentru aplicațiile rămase pe tokenuri: `QuickSend.setPush({ token, enabled })`. Tot așa dai, pe iOS, tokenul de la Apple, dacă notificările pleacă direct prin Apple.

## Mesaje în aplicație

De la 1.1.0, mesajele scrise în QuickSend apar peste aplicație. Pune componenta o singură dată, ultima în ecranul principal:

```tsx
import { QuickSendMessages } from '@quicksend.ro/react-native';

<View style={{ flex: 1 }}>
    <Navigation />
    <QuickSendMessages onLink={(url) => openScreen(url)} onCopy={(code) => Clipboard.setString(code)} />
</View>;
```

`onLink` întoarce `true` când ai deschis tu ecranul; altfel, telefonul deschide linkul. Fără `onCopy`, butoanele care copiază codul nu apar: React Native nu are clipboard propriu. Cât omul plătește: `QuickSend.holdMessages(true)`, apoi `false`. Cum le încerci: [documentația](https://quicksend.ro/docs/mesaje-in-aplicatie).

## Metodele

| Metoda | Ce face |
| --- | --- |
| `start` | pornește SDK-ul, o dată, la deschiderea aplicației |
| `screen` | un ecran (`screen_view`) |
| `track` | orice alt eveniment: `product_view`, `add_to_cart`, `order`… sau unul propriu |
| `identify` | cine e clientul, la autentificare sau la comandă |
| `reset` | la deconectare: ce urmează e al altcuiva |
| `consent` | răspunsul la cererea de acord; „nu” șterge tot ce nu a plecat |
| `openedUrl` | aplicația a fost deschisă dintr-un link: vizita primește sursa din UTM |
| `setPush` | înregistrează telefonul pentru notificări |
| `pushOpened` | numără click-ul pe o notificare și întoarce linkul de deschis |
| `holdMessages` | ține mesajele pe loc, de exemplu la plată |

Evenimentele standard și proprietățile lor sunt în [documentație](https://quicksend.ro/docs/api#evenimente).

## De știut

- **Cheia de tracking e publică.** Cheia REST (`sk_live_…`) nu se pune niciodată în aplicație.
- **ID-ul aplicației** se adaugă întâi în Setări › Integrare tehnică și API. Altfel evenimentele sunt refuzate.
- **Fără rețea,** evenimentele așteaptă pe telefon, cel mult 1.000 și cel mult 7 zile.
- **Acordul:** pornit cu `wait`, SDK-ul nu păstrează și nu trimite nimic până la `consent(true)`.
- **Modul de test** (`test: true`) marchează evenimentele și scrie în consolă de ce a fost refuzat unul.
