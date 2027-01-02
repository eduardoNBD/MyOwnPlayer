# MyOwnPlayer

Reproductor de música para Android 13 o posterior y para PC (Linux, Windows y Mac), hecho en Kotlin y Compose.
El teléfono y la PC se envían canciones por la red local.

<img src="docs/capturas/portada.png" alt="MyOwnPlayer en la PC y en el teléfono">

### En la PC
<img src="docs/capturas/pc/01-reproductor.png" width="400" alt="Reproductor con la cola"> <img src="docs/capturas/pc/04-canciones.png" width="400" alt="Lista de canciones">
<img src="docs/capturas/pc/05-codigo.png" width="400" alt="Código de verificación al recibir música"> <img src="docs/capturas/pc/10-tema-claro.png" width="400" alt="Tema claro">

### En el teléfono
<img src="docs/capturas/03-reproductor.png" width="180" alt="Reproductor"> <img src="docs/capturas/04-letra.png" width="180" alt="Letra sincronizada"> <img src="docs/capturas/02-albumes.png" width="180" alt="Álbumes"> <img src="docs/capturas/13-codigo.png" width="180" alt="Código de verificación de un envío">

Más capturas en [`docs/capturas`](docs/capturas). Las portadas y los nombres pertenecen a sus artistas y sellos, y solo se muestran como ejemplo;
la canción de las capturas de letra es ficticia.

## Compilar
Requiere un JDK 21 y el SDK de Android (ruta en `local.properties`).

    export JAVA_HOME=~/Android/jdk-21
    ./gradlew assembleRelease            # APK en app/build/outputs/apk/release
    ./gradlew testDebugUnitTest          # pruebas locales
    ./gradlew connectedDebugAndroidTest  # pruebas en un teléfono o emulador

### PC
FFmpeg se compila una vez por sistema, desde su código fuente firmado (en Windows, dentro de MSYS2):

    bash desktop/ffmpeg/compilar.sh desktop/recursos/linux-x64   # o linux-arm64, windows-x64, macos-arm64, macos-x64
    ./gradlew :desktop:test
    ./gradlew :desktop:run                   # abrir la app
    ./gradlew :desktop:createDistributable   # carpeta lista para usar

Instaladores de Linux (.rpm y .deb, con Docker): `desktop/instaladores/linux.sh`.
Para publicar una versión, `desktop/instaladores/publicar.sh` los reúne junto al APK en `publicacion/`.
Los de Windows (.msi) y Mac (.dmg) solo se pueden crear en su propio sistema: lo hace `.github/workflows/pc.yml`.

`myownplayer.jks` y `keystore.properties` firman la app y no están en git. Haz una copia segura:
sin ellos no se pueden instalar actualizaciones sobre la versión ya instalada.

## Código
`comun/src` lo usan las dos apps; `app` y `desktop` tienen solo lo propio de cada sistema, con los mismos nombres.
- `scan`: búsqueda y filtros. `MusicSource` aísla el acceso a archivos.
- `metadata`: letras (LRC o texto) y datos, leídos y escritos con código propio en Kotlin (`metadata/tags`) sobre una copia del archivo.
- `playback`: Media3 en el teléfono; en la PC, FFmpeg en un proceso aparte y ecualizador propio.
- `share`: envío por la red local. Canal cifrado con código de verificación, cuarentena y análisis de cada archivo.
- `ui`: pantallas. `youtube`: reproductor oficial incrustado, solo en el teléfono.

## Licencia
[MIT](LICENSE). Puedes copiarlo y modificarlo conservando el aviso de autoría.

La app de PC incluye [FFmpeg](https://ffmpeg.org) sin modificar, bajo LGPL 2.1 o posterior, como programa aparte.
