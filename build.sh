#!/usr/bin/env bash
set -euo pipefail
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
PLAT=$(ls -d "$ANDROID_HOME"/platforms/android-* | sort -V | tail -1)
NDK=${ANDROID_NDK_HOME:-$ANDROID_NDK_LATEST_HOME}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
rm -rf out
for pair in arm64-v8a:aarch64-linux-android24 armeabi-v7a:armv7a-linux-androideabi24; do
  abi=${pair%%:*}
  mkdir -p out/lib/$abi
  "$TC/${pair##*:}-clang" -shared -fPIC -O2 -Wall -Wl,-z,max-page-size=16384 \
    -o out/lib/$abi/libm3u.so m3u.c
done
mkdir -p out/classes
javac -source 8 -target 8 -encoding utf-8 -classpath "$PLAT/android.jar" -d out/classes src/*.java
"$BT/d8" --lib "$PLAT/android.jar" --min-api 24 --output out $(find out/classes -name '*.class')
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/raw.apk --manifest AndroidManifest.xml -I "$PLAT/android.jar" \
  --min-sdk-version 24 --target-sdk-version 34 out/res.zip
(cd out && zip -qr raw.apk lib classes.dex)
"$BT/zipalign" -f -p 4 out/raw.apk out/aligned.apk
keytool -genkeypair -keystore out/debug.jks -storepass android -keypass android \
  -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname CN=Debug
"$BT/apksigner" sign --ks out/debug.jks --ks-pass pass:android --out out/tvguide.apk out/aligned.apk
echo "APK: out/tvguide.apk"
