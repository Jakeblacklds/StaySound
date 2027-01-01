# StaySync en StaySound

El motor independiente mantiene la implementación de referencia en el paquete Python `staysync`. El escritorio incluye una copia de seis módulos para funcionar en equipos sin un checkout de StaySync. La compilación no necesita una carpeta hermana ni una descarga de código.

Desde la raíz de StaySound, para actualizar la copia y verificarla con el proyecto independiente:

```sh
python3 scripts/sync-staysync.py ../StaySync
python3 scripts/sync-staysync.py ../StaySync --check
python3 -m unittest discover -s src-tauri/python -p test_music_alignment.py
```

Las pruebas de duración necesitan NumPy. El paquete de referencia 0.1.0 y la app comparten modelos, calibración, Viterbi y refinamiento de finales. La interfaz de escritorio prepara las propuestas de sílaba por línea y se ocupa de Demucs. La herramienta independiente acepta texto, una pista vocal opcional o el comando externo Demucs. Para material bilingüe conviene revisar la segmentación, porque la detección automática de la herramienta se hace por canción.

El porcentaje estima el progreso global por etapas y tiene en cuenta si ya hay voz separada en caché. El cursor marca el audio recorrido en cada pasada sobre la forma de onda del reproductor. Si no se puede decodificar, se muestra una línea de tiempo. Durante la segunda pasada se muestra una frase provisional del centro de cada tramo con voz principal según los tiempos de la primera pasada. Al activar movimiento reducido se conservan los datos y se omiten las animaciones.

## Recálculo al editar

StaySound conserva las puntuaciones acústicas de la última grabación en `lyrics-music/cache/staysync-last.f32` dentro del directorio de datos local. Ocupan unos 21 MiB por minuto con voz principal y 32 MiB con coros. El archivo se puede eliminar con la aplicación cerrada. El motor lo reemplaza al analizar otra grabación.

La clave incluye el audio decodificado, las versiones de los modelos y bibliotecas, el dispositivo de inferencia y el uso de coros. Un cambio incompatible o un fallo de integridad provoca un análisis completo. Al editar el texto se vuelven a calcular la alineación, los finales, las sílabas y las marcas de revisión. La separación de voz tiene su propia caché independiente.

En StaySync independiente se activa con `--cache-dir` o `cache_dir=`. Las pruebas del motor requieren las dependencias de StaySync, incluidas NumPy y PyTorch.

## Sesiones de análisis

El proyecto independiente contiene los seis módulos compartidos. `music_models` instala y verifica los archivos, `music_inference` gestiona los modelos y los lotes, `music_cache` conserva las puntuaciones FP32, `music_alignment` aplica la letra, `music_recovery` revisa entradas en conflicto y `music_phrasing` refina los finales y las sílabas. Ejecuta el sincronizador tras editar el proyecto independiente.

StaySound añade dos adaptadores. `karaoke/staysync.rs` mantiene un proceso Python por aplicación, serializa solicitudes por tuberías privadas y lo cierra tras 90 segundos sin actividad. `staysync_worker.py` traduce las solicitudes a llamadas de StaySync. El editor sigue validando el resultado antes de mostrarlo. El intercambio entre procesos ya no requiere guardar el borrador y el resultado en archivos por canción.

En Mac con al menos 16 GiB se conservan los dos modelos y se procesan pares de ventanas de igual tamaño. El umbral es una decisión conservadora de implementación, pendiente de pruebas en más equipos. Se usa una ventana por vez con coros, y se carga un modelo por vez en equipos más pequeños. Si el modo residente informa memoria insuficiente, se libera la sesión y se reintenta una sola vez en modo secuencial. Ese proceso sigue en modo secuencial hasta su cierre. La caché distingue tamaños de lote.

Para probar el transporte con un borrador real, configura `STAYSYNC_TEST_ROOT` con un directorio de prueba que contenga `assets`, y define `STAYSYNC_TEST_PYTHON`, `STAYSYNC_TEST_FFMPEG`, `STAYSYNC_TEST_AUDIO`, `STAYSYNC_TEST_DRAFT` y opcionalmente `STAYSYNC_TEST_VOCALS`. La prueba escribe en `engine` y `cache` dentro de esa raíz.

