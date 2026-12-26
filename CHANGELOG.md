# Registro de cambios / Changelog

Todos los cambios destacables de este proyecto se documentan en este
fichero. El formato sigue [Keep a Changelog](https://keepachangelog.com/es/1.1.0/)
y el proyecto usa [versionado semántico](https://semver.org/lang/es/).

All notable changes to this project are documented in this file. The
format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and this project adheres to [Semantic Versioning](https://semver.org/).

## [4.20] - 2026-12-26

### Corregido / Fixed

- La banda roja de descarga de histórico queda centrada y
  con barra de progreso: «● Bajando histórico · Exterior
  (2 de 3)», barra que se llena con las horas recibidas de
  la serie en curso y debajo, en letra menor, «quedan 92 de
  168». El título «Estación BAR218HG» también va centrado.
  / The red history-download band is now centred with a
  progress bar: "● Bajando histórico · Exterior (2 de 3)",
  a bar that fills with the hours received of the current
  series and, below it in smaller type, "quedan 92 de 168".
  The "Estación BAR218HG" title is centred too.

## [4.19] - 2026-12-26

### Corregido / Fixed

- El aviso rojo de descarga de histórico va ahora en dos
  líneas con sentido («Bajando histórico de Exterior (2 de 3)»
  y debajo «quedan 168 de 168»), sin partir ninguna unidad.
  Y minimizar la app ya no corta la descarga: un servicio en
  primer plano la sostiene hasta que termina, y entonces se
  para y la desconexión automática sigue como siempre. / The
  red history-download notice now uses two meaningful lines
  ("Bajando histórico de Exterior (2 de 3)" with "quedan 168
  de 168" below), never splitting a unit. And minimising the
  app no longer cuts the download short: a foreground service
  holds it until it finishes, then stops and the usual
  auto-disconnect carries on.

## [4.18] - 2026-12-18

### Añadido / Added

- Icono de batería de la unidad principal en la tarjeta
  Interior, con el mismo criterio que los sensores: verde
  lleno si está correcta, rojo con «!» si está baja y «?»
  solo si nunca se supo. El último estado conocido se
  conserva entre aperturas hasta conectar de nuevo. / Base
  unit battery icon on the Interior card, with the same
  criterion as the sensors: full green when OK, red with
  "!" when low and "?" only if it was never known. The last
  known state is kept across reopenings until the next
  connection.

## [4.17] - 2026-12-18

### Corregido / Fixed

- Las tarjetas de sensor ya no repiten la edad dos veces:
  queda solo el aviso corto de arriba («· hace 3 h 16 min»)
  y desaparece la línea «Valores de hace X, no actuales» de
  debajo. Además, los últimos mín/máx de temperatura y
  humedad de cada sensor se guardan y vuelven a salir al
  reabrir sin conectar, en vez de desaparecer. / Sensor
  cards no longer repeat the age twice: only the short note
  at the top ("· 3 h 16 min ago") remains and the "Values
  from X ago, not current" line below is gone. Each
  sensor's last temperature and humidity min/max are also
  kept and shown again when reopening without connecting,
  instead of disappearing.

## [4.16] - 2026-12-18

### Corregido / Fixed

- La línea amarilla con la edad de la previsión retenida
  («Previsión de hace 1 h 30 min») ya no envuelve a dos
  líneas ni tapa el subtítulo de la tarjeta: texto más
  corto y auto-ajuste medido contra el ancho real ya
  maquetado, reajustado si ese ancho llega después o
  cambia. / The yellow line with the held forecast's age
  ("Forecast from 1 h 30 min ago") no longer wraps onto
  two lines or covers the card subtitle: shorter text and
  auto-fit measured against the real laid-out width,
  refitted if that width arrives later or changes.

## [4.15] - 2026-12-18

### Corregido / Fixed

- La última previsión válida de la app se conserva entre
  aperturas y se muestra con su edad («Última previsión de
  hace 2 h 50 min») en vez de caer a «Datos insuficientes»
  cuando los datos tienen más de dos horas. Durante la
  conexión o la descarga tampoco parpadea a insuficiente si
  ya había una válida: se mantiene, con sus motivos, hasta
  tener la nueva. / The app's last valid forecast is kept
  across reopenings and shown with its age ("Last forecast
  from 2 h 50 min ago") instead of falling back to
  "insufficient data" when the data is over two hours old.
  It no longer flickers to insufficient while connecting or
  downloading either: the valid forecast, with its reasons,
  stays until the new one arrives.

## [4.14] - 2026-12-18

### Corregido / Fixed

- El último estado de batería conocido de cada sensor ya no
  caduca a los 30 minutos: aguanta hasta conectar de nuevo y
  se conserva entre aperturas. «?» solo si nunca se supo. /
  Each sensor's last known battery state no longer expires
  after 30 minutes: it holds until the next connection and
  survives reopening the app. "?" only if it was never known.

## [4.13] - 2026-12-17

### Corregido / Fixed

- Icono de batería del sensor con tres estados: sin trama
  reciente «?», batería correcta verde llena sin «?» y
  batería baja roja con «!». Antes la correcta se pintaba
  como desconocida. / Sensor battery icon with three states:
  no recent frame "?", OK battery full green with no "?", and
  low battery red with "!". OK used to render as unknown.

## [4.12] - 2026-12-17

### Corregido / Fixed

- Icono de batería del sensor en la cabecera de la tarjeta,
  como antes de la 4.11, en vez del texto «Batería del
  sensor: correcta». / Sensor battery icon back in the card
  header, as before 4.11, instead of the "sensor battery:
  OK" text.
- En Histórico, las fechas del rango van en una sola línea
  y la letra se autoajusta para que quepa entera sin
  truncarse. / In History, the range dates sit on a single
  line and the type auto-fits so it fits whole, untruncated.

## [4.11] - 2026-12-17

### Corregido / Fixed

- Ningún texto se corta ni se parte por la unidad: confianza,
  motivos, desplegables, leyenda del gráfico y botones se
  autoajustan o envuelven entre palabras con el texto entero. /
  No text is clipped or split from its unit: confidence,
  reasons, dropdowns, chart legend and buttons auto-fit or
  wrap between words with the full text.
- Al desconectar o reconectar quedan las tarjetas con el
  último valor y su edad, sin guiones ni sensores que
  desaparecen. / On disconnect or reconnect the cards keep
  the last value with its age, with no dashes or vanishing
  sensors.
- Batería del sensor en texto claro («correcta»/«baja») en
  vez del icono con interrogante, y edad sin contradicción
  («Valores de ahora»). / Sensor battery in plain text
  ("OK"/"low") instead of the question-mark icon, and
  non-contradictory value age.

## [4.10] - 2026-12-17

### Corregido / Fixed

- Al reconectar sin trama fresca, con la última hora archivada
  de hace más de 60 minutos, la tendencia de presión salía
  vacía y la previsión propia degradaba a la equivalente de
  la estación teniendo histórico. Ahora la tendencia se ancla
  a la última muestra (hasta 2 h, como el valor). / On
  reconnecting without a fresh frame, with the last archived
  hour over 60 minutes old, the pressure trend came out empty
  and the app's own forecast degraded to the station
  equivalent despite having history. The trend now anchors to
  the last sample (up to 2 h, like the value).
- La tarjeta ya no parpadea a «datos insuficientes» durante
  la conexión o la descarga si ya había una previsión propia
  reciente: se mantiene hasta tener la nueva. / The card no
  longer flickers to "insufficient data" while connecting or
  downloading when a recent forecast of its own was shown.
- El nombre del sensor ya no se parte en dos líneas al
  aparecer el aviso de edad del dato. / The sensor name no
  longer wraps onto two lines when the data-age notice shows.

## [4.9] - 2026-12-17

### Cambiado / Changed

- Al terminar de descargar el histórico, la previsión se
  recalcula al momento sin la estabilización de 5-15 min
  (categoría y confianza nuevas); el dato en vivo sigue
  suavizado. / When a history download finishes, the forecast
  is recalculated immediately without the 5-15 min
  stabilisation (new category and confidence); live data
  stays smoothed.

## [4.8] - 2026-12-17

### Añadido / Added

- Previsión de la estación cuando los datos propios no dan para
  la de la app: icono de la consola si el protocolo lo da y, si
  no, el equivalente por presión, siempre diciendo de quién es,
  en vez de «Datos insuficientes». / The station's forecast when
  the app's own data is not enough: the console icon when the
  protocol provides it, otherwise the pressure equivalent,
  always saying whose it is, instead of "insufficient data".
- Lluvia probable frente a niebla por humedad exterior y punto
  de rocío (humedad absoluta, no solo HR bruta), como entrada de
  la previsión y como etiqueta de aprendizaje. / Likely rain
  versus fog from outdoor humidity and dew point (absolute
  humidity, not raw RH alone), as a forecast input and a
  learning label.
- Modelo logístico pequeño de 12 h (lluvia, empeora, mejora,
  helada) con pesos preajustados que se adaptan al entorno con
  el aprendizaje local acotado, sin Internet. / Small 12-hour
  logistic model (rain, worsening, improving, frost) with preset
  weights that adapt to the environment through bounded local
  learning, with no Internet.

### Cambiado / Changed

- El mensaje verde de estado caduca a los 30 min o al reabrir la
  app, lo primero; uno nuevo lo sustituye. / The green status
  message expires after 30 minutes or on reopening the app,
  whichever comes first; a new one replaces it.
- Previsión estable: dato en vivo suavizado, histéresis entre
  categorías y confianza sin saltos a los 5-15 min, salvo cambio
  grande sostenido. / Stable forecast: smoothed live data,
  hysteresis between categories and no confidence jumps within
  5-15 minutes, except for a large sustained change.

### Corregido / Fixed

- Auditoría de seguridad v4.8: perfil BLE completo sin UUID
  duplicados antes de guardar identidad o descargar (el
  protocolo no autentica: un clon completo seguiría siendo
  indistinguible); servicios, características, cola GATT,
  diagnóstico de descarga, caché, instantáneas y CSV legado
  con cotas duras; fusionar una copia que superaría los
  límites se rechaza antes de escribir; exportar ya no retiene
  el cerrojo global durante la escritura; aprendizaje y
  estabilizador de previsión por estación y saneados frente a
  NaN/Infinity y marcas futuras; el dato caducado ya no se
  reinyecta como fresco; altitud y preferencias validadas al
  cargar; sal de identidad débil regenerada; diagnóstico
  copiado marcado sensible y aviso de que la copia de
  seguridad no va cifrada; nombres del manifiesto acotados.
  / v4.8 security audit: complete BLE profile with no
  duplicate UUIDs before storing identity or downloading (the
  protocol does not authenticate: a full clone would still be
  indistinguishable); hard bounds on services,
  characteristics, the GATT queue, download diagnostics,
  cache, snapshots and the legacy CSV; merging a backup that
  would exceed the limits is rejected before writing;
  exporting no longer holds the global lock while writing;
  per-station forecast learning and stabilizer, sanitized
  against NaN/Infinity and future watermarks; stale data is
  no longer reinjected as fresh; altitude and preferences
  validated on load; weak identity salt regenerated; copied
  diagnostics marked sensitive and a note that the backup is
  not encrypted; manifest names bounded.

## [4.7] - 2026-12-16

### Corregido / Fixed

- Auditoría v4.6, graves de archivo: restos de «Sustituir
  conservando» ofrecibles y restaurables en cadena y nunca
  podados sin aviso; exportar avisa de todo lo omitido (respaldo
  pendiente, staging, diario, legado); descartar limpia el
  staging y desbloquea Sustituir; activo no verificable con
  respaldo válido sin diario se ofrece para restaurar; la
  migración CSV v1 conserva el original si hay conflictos o
  líneas no parseables; la poda protege el respaldo recién
  creado aunque el reloj retroceda; cerrojo global de proceso
  para todo el trabajo de archivo. / v4.6 audit, archive
  majors: preserved-restore remains are offered and restorable
  in chain and never pruned silently; export warns about
  everything omitted (pending backup, staging, journal,
  legacy); discarding clears staging and unblocks Replace; an
  unverifiable active archive with a valid backup and no
  journal is offered for restore; CSV v1 migration keeps the
  original on conflicts or unparsable lines; pruning protects
  the just-created backup even if the clock goes backwards;
  process-wide lock for all archive work.
- Bluetooth: reintentos sin escritura probada acotados con fin
  de cola avisado; estación ajena bloquea reloj/descarga/fusión
  hasta decidir y al rechazar se olvida como destino; el
  contador de reconexiones solo se reinicia con servicios
  validados y hay timeout de conexión/descubrimiento; muestras
  ancladas a la escritura del comando al cruzar la hora;
  SETTINGS tardía revalida lo ya fusionado antes del corte;
  cancelar el diálogo de ceros reprograma la desconexión. /
  Bluetooth: retries without a proven write are bounded and
  end the queue with a warning; a foreign station blocks
  clock/download/merge until decided and is forgotten as
  target when rejected; the reconnect counter only resets
  after validated services, with connect/discovery timeouts;
  samples anchor to the command write across the hour; a late
  SETTINGS revalidates what was merged before the cutoff;
  cancelling the zeros dialog reschedules disconnection.
- Interfaz y en vivo: trabajo de archivo único por proceso sin
  duplicar al recrear, diálogos solo en Activity viva, cierre
  SAF fuera del hilo principal y arranque en frío en segundo
  plano; editor con estación capturada y nombrada al confirmar;
  diagnóstico deduplicado y acotado; sin bucle de posts con En
  vivo oculto; aprendizaje que salta huecos permanentes,
  tendencias sin fuga de futuro, refresco sin O(archivo),
  gráfica con rango/columnas/estadísticas cacheados, rango
  Todo que sigue a los datos y caducidad >15 min sin dato
  reciente en hielo, previsión y cabecera. / UI and live:
  process-wide single archive job with no duplication on
  recreation, dialogs only on a live Activity, SAF close off
  the UI thread and cold start in the background; editor
  captures and names its station on confirm; deduplicated,
  bounded diagnostics; no post loop while Live is hidden;
  learning skips permanent gaps, trends have no future leak,
  refresh is not O(archive), chart caches range/columns/stats,
  the All range follows new data, and data older than 15 min
  is not recent for ice, forecast or header.

## [4.6] - 2026-12-16

### Corregido / Fixed

- Auditoría agresiva completa: archivo (huecos >10 años con
  round-trip, corruptos conservados y avisados, exportación
  validada antes de truncar el destino, vincular todo-o-nada
  conservando restos, recuperación sin callejones), descarga/BLE
  (token por petición, reintentos sin quemar intentos sin
  escribir, ancla por canal al cruzar la hora, sincronización
  siempre con resultado y día marcado solo con escritura probada,
  sesiones zombi cerradas, dispositivo no BAR218HG desconectado,
  estación ajena con confirmación, exclusión archivo/descarga) y
  en vivo/previsión/gráficas (caducidad visible, hielo solo con
  Exterior reciente, presión con un solo criterio, caché de
  previsión, aprendizaje sin cuantizar ni entrenar con futuro,
  previsión sin inventar, huecos de gráfica sin escalar por el
  vecino, editor con estación visible y huecos conservables,
  diario completo solo con device-info y todos los canales).
  / Full aggressive audit: archive (gaps over 10 years with
  round-trip, corrupt files kept and reported, export validated
  before truncating the destination, all-or-nothing linking that
  keeps leftovers, recovery with no dead ends), download/BLE
  (per-request token, retries that do not burn attempts without
  writing, per-channel anchor across the hour, sync always
  emitting a result with the day marked only on proven write,
  zombie sessions closed, non-BAR218HG device disconnected,
  foreign station confirmed first, archive/download exclusion)
  and live/forecast/charts (visible staleness, ice only with
  truly recent outdoor data, single pressure criterion, forecast
  cache, learning without quantizing or future training, forecast
  without inventing, chart gaps not scaled by neighbours, editor
  showing its station and preserving gaps, daily complete only
  with device-info and every expected channel).

## [4.5] - 2026-12-16

### Corregido / Fixed

- La descarga de histórico ya no se bloquea a sí misma: tras
  Interior T/H completo, pedir la presión y después los demás
  canales devolvía «ya hay una petición en curso». La petición
  concreta se libera al escribir su comando; el modo histórico
  (y la exclusión con sincronizar la hora) dura toda la cola.
  Simulación completa Interior → presión → Exterior → Dormitorio
  como test permanente.
  / History download no longer blocks itself: after a complete
  indoor T/H burst, requesting pressure and then the other
  channels returned "a request is already in progress". Each
  request is released once its command is written; history mode
  (and exclusion with time sync) lasts the whole queue. Full
  indoor → pressure → outdoor → bedroom simulation as a
  permanent test.

## [4.4] - 2026-12-16

### Corregido / Fixed

- Descartar el respaldo anterior solo se permite si el histórico
  activo se lee y verifica entero (con muestras); si está vacío o
  dañado, el respaldo se conserva. La restauración y la sustitución
  cotejan todos los valores (huella SHA-256 de cada muestra), no
  solo el número de muestras, antes de darse por verificadas.
  / Discarding the previous backup is only allowed when the active
  archive reads and verifies in full (with samples); if it is empty
  or damaged, the backup is kept. Restore and replace compare every
  value (SHA-256 digest of each sample), not just sample counts,
  before being declared verified.
- Vincular histórico importado es todo o nada: con cualquier
  conflicto no se toca ninguna serie de destino y el origen se
  conserva; un fallo de escritura deshace lo ya escrito.
  / Linking an imported archive is all or nothing: any conflict
  leaves every destination series untouched and keeps the source;
  a write failure rolls back what was already written.
- Exportar solo anuncia éxito tras cerrar el fichero; Cancelar
  cierra el flujo y desbloquea un proveedor atascado, y el diálogo
  se queda visible hasta terminar. Sobrescribir trunca el destino.
  / Export only reports success after closing the file; Cancel
  closes the stream and unblocks a stalled provider, and the dialog
  stays visible until it finishes. Overwriting truncates.
- CSV: los nombres que empiezan por =, +, -, @, | o % se prefijan
  para que una hoja de cálculo no los interprete como fórmulas.
  / CSV: names starting with =, +, -, @, | or % are prefixed so a
  spreadsheet cannot interpret them as formulas.
- Bluetooth: cada lectura comprueba que pertenece a la sesión
  actual (generación de sesión); un tiempo de espera GATT cierra la
  sesión en vez de dejar una operación zombi; sincronizar hora e
  histórico se excluyen; la verificación de hora comprueba también
  el reloj de la estación. Al destruir la actividad se para BLE.
  / Bluetooth: every reading is checked against the current
  session (session generation); a GATT timeout closes the session
  instead of leaving a zombie operation; time sync and history
  download exclude each other; time verification also checks the
  station clock. Destroying the activity stops BLE.
- Rangos físicos validados (temperatura, humedad, presión), estado
  en vivo limpio al reconectar, previsión solo con datos recientes,
  histórico anclado a la hora en que se pidió la descarga, editor
  que captura estación y serie al abrir el diálogo, y exportación
  sin retener el cerrojo del archivo (sin congelar la pantalla).
  / Physical ranges validated (temperature, humidity, pressure),
  live state cleared on reconnect, forecast only with recent data,
  history anchored to when the download was requested, editor
  capturing station and series when the dialog opens, and export
  without holding the archive lock (no frozen screen).

## [4.3] - 2026-12-16

### Añadido / Added

- Vincular histórico importado: al cambiar de móvil, el histórico
  importado se puede unir a la estación actual desde Ajustes →
  Archivo (y se ofrece tras importar), sin compartir ni necesitar
  la dirección Bluetooth. La estación de origen solo se elimina
  tras verificar en disco que todo quedó guardado; con conflictos
  o fallos se conserva. / Link imported archive: when changing
  phones, the imported archive can be joined to the current
  station from Settings → Archive (and is offered after import),
  without sharing or needing the Bluetooth address. The source
  station is only removed after verifying on disk that everything
  was saved; on conflicts or failures it is kept.
- Descartar el respaldo anterior pendiente, con confirmación, para
  que una sustitución sin verificar no bloquee «Sustituir» para
  siempre. / Discard the pending previous backup, with
  confirmation, so an unverified replace does not block "Replace"
  forever.

### Corregido / Fixed

- Restauración: un fallo de almacenamiento durante la recuperación
  ya no puede darla por buena; se validan las series recuperadas
  una a una en disco y ambas copias se conservan hasta verificar.
  La restauración del respaldo pendiente va con diario propio.
  / Restore: a storage failure during recovery can no longer mark
  it as good; recovered series are validated one by one on disk
  and both copies are kept until verified. Restoring the pending
  backup now has its own journal phase.
- Descarga Bluetooth: «recibido» ya no es «guardado». Si la fusión
  no se pudo escribir, el canal queda incompleto y reintentable,
  y la cola no se marca completa. Las migraciones antiguas ya no
  borran el fichero original hasta verificar el nuevo. / Bluetooth
  download: "received" is no longer "saved". If the merge could
  not be written, the channel stays incomplete and retryable, and
  the queue is not marked complete. Legacy migrations no longer
  delete the original file until the new one is verified.
- Exportar copia y CSV en un hilo de trabajo con progreso y
  cancelación; importar y vincular también fuera del hilo
  principal. La versión en Ajustes se lee del paquete. / Backup
  and CSV export on a worker thread with progress and
  cancellation; import and linking also off the main thread. The
  version in Settings is read from the package.

## [4.2] - 2026-12-16

### Corregido / Fixed

- Robustez de la copia de seguridad tras la auditoría de la 4.1:
  una sustitución interrumpida ya no puede afirmar que el archivo
  original está intacto sin comprobarlo; si algo no verifica se
  conservan ambas copias y el diario, y el archivo anterior apartado
  se ofrece para restaurar al arrancar. Un original que no verifica
  ya no se declara «restaurado y verificado». Restaurar el respaldo
  conserva también lo que hubiera en su sitio, apartado como un
  respaldo más, en vez de borrarlo. Con el histórico vacío ya no se
  ofrece exportar una copia que no se podría reabrir. Exportar ya no
  carga la copia entera en memoria: valida y escribe serie a serie.
  El README compila con `bash build.sh`, sin depender del bit de
  ejecutable. / Backup robustness after the 4.1 audit: an interrupted
  replace can no longer claim the original archive is intact without
  checking; if anything fails verification both copies and the journal
  are kept and the set-aside previous archive is offered for restore
  on startup. An original that does not verify is no longer declared
  "restored and verified". Restoring the pending backup also keeps
  whatever was in its place, set aside as another backup instead of
  deleting it. With an empty archive, exporting a backup that could
  not be reopened is no longer offered. Export no longer loads the
  whole backup into memory: it validates and writes series by series.
  The README builds with `bash build.sh`, without depending on the
  executable bit.

## [4.1] - 2026-12-16

### Corregido / Fixed

- Exportación e importación de copias corregidas definitivamente:
  exportar aplica los mismos límites que importar (estaciones,
  series, muestras y tamaños) y se rechaza antes de escribir nada
  si el archivo los supera, así la app nunca genera un ZIP que
  ella misma rechace. «Fusionar» cuenta solo las muestras que
  quedaron guardadas y avisa en pantalla si la fusión fue
  parcial. «Sustituir» verifica la copia en su sitio antes de
  darla por buena, conserva el respaldo previo hasta verificar y
  lo ofrece para restaurar si algo no verifica; un archivo vacío
  ya no resucita datos de un respaldo antiguo sin diario de
  restauración, y los respaldos previos se podan a los dos más
  recientes. Instrucciones de compilación del README corregidas
  para coincidir con `build.sh`. / Backup export and import fixed
  for good: export applies the same limits as import (stations,
  series, samples and sizes) and is rejected before writing
  anything if the archive exceeds them, so the app never
  generates a ZIP it would itself reject. "Merge" counts only
  samples that were actually saved and warns on screen if the
  merge was partial. "Replace" verifies the backup in place
  before accepting it, keeps the previous archive until verified
  and offers to restore it if anything fails verification; an
  empty archive no longer resurrects data from an old backup
  without a restore journal, and previous backups are pruned to
  the two most recent. README build instructions corrected to
  match `build.sh`.

## [3.28] - 2026-12-16

### Añadido / Added

- Selector en el histórico de presión: Estación, Nivel del mar
  o Las dos, solo al elegir «Presión». La presión a nivel del
  mar se calcula al mostrarla desde la presión archivada y la
  altitud configurada, sin migrar el histórico existente; sin
  altitud configurada se avisa en vez de inventar el valor. /
  Pressure history selector: Station, Sea level or Both, shown
  only when "Pressure" is selected. Sea-level pressure is
  computed on display from the archived pressure and the
  configured altitude, with no migration of the existing
  archive; with no altitude configured it warns instead of
  inventing a value.

### Corregido / Fixed

- El botón de altitud en Ajustes ya muestra el valor nuevo al
  guardarlo o quitarlo, y una altitud no válida avisa en el
  propio diálogo sin cerrarlo. Exportar e importar copias,
  el selector de ficheros, los permisos y el Bluetooth
  apagado también avisan en pantalla en vez de dejar solo
  constancia en el diagnóstico; cada pestaña refresca sus
  textos al entrar. / The altitude button in Settings now
  shows the new value when saved or removed, and an invalid
  altitude warns inside the dialog without closing it.
  Backup export/import, the file picker, permissions and
  Bluetooth being off also report on screen instead of only
  in the diagnostic log; each tab refreshes its texts when
  opened.

## [3.27] - 2026-12-16

### Añadido / Added

- Alerta de hielo parpadeante en la tarjeta de previsión,
  equivalente al ICE ALERT de la estación: se enciende con
  Exterior ≤ 3,0 °C y punto de rocío ≤ 1,0 °C, o con Exterior
  ≤ 0 °C, y se apaga al superar 3,5 °C. / Blinking ice alert in
  the forecast card, equivalent to the station's ICE ALERT: it
  turns on with outdoor ≤ 3.0 °C and dew point ≤ 1.0 °C, or with
  outdoor ≤ 0 °C, and turns off above 3.5 °C.

## [3.26] - 2026-12-16

### Corregido / Fixed

- Restauración atómica de copias: la copia se prepara y verifica
  entera antes de sustituir el histórico, y si Android cierra la app
  a mitad del reemplazo, al arrancar se completa el cambio o se
  recupera el archivo anterior; nunca queda vacío ni a medias. /
  Atomic backup restore: the backup is fully staged and verified
  before replacing the archive, and if Android closes the app
  mid-replacement, startup either completes the swap or recovers the
  previous archive; it is never left empty or half-written.
- Límites de importación coherentes con la exportación: la copia
  máxima que la app exporta (32 estaciones × 13 series) se puede
  restaurar. / Import limits consistent with export: the largest
  backup the app exports (32 stations × 13 series) can be restored.

## [3.25] - 2026-12-16

### Cambiado / Changed

- Importación de copias ZIP endurecida: el nombre de cada entrada se
  valida antes de descomprimirla y hay límites por entrada, de número
  de entradas, de estaciones y de muestras. / ZIP backup import
  hardened: each entry name is validated before decompressing it, with
  limits per entry and on entry, station and sample counts.
- `build.sh` separa la contraseña del almacén y la de la clave, y
  admite espacios en nombres de fichero. / `build.sh` separates the
  keystore and key passwords and handles spaces in file names.
- GitHub Actions fijadas a hashes SHA completos. / GitHub Actions
  pinned to full SHA hashes.

## [3.24] - 2026-12-16

### Corregido / Fixed

- El diagnóstico copiable ya no incluye la dirección Bluetooth de la
  estación en el registro de conexión. / The copyable diagnostic no
  longer includes the station Bluetooth address in the connection log.
- El código publicado declara la misma versión que la APK. / The
  published source now declares the same version as the APK.

- La verificación del ajuste de hora ya no marca en rojo por el byte
  de estado de la estación, que cambia por sí solo. / The clock-sync
  verification no longer flags red because of the station status byte,
  which changes by itself.

## [3.23] - 2026-12-16

### Corregido / Fixed

- Regresión de la v3.22 que impedía recibir datos en vivo: la app
  conectaba con la estación pero ninguna notificación Bluetooth quedaba
  activa. / Regression in v3.22 that prevented receiving live data: the
  app connected to the station but no Bluetooth notification was ever
  enabled.

## [3.22] - 2026-12-15

### Añadido / Added

- Integración continua con GitHub Actions: las 11 suites de pruebas se
  compilan y ejecutan en cada cambio. / Continuous integration with
  GitHub Actions: all 11 test suites are built and run on every change.
- Formularios bilingües para reportar problemas y sugerir mejoras en
  Issues. / Bilingual issue forms for bug reports and feature requests.

### Cambiado / Changed

- El diagnóstico copiable ya no incluye las coordenadas de la estación
  ni su dirección Bluetooth. / The copyable diagnostic no longer
  includes the station coordinates or its Bluetooth address.
- Un dispositivo solo se guarda como estación conocida tras confirmar
  que expone el servicio de la BAR218HG. / A device is only stored as
  the known station after confirming it exposes the BAR218HG service.
- «Mantener conectado» explica su límite: si Android cierra la app en
  segundo plano, la conexión se pierde hasta reabrirla. / "Keep
  connected" now explains its limit: if Android closes the app in the
  background, the connection is lost until it is reopened.

### Corregido / Fixed

- Una suite de pruebas no compilaba tal como estaba publicada. / One
  test suite did not compile as published.

## [3.21] - 2026-12-15

### Añadido / Added

- Primera publicación del proyecto: app Android independiente y sin
  Internet para la estación Oregon Scientific BAR218HG, con datos en
  vivo, histórico local permanente, previsión de 12 horas y gráficos.
  La interfaz de la app está en español. / First release of the project:
  independent, offline Android app for the Oregon Scientific BAR218HG
  weather station, with live data, a permanent local history archive,
  a 12-hour forecast and charts. The app interface is in Spanish.
