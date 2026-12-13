#!/bin/sh
# Baut die APK ohne Gradle direkt mit den Android Build-Tools.
# Erwartet: JAVA_HOME (JDK 17), ANDROID_SDK (Platform 34, Build-Tools 34),
# KEYSTORE (Signaturschluessel; fuer Updates immer denselben verwenden).
set -e
export PATH="$JAVA_HOME/bin:$PATH"
PROJ="$(cd "$(dirname "$0")" && pwd)"
BT="$ANDROID_SDK/build-tools/34.0.0"
OUT="$(mktemp -d)"
"$PROJ/sync-web-assets.sh"
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.wochenplan.rs" android:versionCode="25" android:versionName="1.13.0">|' \
  "$PROJ/app/src/main/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
"$BT/aapt2" compile --dir "$PROJ/app/src/main/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_SDK/platforms/android-34/android.jar" \
  --manifest "$OUT/AndroidManifest.xml" -A "$PROJ/app/src/main/assets" "$OUT/res.zip"
mkdir -p "$OUT/classes" "$OUT/dex"
"$JAVA_HOME/bin/javac" -encoding UTF-8 \
  -cp "$ANDROID_SDK/platforms/android-34/android.jar" \
  -d "$OUT/classes" "$PROJ/app/src/main/java/app/wochenplan/rs/MainActivity.java"
"$BT/d8" --lib "$ANDROID_SDK/platforms/android-34/android.jar" --min-api 26 \
  --output "$OUT/dex" "$OUT"/classes/app/wochenplan/rs/*.class
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT" && zip -q unsigned.apk -j dex/classes.dex)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$PROJ/wochenplan-rs.apk" "$OUT/aligned.apk"
echo "APK: $PROJ/wochenplan-rs.apk"
