# Changelog

## 1.4.0 — 2026-12-21
Segunda revisión: que no se pierda ninguna consulta y que se note si algo va mal.

- 🛟 **Android 7–9: si el móvil se apaga grabando, ya no se pierde la consulta.** Se graba en AAC con cabeceras ADTS (`.aac`), que vale hasta donde llegue, y se pasa a `.m4a` justo antes de enviar, sin recomprimir (`AacPackager`). Antes el `.m4a` sin cerrar era ilegible. En Android 10+ (Opus/OGG) ya se salvaba.
- ⚠️ **Aviso en la pantalla principal** («Hay 2 grabaciones sin enviar. Avisa a la familia.») si Telegram rechaza los envíos o llevan más de un día esperando. El motivo sale en el menú familiar, y «Probar envío ahora» vuelve a enviar lo atascado.
- 📉 Antes de subir el audio se comprueban el token y el chat (`sendChatAction`). Con un token malo se subía entero dos veces en cada intento.
- 👯 Si Android corta un envío lento (a los 10 minutos), el envío se detiene de verdad; antes seguía por su cuenta y el audio podía llegar dos veces.
- ✂️ Partes de 20 MB (~55 min en Opus, ~40 min en AAC) en lugar de 42 MB, para que quepan en esos 10 minutos con mala cobertura.
- ⏸️ Durante una llamada la pantalla y la notificación dicen **EN PAUSA**, y el contador se detiene.
- 🔎 «Buscar chat o grupo» pregunta siempre, aunque solo haya uno, y enseña el @usuario y el número: cualquiera puede escribir al bot con el nombre que quiera.
- 💾 Si no queda espacio, no empieza a grabar y lo dice; si se acaba grabando, para y envía lo que hay.
- 🎙️ Si el micrófono falla tres veces seguidas, para y lo avisa, en vez de abrir partes sin fin.

## 1.3.0 — 2026-11-21
Auditoría de seguridad y de usabilidad.

**Usabilidad**
- 🔓 Mientras graba, la pantalla aparece **encima del bloqueo**: se para pulsando el botón de encendido y tocando PARAR, sin PIN ni patrón (`setShowWhenLocked`).
- ⏹ La notificación tiene el botón **Parar y enviar**, que funciona con el móvil bloqueado. Canal nuevo de importancia normal y sin sonido para que se vea en la pantalla de bloqueo.
- 🎙️ Si se deniega el permiso del micrófono, el botón lo explica y lleva a los ajustes de la app, en vez de quedarse sin hacer nada.
- 🧩 Si Android cierra la app grabando, el widget se refresca al volver a abrirse y un toque sobre un «PARAR» que ya no graba no empieza otra grabación.
- ▶ En el menú familiar, «Oír» se convierte en «⏹ Parar».
- 🔠 El contador y los textos grandes de la pantalla roja no se desbordan con la letra del sistema al máximo; etiquetas y avisos para TalkBack.
- Duración bien estimada de las grabaciones rescatadas en Opus.

**Seguridad**
- 🔒 Solo el widget de la app puede ordenar empezar o parar: entra por un `activity-alias` no exportado y la pantalla principal ignora esa orden por otras vías (antes cualquier app instalada podía parar una consulta).
- 🔒 Grabaciones, token y ajustes excluidos de la copia en la nube **y** de la transferencia a un móvil nuevo (`dataExtractionRules`).
- 🔒 El token se muestra con puntos (botón 👁 para verlo) y el teclado no aprende el nombre, el token ni el Chat ID.

**Mantenimiento**
- AndroidX actualizado: core-ktx 1.17.0, appcompat 1.7.1, WorkManager 2.10.0 (las versiones más recientes exigen el SDK 37). OkHttp sigue en 4.12.

Riesgos aceptados: acceso a los ajustes con el móvil en la mano (sin PIN, por sencillez) y que Telegram no cifre de extremo a extremo los chats con bots (explicado en el README).

## 1.2.2 — 2026-11-20
- ⏱️ Las grabaciones de una sola parte de menos de 10 s se descartan y no se envían (suelen ser toques por error). La pantalla lo avisa en gris: «Muy corta. No se ha enviado.». Las partes cortas de una consulta partida (por una llamada) sí se envían.

## 1.2.1 — 2026-11-20
- 📱 «Probar envío ahora» incluye el modelo del móvil, la versión de Android y si habrá transcripción →A. También se ve al final del menú familiar.

