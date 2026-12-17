#!/bin/bash
# Builds Tabside.apk. Usage: ANDROID_HOME=/path/to/sdk ./build.sh version number
set -euo pipefail
cd "$(dirname "$0")"
JAR=$(ls -d "$ANDROID_HOME"/platforms/android-3[4-6]/android.jar | sort -V | tail -1)
BT=$(ls -d "$ANDROID_HOME"/build-tools/3[4-6].* | sort -V | tail -1)
rm -rf out; mkdir -p out/classes
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 34 --version-code "$2" --version-name "$1" -o out/base.apk out/res.zip
javac -nowarn -Xlint:-options -encoding UTF-8 -source 11 -target 11 -classpath "$JAR" -d out/classes src/app/tabside/*.java
find out/classes -name '*.class' -print0 | xargs -0 "$BT/d8" --release --lib "$JAR" --min-api 29 --output out
(cd out && zip -q base.apk classes.dex)
"$BT/zipalign" -f -p 4 out/base.apk out/aligned.apk
# Android only accepts an update signed with the same key, so keep the one made the first time.
KEY=${KEYSTORE:-app.keystore}
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass tabside -keypass tabside -alias app -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Tabside"
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:tabside --out out/Tabside.apk out/aligned.apk
"$BT/apksigner" verify --verbose out/Tabside.apk
"$BT/aapt2" dump badging out/Tabside.apk | head -5
