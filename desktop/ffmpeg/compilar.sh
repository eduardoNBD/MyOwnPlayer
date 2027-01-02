#!/usr/bin/env bash
# Compila un FFmpeg mínimo: solo lee archivos locales y solo entiende los formatos de MyOwnPlayer.
# Uso: compilar.sh CARPETA_DE_SALIDA   (Linux, macOS o MSYS2 en Windows)
set -euo pipefail
VERSION=9.1
# Del archivo que se comprobó con la firma del proyecto FFmpeg (clave FCF986EA15E6E293A5644F10B4322F04D67658D8).
# Al cambiar de versión hay que volver a comprobar la firma y anotar la suma nueva.
SUMA=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
salida=$(mkdir -p "$1" && cd "$1" && pwd)
trabajo=$(mktemp -d); trap 'rm -rf "$trabajo"' EXIT
cd "$trabajo"
curl -fsSLO --retry 3 "https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz"
if command -v sha256sum >/dev/null; then suma=(sha256sum); else suma=(shasum -a 256); fi
[ "$("${suma[@]}" < ffmpeg-$VERSION.tar.xz | cut -d' ' -f1)" = "$SUMA" ] || { echo "El código de FFmpeg no es el comprobado" >&2; exit 1; }
tar xf ffmpeg-$VERSION.tar.xz; cd ffmpeg-$VERSION

# El bash de macOS (3.2) se corta con una lista vacía y termina como si todo fuera bien: de ahí la forma de usar «extra».
extra=(); nombre=ffmpeg
case "$(uname -s)" in
  Linux) extra=(--extra-cflags="-fstack-protector-strong -D_FORTIFY_SOURCE=2 -fPIE" --extra-ldflags="-pie -Wl,-z,relro,-z,now") ;;
  MINGW*|MSYS*) extra=(--extra-ldflags="-static"); nombre=ffmpeg.exe ;;
esac
command -v nasm >/dev/null || extra+=(--disable-x86asm)
./configure --disable-everything --disable-autodetect --disable-network --disable-doc --disable-debug --disable-avdevice --disable-swscale \
  --disable-ffplay --disable-ffprobe --enable-small --disable-shared --enable-static ${extra[@]+"${extra[@]}"} \
  --enable-protocol=file,pipe \
  --enable-demuxer=mp3,flac,mov,ogg,wav,aac \
  --enable-decoder=mp3float,flac,aac,alac,vorbis,opus,pcm_u8,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le,pcm_f64le,pcm_alaw,pcm_mulaw,adpcm_ms,adpcm_ima_wav \
  --enable-parser=mpegaudio,flac,aac,vorbis,opus \
  --enable-encoder=pcm_s16le --enable-muxer=pcm_s16le --enable-filter=aresample,aformat,anull,atrim >configuracion.log || { tail -20 configuracion.log; exit 1; }
make -j"$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" "$nombre" >compilacion.log 2>&1 || { tail -30 compilacion.log; exit 1; }
strip "$nombre" 2>/dev/null || true
# Un Mac con chip Apple solo ejecuta programas firmados, aunque sea sin identidad.
if [ "$(uname -s)" = Darwin ]; then codesign --force --sign - "$nombre"; fi
cp "$nombre" "$salida/"; cp COPYING.LGPLv2.1 "$salida/LICENCIA-FFMPEG.txt"
printf 'FFmpeg %s, sin modificar, bajo LGPL 2.1 o posterior.\nCódigo fuente: https://ffmpeg.org/releases/ffmpeg-%s.tar.xz\nSe compila con desktop/ffmpeg/compilar.sh\n' $VERSION $VERSION > "$salida/FFMPEG.txt"
"$salida/$nombre" -hide_banner -version | head -1
ls -l "$salida"
