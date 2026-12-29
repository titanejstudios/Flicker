#!/bin/bash
# Collects VLC's engine, its plugins and the libraries they need into $1, so the Steam Deck needs
# nothing else installing. Run inside Ubuntu 22.04 (see make-appimage.sh): things made on an older
# Linux run on newer ones, not the other way round.
set -euo pipefail
out="$1"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq --no-install-recommends vlc-bin vlc-plugin-base vlc-plugin-video-output patchelf file > /dev/null
lib=/usr/lib/x86_64-linux-gnu
rm -rf "$out"; mkdir -p "$out/fallback"
cp -L $lib/libvlc.so.5 $lib/libvlccore.so.9 "$out/"
cp -rL $lib/vlc/plugins "$out/plugins"
# Not needed for playing streams (the same ones the Windows version leaves out).
( cd "$out/plugins" && rm -rf gui visualization lua services_discovery video_splitter plugins.dat )

# Left to the computer itself: the system's own basics, and anything tied to its graphics card or
# sound. (The usual list for AppImages.) The "fallback" ones are used only where they're missing.
skip='^(ld-linux.*|lib(c|m|dl|rt|pthread|resolv|util|nsl|anl|mvec|stdc\+\+|gcc_s)\.so.*|lib(GL|EGL|GLX|GLdispatch|OpenGL|GLESv2|glapi|drm|gbm)\.so.*|libdrm_.*|lib(X11|X11-xcb|xcb|asound|fontconfig|freetype|harfbuzz|expat|z|uuid|com_err|fribidi)\.so.*|libwayland-.*)$'
fallback='^(libva.*|libvdpau)\.so.*$'
find "$out" -name '*.so*' -type f -exec ldd {} + | awk '/=> \//{print $3}' | sort -u | while read -r f; do
  n="$(basename "$f")"
  [ -e "$out/$n" ] && continue
  [[ "$n" =~ $skip ]] && continue
  if [[ "$n" =~ $fallback ]]; then cp -L "$f" "$out/fallback/$n"; else cp -L "$f" "$out/$n"; fi
done

# Each one looks for the others next to itself, not in the computer's own folders.
find "$out" -maxdepth 1 -name '*.so*' -type f -exec patchelf --set-rpath '$ORIGIN' {} \;
find "$out/plugins" -name '*.so' -type f | while read -r f; do
  patchelf --set-rpath "\$ORIGIN/$(realpath --relative-to="$(dirname "$f")" "$out")" "$f"
done
chmod -R u+rwX,go+rX "$out"

# VLC's plugin index, made now, so the first start doesn't have to look through them all.
$lib/vlc/vlc-cache-gen "$out/plugins"
test -s "$out/plugins/plugins.dat"

# VLC's licence goes with it.
mkdir -p "$out/licences"
cp /usr/share/doc/libvlc5/copyright "$out/licences/vlc.txt"
missing="$(find "$out" -name '*.so*' -type f -exec ldd {} + | grep 'not found' | sort -u || true)"
[ -z "$missing" ] || { echo "Missing libraries:"; echo "$missing"; exit 1; }
du -sh "$out"; ls "$out" | wc -l
