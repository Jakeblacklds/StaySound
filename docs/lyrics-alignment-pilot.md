# Cómo mejorar las letras palabra por palabra en StaySound

**Evaluación local del 14 de diciembre de 2026 · Generador de escritorio para macOS**

## Cómo probar el motor integrado

En el reproductor de escritorio para Mac con Apple Silicon, abre los ajustes de letra de una canción local. Selecciona **Crear** o **Rehacer**. Desde el DMG 1.1.4, Music-CTC + Sylla es el único motor de sincronización.

1. Usa **Pegar letra** para introducir el texto completo o **Buscar o transcribir** para recuperar la letra de un proveedor. Si no hay texto disponible, se usa el flujo de transcripción existente. Revisa las repeticiones y elimina etiquetas como `[Estribillo]`. Escribe cada repetición completa.
2. Pulsa **Sincronizar**. El [motor](../src-tauri/python/music_alignment.py) trabaja con la mezcla original en el Mac. Si falla el proceso, la letra guardada queda intacta y puedes corregir el texto y volver a intentarlo.
3. En **Tiempos**, usa **Ir a la siguiente** para saltar a cada marca. Puedes escucharla, ajustar la palabra o pulsar **Marcar revisada**. El editor destaca las diferencias de inicio superiores a 150 ms, identifica si ocurren en una frase repetida de tres o más palabras y señala duraciones dudosas y coros. **Guardar** reemplaza la letra local con la vista previa. Descartarla conserva la versión anterior.
4. Las respuestas entre paréntesis dentro de una línea usan la salida secundaria de Sylla. Una línea entera entre paréntesis conserva el papel principal. Las respuestas se buscan desde medio segundo antes de la frase hasta 1,5 s después. La prueba con una respuesta simulada verifica la superposición de capas. Falta medir su precisión con duetos y coros anotados.

Los [modelos verificados con SHA-256](../src-tauri/python/music_models.py) ocupan unos 4,7 GB en `~/Library/Application Support/com.staysound.desktop/lyrics-music/assets`. La app prepara Python y FFmpeg dentro de `lyrics-music/runtime`. Demucs separa la voz y Whisper aporta la transcripción si falta el texto. El análisis del audio queda en el equipo. Las búsquedas de texto y la instalación inicial requieren internet.

La versión `music-ctc-sylla-v1` produce tiempos de palabra. Desde el DMG 1.1.5 también propone sílabas editables en español e inglés cuando hay evidencia acústica. Se mantiene la edición manual de sílabas y la lectura de letras anteriores. El límite es de 15 minutos y 100 millones de combinaciones entre cuadros y caracteres. La letra tiene que corresponder a la grabación. La detección de frases repetidas ayuda a revisar el resultado, pero no reconstruye automáticamente estrofas que falten.

### Continuidad y sílabas en 1.1.5

En una letra local de Music-CTC + Sylla, abre Tiempos y pulsa **Recalcular con voz**. Se genera una vista previa completa usando el texto actual. Al guardar se reemplaza la temporización, incluidas las correcciones manuales anteriores.

El [refinamiento](../src-tauri/python/music_phrasing.py) conserva los inicios. Dentro de cada línea une huecos de hasta 150 ms salvo que la voz caiga durante al menos 70 ms. Los huecos mayores exigen continuidad tonal. Para extender una nota sostenida se comprueba también el descenso posterior de la voz. Sin pista vocal solo se unen huecos de hasta 100 ms y no se generan sílabas. Los coros permanecen independientes. Los cortes silábicos combinan reglas ortográficas, coincidencia de los dos alineadores por carácter y cambios de espectro cercanos.

Al aplicar la etapa de duración a los seis resultados del piloto con sus pistas vocales, las transiciones contiguas pasaron de 34 a 2.170 de 2.308. Los 2.600 inicios quedaron idénticos. En los 68 finales con referencia antes de pausas la mediana pasó de 91 a 89 ms y el percentil 95 siguió en 579 ms. La continuidad visual no mide por sí sola la exactitud acústica. Falta validar las sílabas con referencias humanas.

