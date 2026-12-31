#!/bin/bash
set -eo pipefail      # any failing step stops the build with a non-zero exit code
cd "$(dirname "$0")"
rm -f build/RevivedWA-v*.apk     # a failed build must not leave an old APK behind
J8=/usr/lib/jvm/java-8-openjdk-amd64
AJAR=/usr/lib/android-sdk/platforms/android-23/android.jar
OUT=build/apk; rm -rf $OUT build/classes; mkdir -p $OUT build/classes build/gen
# Android 2.3+ / Java 6 target; ZXing source needs Java 7 syntax only
$J8/bin/javac -source 1.7 -target 1.7 -encoding UTF-8 -Xlint:-options -bootclasspath $AJAR -d build/classes $(find zx opus -name '*.java')
$J8/bin/javac -source 1.6 -target 1.6 -Xlint:-options -bootclasspath $AJAR -cp build/classes -d build/classes $(find src -name '*.java')
# dex
if command -v dx >/dev/null 2>&1; then
  dx --dex --min-sdk-version=9 --output=$OUT/classes.dex build/classes
else
  dalvik-exchange --dex --output=$OUT/classes.dex build/classes
fi
# resources + manifest
aapt package -f -M AndroidManifest.xml -S res -A assets -I $AJAR -F $OUT/unsigned.apk
(cd $OUT && zip -q unsigned.apk classes.dex)
# sign (v1/JAR signature, SHA1 so that Android 2.x accepts it)
# Release builds: export KEYSTORE=/path/to/release.keystore KEYSTORE_PASS=... KEY_ALIAS=... [KEY_PASS=...]
# Without those, a throw-away local key is generated in signing/ (git-ignored). Apps signed with different keys
# cannot update each other, so keep your release key safe and never commit it.
mkdir -p signing
if [ -z "$KEYSTORE" ]; then
  KEYSTORE=signing/local-debug.keystore; KEYSTORE_PASS=android; KEY_ALIAS=debugkey; KEY_PASS=android
  [ -f "$KEYSTORE" ] || $J8/bin/keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEY_PASS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=RevivedWA (debug)"
fi
: "${KEY_PASS:=$KEYSTORE_PASS}"
$J8/bin/jarsigner -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEY_PASS" -digestalg SHA1 -sigalg SHA1withRSA -signedjar $OUT/signed.apk $OUT/unsigned.apk "$KEY_ALIAS" >/dev/null
VER=$(grep -o 'versionName="[^"]*"' AndroidManifest.xml | cut -d'"' -f2)
zipalign -f 4 $OUT/signed.apk build/RevivedWA-v$VER.apk
ls -l build/RevivedWA-v$VER.apk
