#!/bin/bash
# Build manuale Bixi Finanza (zero dipendenze).
# Richiede: JDK 17, Android SDK build-tools 34 + platform 34, kotlinc.
# Variabili: JAVA_HOME, ANDROID_SDK, KOTLINC_HOME, KEYSTORE, KEYSTORE_PASS, KEY_PASS
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
OUT="$SRC/build"
BT="${ANDROID_SDK:-$HOME/Android/Sdk}/build-tools/34.0.0"
AJAR="${ANDROID_SDK:-$HOME/Android/Sdk}/platforms/android-34/android.jar"
KOTLINC="${KOTLINC_HOME:-$HOME/kotlinc}/bin/kotlinc"
rm -rf "$OUT"; mkdir -p "$OUT/compiled" "$OUT/classes" "$OUT/dex" "$OUT/gen"
"$BT/aapt2" compile --dir "$SRC/app/src/main/res" -o "$OUT/compiled/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJAR" --manifest "$SRC/app/src/main/AndroidManifest.xml" --java "$OUT/gen" "$OUT/compiled/res.zip" --min-sdk-version 26 --target-sdk-version 34
"$KOTLINC" -classpath "$AJAR" -d "$OUT/classes" "$SRC/app/src/main/java/app/bixifinanza/Main.kt" "$OUT/gen/app/bixifinanza/R.java"
"$BT/d8" --lib "$AJAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class') "${KOTLINC_HOME:-$HOME/kotlinc}/lib/kotlin-stdlib.jar"
cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ -n "$KEYSTORE" ]; then
  "$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:$KEY_PASS" --out "$SRC/BixiFinanza.apk" "$OUT/aligned.apk"
  "$BT/apksigner" verify --print-certs "$SRC/BixiFinanza.apk"
else
  cp "$OUT/aligned.apk" "$SRC/BixiFinanza-unsigned.apk"
  echo "KEYSTORE non impostata: prodotto BixiFinanza-unsigned.apk"
fi
