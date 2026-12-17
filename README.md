# Estación BAR218HG

**Descargar la APK / Download the APK:** [estacion-bar218hg-v4.11.apk](https://github.com/TheOriginalThas/estacion-bar218hg/releases/download/v4.11/estacion-bar218hg-v4.11.apk)

Aplicación Android independiente y de código abierto para consultar una
estación meteorológica **Oregon Scientific BAR218HG** por Bluetooth LE,
sin depender de la app oficial.

> **Aviso:** este es un proyecto independiente, sin afiliación con Oregon
> Scientific. No es la aplicación oficial. «Oregon Scientific» y «BAR218HG»
> son marcas de sus respectivos propietarios; se citan solo para indicar
> compatibilidad.

## Qué hace

- **En vivo:** temperatura y humedad interior y de los canales 1–11, con
  mínimos/máximos y estado de batería de los sensores.
- **Previsión local de 12 horas** a partir de la presión y el sensor
  exterior, con nivel de confianza y motivos justificados con las cifras.
  Combina reglas transparentes con un modelo logístico pequeño de pesos
  preajustados que se adaptan al entorno, y distingue lluvia probable de
  niebla por la humedad y el punto de rocío. Si los datos propios no dan
  para previsión, muestra la de la estación diciéndolo. Aprende de forma
  retrospectiva al descargar el histórico, sin fuga de futuro y guardando
  solo un estado agregado mínimo. La lluvia no se mide, así que las
  etiquetas de aprendizaje son aproximadas.
- **Histórico de la estación:** descarga los 7 días guardados en la
  memoria de la estación (un valor por hora) a un archivo local permanente
  y compacto. Los huecos quedan como huecos: no se inventan datos.
  La descarga automática se intenta solo en la primera conexión del día;
  también puede forzarse con un botón, que reconecta si hace falta.
- **Visor de archivo:** gráficos por rango y parámetro, sensores
  comparables, modo horizontal a pantalla completa, exportación CSV,
  copia de seguridad e importación (con vinculación del histórico
  importado al cambiar de móvil, sin compartir la dirección Bluetooth),
  y editor de puntos.
- **Batería:** se desconecta sola (30 s sin descarga, 30 s tras descargar,
  60 s tras reconectar sin hacer nada), salvo que pidas mantener la
  conexión esa vez. El estado conectado/desconectado se muestra siempre.
- Sincronización de la hora de la estación y ajuste de altitud para la
  presión a nivel del mar.

La aplicación y la APK están en español. Este README es bilingüe, pero la
interfaz no está traducida.

## Permisos y privacidad

Solo dos permisos modernos de Bluetooth:

- `BLUETOOTH_SCAN` (con `neverForLocation`)
- `BLUETOOTH_CONNECT`

Sin Internet, sin ubicación, sin almacenamiento externo, sin cuentas,
sin anuncios y sin rastreadores. Todos los datos quedan en el móvil.
El diagnóstico copiable enmascara la dirección Bluetooth y las
coordenadas (longitud/latitud) de la configuración de la estación, para
que compartirlo no revele dónde está.

## Requisitos

- Android 12 (API 31) o superior, con Bluetooth LE.
- Una estación Oregon Scientific BAR218HG (se anuncia como `IDTW218H`,
  o `IDTW218P` en modo emparejamiento).

## Compilar

Sin Gradle. Necesitas un JDK 17, las build-tools de Android (aapt2, d8,
zipalign, apksigner), la plataforma `android.jar` (API 35), el compilador
ECJ y tu propia clave de firma. El script exige todas estas variables de
entorno (las dos contraseñas van en ficheros, nunca en el código):

```bash
export JAVA_HOME=/ruta/al/jdk17
export PATH="$JAVA_HOME/bin:$PATH"
export BUILD_TOOLS=/ruta/a/build-tools/35.0.0
export ANDROID_JAR=/ruta/a/platforms/android-35/android.jar
export ECJ_JAR=/ruta/a/ecj.jar
export KEYSTORE=/ruta/a/tu-clave.p12
export KEY_ALIAS=tu-alias
export KEYSTORE_PASS_FILE=/ruta/a/fichero-con-la-contrasena-del-almacen
export KEY_PASS_FILE=/ruta/a/fichero-con-la-contrasena-de-la-clave
bash build.sh
```

Eso compila, firma y verifica la APK, y la deja en la raíz del proyecto
como `Estacion BAR218HG v4.11.apk` (puedes cambiar el destino con la
variable `OUT`). No hay APK sin firmar. La clave de firma nunca debe
subirse al repositorio (ver `.gitignore`).

## Tests

En `tests/` hay 11 baterías de tests en Java puro sobre el archivo, el
histórico, los gráficos, la previsión y las políticas de conexión. Se
compilan y ejecutan con `bash scripts/run-tests.sh` (necesita `ANDROID_JAR`;
con `ECJ_JAR` usa ECJ y sin él, `javac`), y GitHub Actions las ejecuta
en cada push y pull request.

## Licencia

MIT. Ver [LICENSE](LICENSE).

---

# Estación BAR218HG (English)

Independent, open-source Android app to read an **Oregon Scientific
BAR218HG** weather station over Bluetooth LE, without relying on the
official app.

> **Note:** this is an independent project, not affiliated with Oregon
> Scientific. It is not the official app. "Oregon Scientific" and
> "BAR218HG" are trademarks of their respective owners; they are mentioned
> only to indicate compatibility.

> **Language:** the app and the APK are in **Spanish**. This README is
> bilingual, but the user interface is not translated.

## What it does

- **Live:** indoor temperature and humidity plus channels 1–11, with
  min/max values and sensor battery status.
- **Local 12-hour forecast** from pressure and the outdoor sensor, with a
  confidence level and reasons justified by the actual figures. It
  combines transparent rules with a small logistic model whose preset
  weights adapt to the environment, and tells likely rain apart from fog
  using humidity and dew point. When its own data is not enough, it shows
  the station's forecast and says so. It learns retrospectively when the
  history is downloaded, with no future leakage and only a minimal
  aggregate state kept. Rain is not measured, so the learning labels are
  approximate.
- **Station history:** downloads the 7 days stored in the station's
  memory (one value per hour) into a permanent, compact local archive.
  Gaps stay gaps: no data is invented. The automatic download is attempted
  only on the first connection of the day; it can also be forced with a
  button, which reconnects if needed.
- **Archive viewer:** charts by range and parameter, comparable sensors,
  landscape full-screen mode, CSV export, backup and import (with
  linking of the imported archive when changing phones, without sharing
  the Bluetooth address), and a point editor.
- **Battery:** it disconnects on its own (30 s with no download, 30 s
  after downloading, 60 s after reconnecting with no activity), unless you
  ask to keep the connection that time. The connected/disconnected state
  is always shown.
- Station clock synchronisation and altitude setting for sea-level
  pressure.

## Permissions and privacy

Only two modern Bluetooth permissions:

- `BLUETOOTH_SCAN` (with `neverForLocation`)
- `BLUETOOTH_CONNECT`

No Internet, no location, no external storage, no accounts, no ads and no
trackers. All data stays on the phone. The copyable diagnostic masks the
Bluetooth address and the station configuration coordinates
(longitude/latitude), so sharing it does not reveal where the station is.

## Requirements

- Android 12 (API 31) or later, with Bluetooth LE.
- An Oregon Scientific BAR218HG station (it advertises as `IDTW218H`, or
  `IDTW218P` in pairing mode).

## Building

No Gradle. You need a JDK 17, the Android build-tools (aapt2, d8,
zipalign, apksigner), the `android.jar` platform (API 35), the ECJ
compiler and your own signing key. The script requires all of these
environment variables (both passwords live in files, never in code):

```bash
export JAVA_HOME=/path/to/jdk17
export PATH="$JAVA_HOME/bin:$PATH"
export BUILD_TOOLS=/path/to/build-tools/35.0.0
export ANDROID_JAR=/path/to/platforms/android-35/android.jar
export ECJ_JAR=/path/to/ecj.jar
export KEYSTORE=/path/to/your-key.p12
export KEY_ALIAS=your-alias
export KEYSTORE_PASS_FILE=/path/to/keystore-password-file
export KEY_PASS_FILE=/path/to/key-password-file
bash build.sh
```

That builds, signs and verifies the APK, leaving it in the project root
as `Estacion BAR218HG v4.11.apk` (set `OUT` to change the destination).
There is no unsigned APK. The signing key must never be uploaded to the
repository (see `.gitignore`).

## Tests

`tests/` contains 11 plain-Java test suites covering the archive, history,
charts, forecast and connection policies.

## Licence

MIT. See [LICENSE](LICENSE).
