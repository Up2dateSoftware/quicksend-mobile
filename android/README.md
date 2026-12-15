# QuickSend pentru Android

Evenimentele, clientul recunoscut, telefonul înregistrat pentru notificări push și mesajele în aplicație. Android 6+ (API 23), fără alte dependențe.

```kotlin
import ro.quicksend.sdk.QuickSend

class MagazinApp : Application() {
    override fun onCreate() {
        super.onCreate()
        QuickSend.start(this, "CHEIA_DE_TRACKING")
    }
}

QuickSend.screen("Produs", mapOf("product_id" to "755"))
QuickSend.track("add_to_cart", mapOf("product_id" to "755", "price" to 49.9, "quantity" to 1))
QuickSend.identify(email = "ana@exemplu.ro")
QuickSend.reset()
```

ID-ul și versiunea aplicației se citesc singure. Merge și din Java: `QuickSend.start(this, "CHEIA_DE_TRACKING")`.

## Notificări push

Aplicația folosește Firebase Cloud Messaging. Dă-i SDK-ului ID-ul de instalare Firebase:

```kotlin
class MesajeFirebase : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) {
        QuickSend.setPush(installationId, enabled = NotificationManagerCompat.from(this).areNotificationsEnabled())
    }
}
```

Pentru aplicațiile rămase pe tokenuri, `setPushToken(token)` din `onNewToken`. Când notificarea deschide aplicația:

```kotlin
QuickSend.pushOpened(intent.extras)?.let { link -> /* deschide ecranul pentru link */ }
```

## Mesaje în aplicație

De la 1.1.0, mesajele scrise în QuickSend apar de la sine peste aplicație, cu Views și Compose. Spune unde duc linkurile lor:

```kotlin
QuickSend.setMessageLinkListener { url -> router.open(url) } // true: ai deschis tu ecranul; altfel, Android deschide linkul
```

Cât omul plătește: `QuickSend.holdMessages(true)`, apoi `false`. Cum le încerci: [documentația](https://quicksend.ro/docs/mesaje-in-aplicatie).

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
| `setMessageLinkListener` | unde duc linkurile mesajelor din aplicație |
| `holdMessages` | ține mesajele pe loc, de exemplu la plată |

Evenimentele standard și proprietățile lor sunt în [documentație](https://quicksend.ro/docs/api#evenimente).

## De știut

- **Cheia de tracking e publică.** Cheia REST (`sk_live_…`) nu se pune niciodată în aplicație.
- **ID-ul aplicației** se adaugă întâi în Setări › Integrare tehnică și API. Altfel evenimentele sunt refuzate.
- **Fără rețea,** evenimentele așteaptă pe telefon, cel mult 1.000 și cel mult 7 zile.
- **Acordul:** pornit cu `wait`, SDK-ul nu păstrează și nu trimite nimic până la `consent(true)`.
- **Modul de test** (`test: true`) marchează evenimentele și scrie în consolă de ce a fost refuzat unul.
