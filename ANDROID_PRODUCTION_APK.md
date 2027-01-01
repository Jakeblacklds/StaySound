# APK de produccion en Android Studio

## 1) Configurar firma

1. Crea tu keystore (si no la tienes) en la carpeta `android`:

```bash
keytool -genkeypair -v -storetype PKCS12 -keystore android/release-keystore.jks -alias staysound-release -keyalg RSA -keysize 2048 -validity 10000
```

2. Copia `android/key.properties.example` a `android/key.properties` y completa los valores reales.

Ejemplo:

```properties
storeFile=release-keystore.jks
storePassword=TU_PASSWORD_STORE
keyAlias=staysound-release
keyPassword=TU_PASSWORD_KEY
```

## 2) Build desde Android Studio

1. Abre la carpeta `android` en Android Studio.
2. Espera el sync de Gradle.
3. Ve a `Build > Generate Signed Bundle / APK`.
4. Selecciona `APK` y elige el módulo `app`.
5. Usa el keystore `android/release-keystore.jks`.
6. Selecciona build variant `release` y finaliza.

APK generado en:

`android/app/build/outputs/apk/release/app-release.apk`

## 3) Ajustes ya aplicados

- Firma de release via `android/key.properties` (obligatoria para `release`).
- Minify (R8) habilitado: `android.enableMinifyInReleaseBuilds=true`.
- Shrink resources habilitado: `android.enableShrinkResourcesInReleaseBuilds=true`.
- Arquitecturas de release: `armeabi-v7a,arm64-v8a`.
- `versionCode` definido en `app.config.js`.

## 4) Publicar una actualización en GitHub

Sube `APP_VERSION` y `ANDROID_VERSION_CODE` en `app.config.js`. Genera el APK ARM64 y el manifiesto para el tag de la release.

```bash
bun run android:publish:release -- --github-tag v1.1.4 --notes "Novedades visibles en el aviso de actualización."
```

El comando deja el APK versionado y `android-latest.json` en `out/android/`. Usa `--skip-build` si ya compilaste el APK de esa versión. Adjunta ambos archivos a la release de `Jakeblacklds/StaySound` antes de marcarla como la más reciente.

StaySound consulta `android-latest.json` al iniciar y desde Ajustes. El aviso muestra la versión y las notas. Cuando tocas **Actualizar**, la app verifica el nombre del paquete, el `versionCode`, el SHA-256 y la firma antes de abrir el instalador de Android. Android puede pedir permiso para instalar APK desde StaySound.

En una release solo de escritorio, conserva el APK estable y adjunta una copia del manifiesto de Android vigente. Su URL sigue apuntando al APK de la release donde se publicó. Conserva también el manifiesto de escritorio y su paquete de actualización cuando publiques solo Android.

## 5) Actualizar instalaciones anteriores

Las versiones anteriores a Android 1.1.4 pueden consultar el manifiesto de Supabase Storage que traían configurado. Publica la release en GitHub y después ejecuta `bun run android:publish:release -- --skip-build --apk-url <URL del APK en GitHub> --notes "…"`. Requiere `SUPABASE_SERVICE_ROLE_KEY` y la URL del proyecto en `.env`. El manifiesto apunta al APK de GitHub porque Supabase rechaza archivos de ese tamaño. También se puede instalar el APK de GitHub una vez sobre la versión anterior.
