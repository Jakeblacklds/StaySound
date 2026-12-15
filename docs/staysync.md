# StaySync en StaySound

El motor independiente mantiene la implementación de referencia en el paquete Python `staysync`. El escritorio incluye una copia de tres archivos para funcionar en equipos sin un checkout de StaySync. La compilación no necesita una carpeta hermana ni una descarga de código.

Desde la raíz de StaySound, para actualizar la copia y verificarla con el proyecto independiente:

```sh
python3 scripts/sync-staysync.py ../StaySync
python3 scripts/sync-staysync.py ../StaySync --check
python3 -m unittest discover -s src-tauri/python -p test_music_alignment.py
```

Las pruebas de duración necesitan NumPy. El paquete de referencia 0.1.0 y la app comparten modelos, calibración, Viterbi y refinamiento de finales. La interfaz de escritorio prepara las propuestas de sílaba por línea y se ocupa de Demucs. La herramienta independiente acepta texto, una pista vocal opcional o el comando externo Demucs. Para material bilingüe conviene revisar la segmentación, porque la detección automática de la herramienta se hace por canción.

El porcentaje estima el progreso global por etapas y tiene en cuenta si ya hay voz separada en caché. El cursor marca el audio recorrido en cada pasada sobre la forma de onda del reproductor. Si no se puede decodificar, se muestra una línea de tiempo. Durante la segunda pasada se muestra una frase provisional del centro de cada tramo con voz principal según los tiempos de la primera pasada. Al activar movimiento reducido se conservan los datos y se omiten las animaciones.
