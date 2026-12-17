#!/bin/bash
# Builds out/Tabside.apk, and out/Tabside-Gestures.apk, which adds the accessibility service in Catcher.java.
# Usage: ANDROID_HOME=/path/to/sdk ./build.sh version number
set -euo pipefail
cd "$(dirname "$0")"
NAME=$1 CODE=$2
JAR=$(ls -d "$ANDROID_HOME"/platforms/android-3[4-6]/android.jar | sort -V | tail -1)
BT=$(ls -d "$ANDROID_HOME"/build-tools/3[4-6].* | sort -V | tail -1)
rm -rf out; mkdir -p out/classes
"$BT/aapt2" compile --dir res -o out/res.zip
mkdir -p out/gen
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --java out/gen -o out/ids.apk out/res.zip
javac -nowarn -Xlint:-options -encoding UTF-8 -source 11 -target 11 -classpath "$JAR" -d out/classes src/app/tabside/*.java $(find third_party out/gen -name '*.java')
find out/classes -name '*.class' -print0 | xargs -0 "$BT/d8" --release --lib "$JAR" --min-api 29 --output out

# Android only accepts an update signed with the same key, so keep the one made the first time.
KEY=${KEYSTORE:-app.keystore}
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass tabside -keypass tabside -alias app -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Tabside"

pack() {    # name of the result, manifest
  "$BT/aapt2" link -I "$JAR" --manifest "$2" --min-sdk-version 29 --target-sdk-version 34 --version-code "$CODE" --version-name "$NAME" -o out/base.apk out/res.zip
  (cd out && zip -q base.apk classes.dex)
  "$BT/zipalign" -f -p 4 out/base.apk out/aligned.apk
  "$BT/apksigner" sign --ks "$KEY" --ks-pass pass:tabside --out "out/$1.apk" out/aligned.apk
  "$BT/apksigner" verify --verbose "out/$1.apk"
  "$BT/aapt2" dump badging "out/$1.apk" | sed -n 1,5p
}
# Where Play Protect refuses downloaded apps that have an accessibility service, the plain one still installs.
mkdir -p out/plain
sed '/<!-- gestures:/,/<!-- \/gestures -->/d' AndroidManifest.xml > out/plain/AndroidManifest.xml
grep -q 'android:name=".Main"' out/plain/AndroidManifest.xml
if grep -q ACCESSIBILITY out/plain/AndroidManifest.xml; then echo "The plain version still has the service."; exit 1; fi
pack Tabside out/plain/AndroidManifest.xml
pack Tabside-Gestures AndroidManifest.xml
