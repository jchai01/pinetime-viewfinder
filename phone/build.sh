#!/bin/bash
# Builds app/viewfinder.apk with the plain SDK tools (no Gradle).
set -e
cd "$(dirname "$0")/app"   # output: phone/app/viewfinder.apk
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}; BT=$SDK/build-tools/35.0.0; JAR=$SDK/platforms/android-34/android.jar
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
javac -nowarn -source 11 -target 11 -cp "$JAR" -d "$T/c" src/*.java
"$BT/d8" --release --min-api 33 --lib "$JAR" --output "$T" $(find "$T/c" -name '*.class')
"$BT/aapt2" compile --dir res -o "$T/res.zip"
"$BT/aapt2" link "$T/res.zip" -o "$T/a.apk" --manifest AndroidManifest.xml -I "$JAR"
(cd "$T" && zip -q a.apk classes.dex)
"$BT/zipalign" -f 4 "$T/a.apk" "$T/b.apk"
"$BT/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android --out viewfinder.apk "$T/b.apk"
rm -f viewfinder.apk.idsig; ls -l viewfinder.apk
