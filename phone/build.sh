#!/bin/bash
# Builds app/viewfinder.apk with the plain SDK tools (no Gradle).
#   build.sh           signed with Android's debug key
#   build.sh release   signed with the release key, asks for its password. KEY=file chooses another key.
# For a new release, first raise versionCode and versionName in app/AndroidManifest.xml.
set -e
case "$1" in
  "") SIGN=(--ks ~/.android/debug.keystore --ks-pass pass:android);;
  release) KEY=$(realpath "${KEY:-$HOME/keys/viewfinder-release.jks}"); [ -f "$KEY" ] || { echo "No release key at $KEY"; exit 1; }; SIGN=(--ks "$KEY");;
  *) echo "usage: build.sh [release]"; exit 1;;
esac
cd "$(dirname "$0")/app"   # output: phone/app/viewfinder.apk
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}; BT=$SDK/build-tools/35.0.0; JAR=$SDK/platforms/android-34/android.jar
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
javac -nowarn -source 11 -target 11 -cp "$JAR" -d "$T/c" src/*.java
"$BT/d8" --release --min-api 33 --lib "$JAR" --output "$T" $(find "$T/c" -name '*.class')
"$BT/aapt2" compile --dir res -o "$T/res.zip"
"$BT/aapt2" link "$T/res.zip" -o "$T/a.apk" --manifest AndroidManifest.xml -I "$JAR"
(cd "$T" && zip -q a.apk classes.dex)
"$BT/zipalign" -f 4 "$T/a.apk" "$T/b.apk"
"$BT/apksigner" sign "${SIGN[@]}" --out "$T/signed.apk" "$T/b.apk"
mv "$T/signed.apk" viewfinder.apk; ls -l viewfinder.apk
"$BT/aapt2" dump badging viewfinder.apk | head -1; "$BT/apksigner" verify --print-certs viewfinder.apk | grep -E "DN|SHA-256" | head -2
