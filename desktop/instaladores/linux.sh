#!/usr/bin/env bash
# Crea los instaladores .rpm y .deb en la raíz del proyecto. Requiere Docker y JAVA_HOME (JDK 21).
set -euo pipefail
cd "$(dirname "$0")/../.."
docker build -q -t myownplayer-instaladores desktop/instaladores
# label=disable: en Fedora permite leer la carpeta sin cambiarle las etiquetas de seguridad.
dentro() { docker run --rm --security-opt label=disable --user "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD:/proyecto" -w /proyecto myownplayer-instaladores "$@"; }
# FFmpeg se compila dentro: hecho en un sistema reciente no funcionaría en los anteriores.
marca=desktop/recursos/.linux-contenedor
[ -f $marca ] || { dentro bash desktop/ffmpeg/compilar.sh desktop/recursos/linux-x64; touch $marca; }
./gradlew :desktop:createDistributable
version=$(sed -n 's/.*packageVersion = "\(.*\)"/\1/p' desktop/build.gradle.kts)
dentro bash desktop/instaladores/empaquetar.sh "$version"
ls -lh myownplayer*"$version"*
