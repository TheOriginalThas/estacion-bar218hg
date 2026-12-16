#!/bin/bash
# Compila y firma la APK sin Gradle.
# Requiere: ANDROID_JAR, ECJ_JAR, BUILD_TOOLS, KEYSTORE,
# KEYSTORE_PASS_FILE y KEY_PASS_FILE (ficheros con las contraseñas
# del almacén y de la clave, nunca en el código).
set -euo pipefail
cd "$(dirname "$0")"
export LANG="${LANG:-C.UTF-8}" LC_ALL="${LC_ALL:-C.UTF-8}"
AJAR="${ANDROID_JAR:?Define ANDROID_JAR (ruta a android.jar)}"
ECJ="${ECJ_JAR:?Define ECJ_JAR (ruta a ecj.jar)}"
BT="${BUILD_TOOLS:?Define BUILD_TOOLS (ruta a build-tools)}"
KS="${KEYSTORE:?Define KEYSTORE (ruta al almacén de claves)}"
PASS_FILE="${KEYSTORE_PASS_FILE:?Define KEYSTORE_PASS_FILE}"
KEY_PASS_FILE="${KEY_PASS_FILE:?Define KEY_PASS_FILE}"
KEY_ALIAS="${KEY_ALIAS:-personal}"
OUT="${OUT:-Estacion BAR218HG v3.27.apk}"

rm -rf build
mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$AJAR" --manifest AndroidManifest.xml \
  -o build/base.apk build/res.zip
mapfile -t SOURCES < <(find src -name '*.java' -print0 | sort -z | tr '\0' '\n')
java -Dfile.encoding=UTF-8 -jar "$ECJ" -encoding UTF-8 -proc:none \
  -source 1.8 -target 1.8 -bootclasspath "$AJAR" \
  -d build/classes "${SOURCES[@]}"
mapfile -t CLASSES < <(find build/classes -name '*.class' -print0 | sort -z | tr '\0' '\n')
"$BT/d8" --min-api 31 --lib "$AJAR" --output build/dex "${CLASSES[@]}"
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f -p 4 build/base.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "file:$PASS_FILE" --key-pass "file:$KEY_PASS_FILE" \
  --out "$OUT" build/aligned.apk
"$BT/apksigner" verify --verbose --print-certs "$OUT"
ls -la "$OUT"