### Verificación de la primera versión integrada

La ejecución local con el FFmpeg de la app mantuvo la secuencia de palabras en las ocho canciones. En las seis de evaluación, **2.500 de 2.600** inicios tuvieron un error inferior a 100 ms (96,15 %). La mediana fue de 29 ms y el percentil 95 de 92 ms. Se señalaron 241 palabras para revisión, incluidas las cuatro con un error de al menos 500 ms. En los 68 finales antes de una pausa, el error mediano fue de 91 ms y el percentil 95 de 579 ms. Cinco palabras tuvieron tiempos distintos de los del prototipo de la tabla inferior. Se verificó el editor con una salida real del motor y una conexión nativa simulada.

## Dónde se pierde la sincronización en el flujo anterior

1. [El generador](../web/src/components/LocalLyricsGenerator.tsx) separa la voz, transcribe con Whisper y empareja las palabras del proveedor con lo reconocido. A partir de 0,38 de coincidencia puede usar el texto del proveedor. Las palabras que el modelo no oye reciben tiempos estimados. Una letra correcta puede quedar asociada a otra repetición del estribillo.
2. [El flujo de Rust](../src-tauri/src/karaoke.rs) recorta la voz por línea para MFA. [La votación](../src-tauri/python/experimental_alignment.py) compara MFA con Qwen por frase y Qwen con contexto. Esas dos pasadas comparten modelo. Si sus inicios coinciden dentro de 150 ms, pueden imponerse aunque ambas estén siguiendo el mismo error. Cuando la voz correcta quedó fuera del recorte, el análisis local tiene poco margen para recuperarla.
3. La votación elige un intervalo completo según el acuerdo de **inicio**. Un acierto al entrar tampoco garantiza cuánto dura una vocal. SOFA aporta fonemas en inglés y una segunda pasada de MFA los refina en español. [El análisis acústico](../src-tauri/python/refine_sustains.py) puede mover el comienzo de una línea y ajustar el final. Se evaluó con esta etapa activada.
4. Las voces secundarias entre paréntesis se marcan después de alinear. Para superponer voces conviene identificarlas antes y resolver dos secuencias temporales. Las ramas actuales de MFA y Qwen están orientadas a inglés y español. El idioma se decide principalmente por línea.

En *Palabras*, línea 8, la referencia empieza a los **99,820 s**. El borrador y MFA la colocan en 77,420 s. El motor actual acaba en 78,900 s y la combinación global en 99,770 s. En *Give Me the Same* hay un contraejemplo. La línea 43 tiene referencia en 177,936 s y el prototipo aún se anticipa 2,756 s. Ambas canciones se usaron para calibrar.

## Método

