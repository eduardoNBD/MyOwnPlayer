# MyOwnPlayer

Reproductor de música para Android 13 o posterior (Kotlin, Jetpack Compose, Media3).

<img src="docs/capturas/03-reproductor.png" width="180" alt="Reproductor">
<img src="docs/capturas/04-letra.png" width="180" alt="Letra sincronizada">
<img src="docs/capturas/02-albumes.png" width="180" alt="Álbumes">
<img src="docs/capturas/13-codigo.png" width="180" alt="Código de verificación de un envío">

Más capturas en [`docs/capturas`](docs/capturas). La música y las portadas que aparecen son ficticias.

## Compilar
Requiere un JDK 21 y el SDK de Android (ruta en `local.properties`).

    export JAVA_HOME=~/Android/jdk-21
    ./gradlew assembleRelease            # APK en app/build/outputs/apk/release
    ./gradlew testDebugUnitTest          # pruebas locales
    ./gradlew connectedDebugAndroidTest  # pruebas en un teléfono o emulador

`myownplayer.jks` y `keystore.properties` firman la app y no están en git. Haz una copia segura:
sin ellos no se pueden instalar actualizaciones sobre la versión ya instalada.

## Código (`app/src/main/kotlin/com/myownplayer/app`)
- `scan`: búsqueda y filtros. `MusicSource` aísla el acceso a archivos para una futura variante de Google Play.
- `metadata`: letras (LRC o texto) y datos, escritos con TagLib sobre una copia del archivo.
- `playback`: servicio de reproducción, ecualizador y temporizador.
- `share`: envío por Wi-Fi. Canal cifrado con código de verificación, cuarentena y análisis de cada archivo.
- `youtube` y `ui`: reproductor oficial incrustado y pantallas.

## Licencia
[MIT](LICENSE). Puedes copiarlo y modificarlo conservando el aviso de autoría.
