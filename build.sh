#!/bin/sh
# Needs: JDK, aapt, dalvik-exchange, zipalign, apksigner, android-sdk-platform-23 (Ubuntu packages)
set -e
JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
KEY=${KEYSTORE:-$HOME/.xstrike-debug.jks}
rm -rf build && mkdir -p build/classes
javac --release 8 -cp "$JAR" -d build/classes src/com/xstrike/blackops/*.java
dalvik-exchange --dex --output=build/classes.dex build/classes
aapt package -f -0 arsc -M AndroidManifest.xml -I "$JAR" -F build/unsigned.apk
(cd build && aapt add unsigned.apk classes.dex >/dev/null)
zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias debug -keyalg RSA -validity 10000 -dname CN=XStrikeDebug
apksigner sign --ks "$KEY" --ks-pass pass:android --out build/XSTRIKE.apk build/aligned.apk
apksigner verify build/XSTRIKE.apk