## 1.2.0 — 2026-11-20
- 🎤 En Android 10 o superior se graba en **Opus dentro de OGG** (48 kHz, 48 kbps, ~21 MB por hora), el formato de las notas de voz de Telegram: se ve con onda y permite transcribir con «→A» de Telegram Premium. El M4A enviado como nota de voz llegaba con onda plana y sin «→A».
- En Android 7–9 sigue en AAC/M4A a 64 kbps. El almacén admite `.ogg` y `.m4a`.

## 1.1.2 — 2026-11-20
- 🔎 «Buscar chat o grupo» (antes «Buscar mi Chat ID») comprueba cada chat con `getChat`, descarta los grupos de los que se echó al bot y deja elegir por nombre (👤 / 👥).
- 👥 Si un grupo pasa a supergrupo y cambia de número (`migrate_to_chat_id`), la app guarda el nuevo y reenvía sola.

## 1.1.1 — 2026-11-20
- 🎨 Icono nuevo, igual que la imagen del bot: micrófono blanco con cruz y punto rojo sobre degradado turquesa-azul. Vectorial y adaptativo (con versión monocroma); circular en Android 7.
- 📦 Releases de GitHub con el APK y enlace fijo a la última versión (`releases/latest/download/MedicoMem.apk`).

## 1.1.0 — 2026-11-20
- 🔊 **Tratamiento de voz**: motor nuevo `AudioRecord` → `VoiceProcessor` → `MediaCodec` + `MediaMuxer`, con el `MediaRecorder` de Android como respaldo si el móvil no lo admite.
  - Filtro paso alto de ~90 Hz (golpes en la mesa, aire acondicionado, zumbido).
  - Volumen automático que solo sube cuando detecta voz por encima del ruido medido (máx. +18 dB), sube despacio y baja deprisa.
  - Limitador suave para que la voz cercana no sature.
  - Con una voz lejana simulada (−45 dB, ruido de sala y zumbido de 50 Hz): voz +16 dB, zumbido −11 dB, diferencia voz/ruido de 5 a 11 dB.
- AAC a 32 kHz y 64 kbps; las partes pasan a durar ~1 h 30 min (límite de 42 MB).
- 🔄 Al grabar, la pantalla gira 180° con «▲ HACIA EL MÉDICO ▲» en el borde del micrófono, y muestra un medidor de nivel.
- 🎛️ Menú familiar: interruptor «Mejorar voces», micrófono sin procesar (`VOICE_RECOGNITION`, por defecto), estándar (`MIC`) o modo vídeo (`CAMCORDER`), y consejos de colocación.
- Corrección: `VOICE_RECOGNITION` no activa el control de volumen del fabricante (al contrario de lo que decía el plan inicial); por eso el volumen lo controla ahora la app.

## 1.0.2 — 2026-11-20
- 🎤 Las grabaciones se envían como nota de voz (`sendVoice`); si Telegram la rechaza, como archivo de audio (`sendAudio`).

## 1.0.1 — 2026-11-20
- 🧩 Widget adaptable desde 1×1: solo icono si es pequeño, icono y texto en fila si es ancho y bajo, icono arriba y texto debajo en 2×2 o mayor. El diseño se elige con el tamaño real del widget en todas las versiones de Android.

## 1.0.0 — 2026-11-20
Primera versión, a partir del plan de la grabadora «un solo botón».
- Kotlin + Views XML, `minSdk` 24 (Android 7.0), `targetSdk` 34, APK de ~1 MB.
- Pantalla única con botón gigante verde/rojo, contador, vibración y pitido, anti-doble-toque de 1,5 s y menú familiar oculto (pulsación de 4 s).
- `ForegroundService` de micrófono con `PARTIAL_WAKE_LOCK`; graba con la pantalla apagada.
- Partes de 42 MB por debajo del límite de 50 MB de los bots; cierre limpio ante llamadas (foco de audio), a las 3 h o con la batería al 5 %.
- Cola de envío con `WorkManager` (datos o Wi‑Fi, o solo Wi‑Fi) y `OkHttp` en *streaming* desde disco, con reintentos crecientes que sobreviven a reinicios.
- Almacenamiento privado (`pending/`, `sent/`), borrado de lo enviado a los 15 días y recuperación de grabaciones a medias si el móvil se apaga grabando.
- Widget que abre la app y empieza o para (Android 11+ no deja activar el micrófono desde segundo plano).
