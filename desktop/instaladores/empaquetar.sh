#!/usr/bin/env bash
# Lo llama linux.sh dentro del contenedor. Los paquetes no llevan scripts: solo copian archivos.
set -euo pipefail
version=$1; deb=$(dpkg --print-architecture); aqui=desktop/instaladores; t=$(mktemp -d); trap 'rm -rf "$t"' EXIT; r=$t/raiz
mkdir -p "$r"/{opt,usr/bin,usr/share/applications,usr/share/icons/hicolor/512x512/apps,usr/share/doc/myownplayer}
cp -r desktop/build/compose/binaries/main/app/MyOwnPlayer "$r/opt/myownplayer"
ln -s /opt/myownplayer/bin/MyOwnPlayer "$r/usr/bin/myownplayer"
cp $aqui/myownplayer.desktop "$r/usr/share/applications/"
cp desktop/iconos/icono.png "$r/usr/share/icons/hicolor/512x512/apps/myownplayer.png"
cp LICENSE "$r/usr/share/doc/myownplayer/copyright"
chmod -R u=rwX,go=rX "$r"
[ -x "$r/opt/myownplayer/lib/app/resources/ffmpeg" ] || { echo "FFmpeg no es ejecutable" >&2; exit 1; }

so() { for l in libX11.so.6 libXext.so.6 libXi.so.6 libXrender.so.1 libXtst.so.6 libGL.so.1 libEGL.so.1 libasound.so.2 libfontconfig.so.1; do printf '%s()(64bit) ' $l; done; }
cat > "$t/p.spec" <<S
%global __os_install_post %{nil}
%global debug_package %{nil}
%global _build_id_links none
%global _binary_payload w6.xzdio
Name: myownplayer
Version: $version
Release: 1
Summary: Reproductor de música que comparte canciones con tu teléfono
License: MIT AND LGPL-2.1-or-later AND GPL-2.0-only WITH Classpath-exception-2.0
URL: https://github.com/eduardoNBD/MyOwnPlayer
AutoReqProv: no
Requires: $(so)
Recommends: gtk3
%description
Busca la música de tu carpeta personal, muestra sus letras y la envía o recibe por la red local.
%install
cp -a $r/. %{buildroot}/
%files
%defattr(-,root,root)
/opt/myownplayer
/usr/bin/myownplayer
/usr/share/applications/myownplayer.desktop
/usr/share/icons/hicolor/512x512/apps/myownplayer.png
/usr/share/doc/myownplayer
S
rpmbuild -bb --quiet --define "_topdir $t/rpm" "$t/p.spec"
cp "$t"/rpm/RPMS/*/*.rpm .

mkdir "$r/DEBIAN"
cat > "$r/DEBIAN/control" <<S
Package: myownplayer
Version: $version
Architecture: $deb
Maintainer: MyOwnPlayer <https://github.com/eduardoNBD/MyOwnPlayer>
Installed-Size: $(du -sk "$r/opt" | cut -f1)
Section: sound
Priority: optional
Homepage: https://github.com/eduardoNBD/MyOwnPlayer
Depends: libc6 (>= 2.35), libx11-6, libxext6, libxi6, libxrender1, libxtst6, libgl1, libegl1, libasound2t64 | libasound2, libfontconfig1
Recommends: libgtk-3-0t64 | libgtk-3-0
Description: Reproductor de música que comparte canciones con tu teléfono
 Busca la música de tu carpeta personal, muestra sus letras y la envía o recibe por la red local.
S
dpkg-deb --root-owner-group -Zxz -b "$r" "myownplayer_${version}_$deb.deb" >/dev/null
