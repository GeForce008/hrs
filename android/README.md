# Wochenplan R&S – Android-App

Installierbare Android-App (APK) mit derselben Oberfläche wie die Web-App.
Die `index.html` wird aus den Assets geladen, Synchronisation läuft über
Firebase Firestore von überall mit Internet.

## Web-Assets aktualisieren

Nach Änderungen an der Web-App:

```bash
./android/sync-web-assets.sh
```

## APK bauen

Voraussetzungen: JDK 17, Android SDK (Platform 34, Build-Tools 34), Gradle 8.7.

```bash
cd android
gradle assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Die Debug-APK lässt sich direkt auf beiden Handys installieren
(Android fragt ggf. nach Erlaubnis für die Installation aus dieser Quelle).
Für Updates einfach eine neue APK mit höherem `versionCode` installieren.

## Native Push-Nachrichten

Noch offen: Für natives Firebase Cloud Messaging fehlt die echte
`google-services.json` aus der Firebase-Konsole (Android-App dort
registrieren, Package-Name `app.wochenplan.rs`). Danach:

1. `google-services.json` nach `android/app/` legen.
2. Google-Services-Plugin und `firebase-messaging` in den Gradle-Dateien ergänzen.
3. Token über die `NativeBridge.getPushToken()` an die Web-App übergeben,
   die es wie das Web-Push-Token im Profil speichert.
4. Cloud Functions aus `../functions/` deployen (siehe `../PUSH-SETUP.md`).
