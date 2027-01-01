<p align="center">
  <img src="web/public/staysound-mark.png" width="88" alt="StaySound">
</p>

<h1 align="center">StaySound</h1>

<p align="center">
  Tu música, sin nube. Un reproductor para Android y Mac que guarda tu biblioteca en tu dispositivo,
  consigue canciones nuevas y enciende la letra palabra por palabra.
</p>

<p align="center">
  <a href="https://github.com/Jakeblacklds/StaySound/releases/latest"><b>Descargar la última versión</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/mac-player.png" width="860" alt="Reproductor de StaySound en Mac con la letra sincronizada">
</p>

## Qué hace

- **Reproduce tu biblioteca.** Lee la música que ya tienes en el teléfono o en una carpeta del Mac: FLAC, ALAC, MP3 o M4A, sin subir nada a ningún servidor.
- **Consigue música nueva.** Buscas una canción, un álbum o un artista y StaySound la descarga desde Soulseek, una red donde las personas comparten sus archivos. Si no aparece ahí, puede reproducirla directamente.
- **Letras sincronizadas.** La letra avanza con la canción, línea a línea y, cuando hay datos, palabra por palabra, con traducción opcional.
- **Modo karaoke.** En Mac separa la voz del instrumental en tu propio equipo y monta un escenario para cantar encima.
- **Se adapta a cada canción.** Los colores de la app salen de la portada que está sonando.
- **Comparte entre tus dispositivos.** Pasa canciones del Mac al teléfono por la misma red Wi‑Fi.

## Android

<p align="center">
  <img src="docs/screenshots/android-home.png" width="260" alt="Inicio en Android">
  &nbsp;
  <img src="docs/screenshots/android-albums.png" width="260" alt="Biblioteca de álbumes en Android">
  &nbsp;
  <img src="docs/screenshots/android-player.png" width="260" alt="Reproductor en Android con la letra">
</p>

Descarga el APK desde [Releases](https://github.com/Jakeblacklds/StaySound/releases/latest) e instálalo. La primera vez la app te pide permiso para leer tu música y, si quieres descargar, una cuenta de Soulseek (se crea sola la primera vez que entras con un usuario nuevo).

## Mac

<p align="center">
  <img src="docs/screenshots/mac-home.png" width="860" alt="Inicio en Mac">
</p>
<p align="center">
  <img src="docs/screenshots/mac-songs.png" width="860" alt="Lista de canciones en Mac">
</p>

Descarga el DMG desde [Releases](https://github.com/Jakeblacklds/StaySound/releases/latest) (Apple Silicon). La app se actualiza sola cuando sale una versión nueva.

## Para desarrolladores

| Parte | Dónde | Tecnología |
|---|---|---|
| App Android | `app/`, `src/`, `modules/` | Expo / React Native con vistas nativas en Kotlin |
| App de escritorio | `web/`, `src-tauri/` | React + Vite dentro de Tauri (Rust) |
| Web de descarga | `sites/landing/` | Next.js |

Requisitos: Node.js 22 o posterior, [Bun](https://bun.sh) (gestor de paquetes), Rust estable, Android SDK para la app móvil y las dependencias de Tauri para el escritorio.

```bash
bun install
```

```bash
# Android: build de producción (APK arm64)
bun run android:build:release
```

```bash
# Escritorio: desarrollo con recarga en caliente
bun run desktop:dev
```

```bash
# Escritorio: app e instalador para el sistema actual
bun run desktop:build
```

Las variables de entorno van en un `.env` local (hay una plantilla en `.env.example`); nunca se suben al repositorio. Las versiones de Android se suben con `bun run version:bump`, que actualiza el número, escribe `CHANGELOG.md` y crea el tag.
