#!/bin/bash
# Compila el codigo y ejecuta las 11 suites de tests en la JVM.
# Uso: ANDROID_JAR=/ruta/android.jar ECJ_JAR=/ruta/ecj.jar scripts/run-tests.sh
# Sin ECJ_JAR usa javac del JDK (CI); con ECJ_JAR usa ECJ (local).
set -euo pipefail
cd "$(dirname "$0")/.."
export LANG="${LANG:-C.UTF-8}" LC_ALL="${LC_ALL:-C.UTF-8}"
AJAR="${ANDROID_JAR:?Define ANDROID_JAR (ruta a android.jar)}"
rm -rf build/test-classes build/test-data-*
mkdir -p build/test-classes
if [ -n "${ECJ_JAR:-}" ]; then
  java -Dfile.encoding=UTF-8 -jar "$ECJ_JAR" -encoding UTF-8 -proc:none \
    -source 1.8 -target 1.8 -bootclasspath "$AJAR" \
    -d build/test-classes $(find src tests -name '*.java')
else
  javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" \
    -d build/test-classes $(find src tests -name '*.java') 2>/dev/null \
  || javac -encoding UTF-8 --release 8 -cp "$AJAR" \
    -d build/test-classes $(find src tests -name '*.java')
fi
fail=0
for t in tests/Test*.java; do
  name="$(basename "$t" .java)"
  echo "=== $name ==="
  if mkdir -p "build/test-data-$name"
  java -cp "build/test-classes:$AJAR" "$name" "build/test-data-$name" > "build/$name.log" 2>&1; then
    echo "OK $name ($(grep -c '^OK ' "build/$name.log" || true) comprobaciones)"
  else
    echo "FALLO $name"; cat "build/$name.log"; fail=1
  fi
done
exit $fail
