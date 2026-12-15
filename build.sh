#!/bin/bash
# Compila la APK sin Gradle: aapt2 + ECJ + d8 + zipalign (+ apksigner opcional).
# Rutas configurables por variables de entorno; ver README.md.
set -euo pipefail
cd "$(dirname "$0")"
export LANG="${LANG:-C.UTF-8}" LC_ALL="${LC_ALL:-C.UTF-8}"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

BT="${ANDROID_BUILD_TOOLS:?Define ANDROID_BUILD_TOOLS (carpeta de build-tools)}"
AJAR="${ANDROID_JAR:?Define ANDROID_JAR (ruta a android.jar)}"
ECJ="${ECJ_JAR:?Define ECJ_JAR (ruta a ecj.jar)}"

rm -rf build
mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$AJAR" --manifest AndroidManifest.xml -o build/base.apk build/res.zip
mapfile -t SOURCES < <(find src -name '*.java' -print0 | sort -z | tr '\0' '\n')
java -Dfile.encoding=UTF-8 -jar "$ECJ" -encoding UTF-8 -proc:none -source 1.8 -target 1.8 -bootclasspath "$AJAR" \
  -d build/classes "${SOURCES[@]}"
mapfile -t CLASSES < <(find build/classes -name '*.class' -print0 | sort -z | tr '\0' '\n')
"$BT/d8" --min-api 31 --lib "$AJAR" --output build/dex "${CLASSES[@]}"
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f -p 4 build/base.apk build/aligned.apk

if [ -n "${KEYSTORE:-}" ]; then
  : "${KEY_ALIAS:?Define KEY_ALIAS}"
  : "${KEYSTORE_PASS_FILE:?Define KEYSTORE_PASS_FILE}"
  KEY_PASS_FILE="${KEY_PASS_FILE:-$KEYSTORE_PASS_FILE}"
  "$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "file:$KEYSTORE_PASS_FILE" --key-pass "file:$KEY_PASS_FILE" \
    --out "build/EstacionBAR218HG.apk" build/aligned.apk
  "$BT/apksigner" verify --verbose --print-certs "build/EstacionBAR218HG.apk"
  ls -la "build/EstacionBAR218HG.apk"
else
  cp build/aligned.apk "build/EstacionBAR218HG-unsigned.apk"
  echo "APK sin firmar: build/EstacionBAR218HG-unsigned.apk"
  echo "Define KEYSTORE, KEY_ALIAS y KEYSTORE_PASS_FILE (y KEY_PASS_FILE si la clave tiene otra contrasena) para firmarla."
fi
