#!/bin/bash
# Opens the finished .AppImage on Arch Linux (what the Steam Deck's SteamOS is made from) with a
# pretend screen the Deck's size: does it start, stay open, and really play video?
# Run inside archlinux with the .AppImage's folder at /work and this folder at /scripts.
set -euo pipefail
pacman -Syu --noconfirm --needed xorg-server-xvfb xorg-xauth openbox xdotool imagemagick ffmpeg python mesa libglvnd \
  fontconfig ttf-dejavu noto-fonts-emoji libx11 libxext libxi libxrender libxtst libxrandr alsa-lib kwin xorg-xwayland xorg-xprop xorg-xwininfo dbus pulseaudio procps-ng > /dev/null
out=/work/check; mkdir -p "$out"
export DISPLAY=:9 LIBGL_ALWAYS_SOFTWARE=1 HOME=/root APPIMAGE_EXTRACT_AND_RUN=1
Xvfb :9 -screen 0 1280x800x24 & sleep 2
openbox & sleep 1
pulseaudio --start --exit-idle-time=-1 || true
app=/work/Flicker-SteamDeck.AppImage
log=$HOME/.tuner/flicker.log
finish() { for p in "$out"/2[1-9]*.png; do [ -e "$p" ] || continue; echo "IMG $(basename $p) $(magick "$p" -quality 55 jpg:- | base64 -w0)"; done
  cp "$log" "$out/flicker.log" 2>/dev/null || true; cp "$HOME/.tuner/video-check.png" "$out/" 2>/dev/null || true; chmod -R a+rwX "$out"; }
trap finish EXIT

# A test channel like the real ones: H.264 and AAC in a transport stream, over the web.
cd /tmp
ffmpeg -v error -f lavfi -i testsrc2=s=1280x720:r=25:d=25 -f lavfi -i sine=f=440:d=25 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -f mpegts "test clip.ts"
python -m http.server 8123 > /dev/null 2>&1 & sleep 1


try() { # window manager, settings
  local x=
  if [ $1 = openbox ]; then Xvfb :$3 -screen 0 1280x800x24 >/dev/null 2>&1 & x=$!; sleep 2; export DISPLAY=:$3; fi
  if [ $1 = openbox ]; then openbox >/dev/null 2>&1 & else
    ls /tmp/.X11-unix > /tmp/before; export XDG_RUNTIME_DIR=/tmp/run$3; mkdir -p -m 700 $XDG_RUNTIME_DIR
    dbus-run-session kwin_wayland --virtual --width 1280 --height 800 --xwayland --no-lockscreen --socket wl$3 > /tmp/kwin.txt 2>&1 &
  fi
  local wm=$!; sleep 8
  if [ $1 = kwin ]; then local d; d=$(ls /tmp/.X11-unix | grep -vxFf /tmp/before | tail -1); echo "kwin display $d"; export DISPLAY=:${d#X}; ls $XDG_RUNTIME_DIR; fi
  mkdir -p $HOME/.tuner; echo "$2" > $HOME/.tuner/settings.json; rm -f "$log"
  "$app" > /tmp/o.txt 2>&1 & local p=$!
  echo "=== $1 $2"
  for t in 3 3 6 6; do sleep $t; for w in $(xdotool search --onlyvisible --name '^Flicker$' || true); do echo "$t $w $(xdotool getwindowgeometry --shell $w | tr '\n' ' ') $(xprop -id $w _NET_WM_STATE WM_NORMAL_HINTS _NET_FRAME_EXTENTS | tr '\n' ' ')"; done; done
  import -window root "$out/$3-$1.png" || true
  kill $p; sleep 2; kill $wm $x || true; sleep 1; tail -5 /tmp/kwin.txt 2>/dev/null || true
}
try openbox '{}' 21
try openbox '{"window":{"x":-1,"y":-1,"w":1000,"h":600,"max":false}}' 22
try openbox '{"window":{"x":-1,"y":-1,"w":1000,"h":600,"max":true}}' 23
try kwin '{}' 24
try kwin '{"window":{"x":-1,"y":-1,"w":1000,"h":600,"max":false}}' 25
exit 0