```sh
cargo test --manifest-path src-tauri/Cargo.toml --lib karaoke::staysync::tests::local_round_trip -- --ignored
```

## Mediciones locales del 15 de diciembre de 2026

Mac M5 Pro con 24 GiB. La separación vocal quedó fuera de los tiempos. Los valores corresponden a ejecuciones individuales de prueba con los modelos ya descargados. Sirven para comparar versiones en este equipo.

| Trabajo | Proceso por solicitud | Proceso reutilizable |
| --- | ---: | ---: |
| El Listón de Tu Pelo, primera solicitud | 19.49 s | 18.47 s |
| Peyote, otra canción | 17.09 s | 11.71 s |
| El Listón de Tu Pelo, tras procesar Peyote | 19.39 s | 13.70 s |
| Corrección de texto con caché | 1.53 s | 0.76 s |

Se comprobó el resultado completo de seis solicitudes contra las referencias de ambas canciones y una modificación de texto. Coincidieron los seis. Este control comprueba que las optimizaciones conservan los resultados. Para medir la precisión absoluta hacen falta tiempos anotados por personas.

### Prueba aislada de Core ML

Se convirtió Music-CTC con coremltools 9.0 en FP32 para CPU y GPU. La entrada de prueba son ventanas interiores de 24 segundos con 20 segundos útiles y 2 segundos de contexto por lado. Cada ventana tiene 1,201 posiciones, de las cuales la última es relleno. Omitir la máscara alteró 11 predicciones en cuatro ventanas. La conversión con máscara conservó las 4,804 predicciones principales, con diferencia absoluta máxima de 0.00448 en las puntuaciones antes de normalizar.

Para evitar materializar tablas repetidas en la conversión, se calculó el producto de cada consulta con los 73 vectores de distancia distintos antes de seleccionar los valores por posición. En PyTorch esta variante conservó las puntuaciones en las dos canciones de prueba, sin una mejora consistente de velocidad.

Tras el calentamiento, en cuatro ventanas consecutivas procesadas de una en una, Music-CTC tardó 2.45 s en PyTorch MPS y 1.62 s en Core ML. Esta medición excluye la conversión, la carga inicial, Sylla y la alineación. El paquete de prueba ocupó aproximadamente 2.4 GiB adicionales. El tiempo de preparación inicial y la cobertura limitada de la prueba desaconsejan habilitar esta variante de forma predeterminada.

En una segunda prueba híbrida se sustituyeron las puntuaciones de Music-CTC de nueve ventanas interiores de El Listón de Tu Pelo (180 segundos útiles) por las de Core ML. Los extremos de la canción y Sylla conservaron las puntuaciones de referencia. Al recalcular la letra, el resultado completo coincidió, incluidas las 196 palabras. En esta configuración la preparación del modelo y la primera inferencia tardaron juntas más de un minuto. No se incluye el paquete convertido en StaySound.

## Recuperación de frases en 1.1.28

Al crear el borrador, una línea TTML con voz principal y una respuesta en `backgroundText` conserva el texto principal. El editor ofrece «Recuperar y recalcular» si la misma fuente aún está disponible y reproduce exactamente la letra guardada al aplicar el filtro anterior. La recuperación genera una vista previa. Solo «Guardar» reemplaza el archivo local.

Para desacuerdos grandes y consecutivos al comienzo de una frase, `music_recovery.py` busca una entrada en la decodificación libre de Music-CTC y vuelve a alinear el intervalo delimitado por las palabras vecinas. Solo acepta la propuesta si ambos modelos concuerdan localmente y se conserva el orden. Las palabras ausentes en la fuente no se inventan.

En una reproducción con las entradas de Thnks fr th Mmrs y Misery, las versiones 1.1.7 y 1.1.27 generaron salidas idénticas entre sí. El fallo de importación eliminaba siete líneas de la primera canción, recuperadas de la fuente local. En Misery la línea 26 pasó de 109050 a 110170 ms, frente a 110132 ms en la fuente. Son dos casos de desarrollo. La coincidencia con el proveedor no equivale a una anotación independiente.
