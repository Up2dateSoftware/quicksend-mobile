# QuickSend pentru React Native

Evenimentele, clientul recunoscut și telefonul înregistrat pentru notificări push. Doar TypeScript, fără cod nativ propriu: merge și cu Expo. Starea se păstrează cu `@react-native-async-storage/async-storage`.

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

Pentru aplicațiile rămase pe tokenuri: `QuickSend.setPush({ token, enabled })`.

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

Evenimentele standard și proprietățile lor sunt în [documentație](https://quicksend.ro/docs/api#evenimente).

## De știut

- **Cheia de tracking e publică.** Cheia REST (`sk_live_…`) nu se pune niciodată în aplicație.
- **ID-ul aplicației** se adaugă întâi în Setări › Integrare tehnică și API. Altfel evenimentele sunt refuzate.
- **Fără rețea,** evenimentele așteaptă pe telefon, cel mult 1.000 și cel mult 7 zile.
- **Acordul:** pornit cu `wait`, SDK-ul nu păstrează și nu trimite nimic până la `consent(true)`.
- **Modul de test** (`test: true`) marchează evenimentele și scrie în consolă de ce a fost refuzat unul.
