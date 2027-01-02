#!/usr/bin/env bash
# Reúne en publicacion/ los instaladores ya creados, con el nombre fijo que espera la página de descargas.
# No sube nada. Los que falten (Windows, Mac y el otro procesador de Linux) los añade GitHub al publicar la
# versión (.github/workflows/pc.yml).
set -euo pipefail
cd "$(dirname "$0")/../.."
version=$(sed -nE 's/^ *packageVersion = "([0-9.]+)".*/\1/p' desktop/build.gradle.kts | head -1)
movil=$(sed -nE 's/^ *versionName = "([0-9.]+)".*/\1/p' app/build.gradle.kts)
[ -n "$version" ] && [ "$version" = "$movil" ] || { echo "Las versiones no coinciden: PC $version, teléfono $movil" >&2; exit 1; }

apk=app/build/outputs/apk/release/app-release.apk
grep -q "\"versionName\": \"$version\"" app/build/outputs/apk/release/output-metadata.json || { echo "El APK no es de la $version" >&2; exit 1; }
firmas=("${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/apksigner)
"${firmas[-1]}" verify "$apk" || { echo "El APK no está firmado" >&2; exit 1; }

mkdir -p publicacion; rm -f publicacion/MyOwnPlayer-*
cp "$apk" publicacion/MyOwnPlayer-android.apk
for p in x86_64 aarch64; do f=myownplayer-$version-1.$p.rpm; if [ -f "$f" ]; then cp "$f" publicacion/MyOwnPlayer-fedora-$p.rpm; else echo "Falta $f"; fi; done
for p in amd64 arm64; do f=myownplayer_${version}_$p.deb; if [ -f "$f" ]; then cp "$f" publicacion/MyOwnPlayer-ubuntu-$p.deb; else echo "Falta $f"; fi; done
echo "Listos para la versión v$version:"
cd publicacion && sha256sum MyOwnPlayer-*
