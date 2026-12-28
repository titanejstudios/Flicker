#!/bin/bash
# Makes Flicker for the Steam Deck (and other 64-bit Linux PCs): one file, Flicker-SteamDeck.AppImage,
# with Java and VLC inside. Run after "gradle -p desktop createDistributable"; needs Docker.
set -euo pipefail
cd "$(dirname "$0")/.."
work="$PWD/build/appimage"
rm -rf "$work"; mkdir -p "$work/tools"
app="$(dirname "$(dirname "$(find build/compose/binaries -path '*/bin/Flicker' -type f | head -1)")")"
[ -x "$app/bin/Flicker" ] || { echo "Build the app first: gradle -p desktop createDistributable"; exit 1; }

docker run --rm -v "$PWD/linux:/scripts:ro" -v "$work:/work" ubuntu:22.04 \
  bash -c "bash /scripts/gather-vlc.sh /work/vlc && chown -R $(id -u):$(id -g) /work/vlc"

mkdir -p "$work/AppDir"
cp -a "$app" "$work/AppDir/usr"
mkdir -p "$work/AppDir/usr/lib/app/resources"
# -a keeps the files' dates, which VLC checks against its plugin index.
cp -a "$work/vlc" "$work/AppDir/usr/lib/app/resources/vlc"
install -m 755 linux/AppRun "$work/AppDir/AppRun"
cp linux/flicker.desktop "$work/AppDir/"
cp src/main/resources/flicker.png "$work/AppDir/flicker.png"
ln -s flicker.png "$work/AppDir/.DirIcon"

fetch() { curl -fsSL --retry 5 --retry-all-errors -o "$1" "$2"; }
fetch "$work/tools/appimagetool" https://github.com/AppImage/appimagetool/releases/download/1.9.0/appimagetool-x86_64.AppImage
fetch "$work/tools/runtime" https://github.com/AppImage/type2-runtime/releases/download/continuous/runtime-x86_64
chmod +x "$work/tools/appimagetool"
ARCH=x86_64 "$work/tools/appimagetool" --appimage-extract-and-run --no-appstream \
  --runtime-file "$work/tools/runtime" "$work/AppDir" "$work/Flicker-SteamDeck.AppImage"
ls -lh "$work/Flicker-SteamDeck.AppImage"