Se eligieron ocho grabaciones completas de [JamendoLyrics MultiLang](https://huggingface.co/datasets/jamendolyrics/jamendolyrics), cuatro en inglés y cuatro en español. Los modelos recibieron la letra sin tiempos. El motor de escritorio recibió también los saltos de línea. El evaluador verificó el orden y la cobertura de las palabras. Todos los cálculos se hicieron localmente con grabaciones públicas.

- **Calibración**. *Give Me the Same* y *Palabras* aportaron 534 palabras. Se redondeó la corrección del sesgo mediano de cada modelo al cuadro más cercano de 20 ms. Resultaron +80 ms para Sylla y −40 ms para Music-CTC. Se corrigieron los inicios y se conservaron los finales dentro de los límites vecinos, con un mínimo de 40 ms. El ajuste de Music-CTC por sí solo empeoró la mediana de prueba de 29 a 42 ms.
- **Prueba**. Las otras seis canciones aportaron 2.600 palabras y 68 finales de línea seguidos por una pausa de al menos 400 ms. Se excluyó la última línea si no había una entrada posterior para medir la pausa. Se agrupan palabras, por lo que las canciones con más palabras pesan más. El percentil 95 indica el error absoluto que cubre al menos el 95 % de las marcas.
- **Comparación**. Se ejecutaron los scripts reales de transcripción, conciliación, MFA, Qwen, SOFA y refinamiento acústico mediante el [banco de pruebas](../scripts/lyrics-sync-eval/README.md). Para CTC se analizaron bloques de 20 s con hasta 2 s de contexto a cada lado y se unieron las predicciones centrales antes de buscar la secuencia completa mediante Viterbi. Se usó la voz principal de Sylla y un decodificador propio basado en torchaudio. Los números son locales, independientes de las métricas publicadas con Lockstep.

## Resultados de prueba

| Método | Mediana de inicio | P95 de inicio | Inicios <100 ms | Inicios con error ≥500 ms | Mediana de final | P95 de final |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| StaySound actual | 50 ms | 481 ms | 78,1 % | 127 | 188 ms | 1319 ms |
| Music-CTC sin ajuste | 29 ms | 92 ms | 96,2 % | 7 | 515 ms | 1238 ms |
| Music-CTC con fin de voz | 29 ms | 92 ms | 96,2 % | 7 | 146 ms | 1884 ms |
| Sylla sin ajuste, mezcla | 69 ms | 158 ms | 73,0 % | 8 | 91 ms | 554 ms |
| Sylla calibrado, mezcla | 35 ms | 112 ms | 93,1 % | 7 | 91 ms | 554 ms |
| Sylla calibrado, voz separada | 36 ms | 117 ms | 92,7 % | 12 | 88 ms | 474 ms |
| **Music-CTC + Sylla** | 29 ms | 93 ms | 96,1 % | 4 | 91 ms | 579 ms |

| Canción | Palabras | Actual <100 ms | Fusión <100 ms | Errores ≥500 ms, actual → fusión |
| --- | ---: | ---: | ---: | ---: |
| The Statement · hip-hop EN | 581 | 89,7 % | 99,5 % | 28 → 0 |
| Te recuerdo · hip-hop ES | 458 | 71,6 % | 95,2 % | 8 → 0 |
| Peyote · rock EN | 147 | 66,7 % | 89,1 % | 7 → 1 |
| Esencia · folk ES | 334 | 76,9 % | 96,1 % | 23 → 0 |
| Bad Side · R&B EN | 440 | 70,2 % | 91,4 % | 43 → 3 |
| Quiero y puedo · hip-hop ES | 640 | 80,9 % | 98,6 % | 18 → 0 |

En las seis canciones mejoró el porcentaje de entradas con menos de 100 ms de error. Las cuatro desviaciones de al menos medio segundo se concentran en *Peyote* y *Bad Side*. Para los finales quedan cinco errores de esa magnitud y solo 68 marcas comparables. Los archivos finales del motor de escritorio pasaron las comprobaciones de contención para 374 líneas, 3.134 palabras, 3.689 unidades silábicas y 520 notas en las ocho canciones.

La fusión promedia los dos inicios corregidos y conserva los finales de Sylla cuando caben. La variante de fin de voz usa los inicios originales de Music-CTC y busca la primera caída de energía vocal posterior, sin adelantar la siguiente palabra. Esta última redujo el error mediano de final de 515 a 146 ms, pero dejó 17 de 68 finales con errores de medio segundo o más. La combinación reduce ese recuento a cinco.

Un aviso de revisión por desacuerdo superior a 150 ms entre el inicio original de Music-CTC y el corregido de Sylla habría señalado 68 de 2.600 palabras. Capturó 4 de los 7 errores de Music-CTC de al menos medio segundo. Ese aviso sirve para priorizar la escucha. Los dos modelos están emparentados y pueden coincidir en una respuesta errónea.

## Prioridades del piloto y trabajo pendiente

**Caso pendiente del motor anterior.** En el borrador de *Bad Side*, las siete palabras de la línea 61 comparten los mismos 40 ms. Durante la limpieza de solapamientos, MFA acortó la línea a 30 ms y dejó seis palabras fuera por 10 ms. Rust rechaza ese resultado. El evaluador ahora reproduce el respaldo al borrador y reintenta con Qwen, como hace el generador. También aparecieron tres palabras de duración cero en los borradores de *The Statement* y *Esencia*. Conviene detectar estos intervalos colapsados antes de recortar el audio y volver a alinear la sección completa, conservando las líneas vecinas correctas.

| Prioridad | Cambio | Cómo comprobarlo |
| --- | --- | --- |
| 1 | Se integró la alineación global sobre la mezcla original. Se conserva la transcripción para obtener texto cuando falta. | Comparar por canción el error de inicio, los saltos de 500 ms o más y los finales antes de pausas. Conservar las correcciones manuales. |
| 2 | El editor muestra el origen y las diferencias. Queda señalar interpolaciones del motor anterior. Reintentar por sección cuando fallen varias palabras consecutivas. | Medir cuántos errores se corrigen por minuto de revisión y cuántas alertas son falsas. |
| 3 | Identificar estribillos repetidos, omisiones y añadidos antes de forzar todo el texto. Permitir saltos con penalización y usar las marcas de línea fiables como orientación. | Probar letras con un estribillo ausente, una repetición extra, introducciones habladas y versiones en directo. |
| 4 | Separar voz principal y respuestas antes de alinear. En notas largas, revisar finales con evidencia de fonemas, tono y silencio. Evitar estirar una sílaba solo porque siga sonando un coro. | Anotar por separado la entrada de cada cantante, el último sonido y las sílabas sostenidas. |
| 5 | Validar en el reproductor y con otro conjunto antes de activar por defecto. | Medir latencia de salida y animación al reproducir, pausar y buscar. Reservar artistas nuevos, otros idiomas, cambios de idioma dentro de una línea, metal, regional mexicano, reguetón, acústicos, dúos y directos. |

La prueba no mide la transcripción libre, el retardo de pantalla, la precisión silábica, ni la calidad perceptiva por escucha. Las seis canciones sirvieron para comparar variantes durante el desarrollo, por lo que hace falta validación independiente. Tres son hip-hop. Se desconoce si las grabaciones aparecieron en el entrenamiento de los modelos. Los tiempos de ejecución solaparon procesos y no se usaron como comparación de velocidad.

## Modelos, licencias y publicaciones

- [Music-CTC](https://huggingface.co/mrfakename/w2v-bert-2.0-music-lyrics-ctc) declara MIT. Su ficha recomienda trabajar con la mezcla y advierte que los picos CTC son débiles para estimar finales. Es la primera alternativa que probaría para inicios si se desea descargar un solo modelo adicional.
- [Sylla 600M](https://huggingface.co/radiant-lyrics/sylla-600m-v1) declara GPL-3.0 y ofrece una cabeza adicional para coros. Conviene revisar las condiciones antes de distribuir la función. Los pesos se descargan por separado. Cada modelo principal ocupa alrededor de 2,33 GB en su formato original. Se usaron secuencialmente.
- [Echora MMS](https://huggingface.co/hcX02/echora-mms-300m-multilingual-lyrics-forced-aligner) incluye español y una segunda salida para voces superpuestas. El autor lo limita a uso personal no comercial y restringe la redistribución. Se excluyó del piloto.
- [Qwen3-ASR y ForcedAligner](https://github.com/QwenLM/Qwen3-ASR) ofrecen una alternativa para transcripción e idiomas. El soporte del modelo requiere cambios adicionales en el selector de idioma, la segmentación y los diccionarios de StaySound.
- [Huang y Benetos, ISMIR 2025](https://github.com/jhuang448/LyricsAlignment-Multilingual) estudian alineación multilingüe con separación vocal. [MIREX 2026](https://music-ir.org/mirex/wiki/2026%3ALyrics-to-Audio_Alignment_Results) evalúa estrategias para repeticiones. Su conjunto y sus métricas difieren de esta prueba.

## Correcciones al evaluador anterior

El resumen ahora excluye las canciones marcadas con desplazamiento constante y rechaza referencias que solo contienen tiempos de línea. Informa cobertura, percentil 95 y número de errores de al menos 500 ms. El cálculo de finales requiere que la última palabra real haya coincidido. Antes una penúltima palabra podía ocupar su lugar. Los percentiles usan el método de rango más próximo.
