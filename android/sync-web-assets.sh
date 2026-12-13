#!/bin/sh
# Kopiert die Web-App in die Android-Assets, damit beide Versionen gleich bleiben.
set -e
cd "$(dirname "$0")/.."
cp index.html manifest.webmanifest icon-192.png icon-512.png android/app/src/main/assets/
echo "Web-Assets synchronisiert."
