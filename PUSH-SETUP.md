# Push-Benachrichtigungen einrichten

Der Code ist vorbereitet. Damit Push bei geschlossener App ankommt, fehlen
noch drei Schritte in der Firebase-Konsole (Projekt `haushalt-86c88`).

## 1. Echte App-Konfiguration kopieren

In der App stehen bei `messagingSenderId` und `appId` noch Platzhalter.
Firebase-Konsole → Projekteinstellungen (Zahnrad) → Allgemein → „Meine Apps“
→ Web-App → Konfiguration kopieren. Die Werte in `index.html`
(`BUILTIN_FIREBASE_CONFIG`) und in `firebase-messaging-sw.js` ersetzen.

## 2. Web-Push-Zertifikat erzeugen (VAPID)

Firebase-Konsole → Projekteinstellungen → Cloud Messaging →
„Web-Push-Zertifikate“ → „Schlüsselpaar generieren“.
Den öffentlichen Schlüssel in `index.html` bei `FCM_VAPID_KEY` eintragen.
Der Schlüssel ist öffentlich und darf im Code stehen.

## 3. Cloud Functions deployen (Blaze-Tarif nötig)

Cloud Functions laufen nur im Blaze-Tarif („zahlen, was man nutzt“).
Bei der Nutzung von zwei Personen sind das voraussichtlich nur Cent-Beträge.

```bash
npm install -g firebase-tools
firebase login
cd functions && npm install && cd ..
firebase deploy --only functions
```

## Danach auf beiden Handys

1. App neu laden (ggf. „Seite komplett neu laden“ im Setup-Tab).
2. Eigenes Profil wählen.
3. Extras → Setup → „Benachrichtigungen erlauben“ tippen und erlauben.
4. Test: App schließen, Partner trägt etwas auf den Einkaufszettel ein.
   Die Push-Nachricht muss auf dem Sperrbildschirm erscheinen.

## Was gepusht wird

- Spiele: „Du bist dran“ bei UNO, Schiffe versenken und Memory
- Neuer Einkaufs-Eintrag, Kühlschrank-Notiz, Gutschein, erledigte Aufgabe
- Neuer Kalender-Termin (nicht an den Ersteller)
- Erinnerungen an Aufgaben und Termine (Vorlaufzeit aus den Einstellungen)
- Morgendlicher Tagesüberblick ab 08:30 Uhr

Die Schalter in Extras → Setup → Benachrichtigungen steuern auch den Push.
