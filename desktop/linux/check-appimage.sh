#!/bin/bash
# Opens the finished .AppImage on Arch Linux (what the Steam Deck's SteamOS is made from) with a
# pretend screen the Deck's size: does it start, stay open, and really play video?
# Run inside archlinux with the .AppImage's folder at /work and this folder at /scripts.
set -euo pipefail
pacman -Syu --noconfirm --needed xorg-server-xvfb xorg-xauth openbox xdotool imagemagick ffmpeg python mesa libglvnd \
  fontconfig ttf-dejavu noto-fonts-emoji libx11 libxext libxi libxrender libxtst libxrandr alsa-lib pulseaudio procps-ng > /dev/null
out=/work/check; mkdir -p "$out"
export DISPLAY=:9 LIBGL_ALWAYS_SOFTWARE=1 HOME=/root APPIMAGE_EXTRACT_AND_RUN=1
Xvfb :9 -screen 0 1280x800x24 & sleep 2
openbox & sleep 1
pulseaudio --start --exit-idle-time=-1 || true
app=/work/Flicker-SteamDeck.AppImage
log=$HOME/.tuner/flicker.log
finish() { cp "$log" "$out/flicker.log" 2>/dev/null || true; cp "$HOME/.tuner/video-check.png" "$out/" 2>/dev/null || true; chmod -R a+rwX "$out"; }
trap finish EXIT

# A test channel like the real ones: H.264 and AAC in a transport stream, over the web.
cd /tmp
ffmpeg -v error -f lavfi -i testsrc2=s=1280x720:r=25:d=25 -f lavfi -i sine=f=440:d=25 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -f mpegts "test clip.ts"
python -m http.server 8123 > /dev/null 2>&1 & sleep 1

echo "== Video from the web"; "$app" --check-video "http://127.0.0.1:8123/test%20clip.ts"
echo "== Video from a file"; "$app" --check-video "/tmp/test clip.ts"
grep -q "Using the VLC engine in" "$log" || { echo "It didn't use the VLC inside it"; exit 1; }

echo "== Flicker itself"
"$app" > "$out/output.txt" 2>&1 & pid=$!
shown=
for _ in $(seq 60); do
  kill -0 $pid 2>/dev/null || break
  if grep -q "Speed (typical)" "$log"; then shown=yes; break; fi
  sleep 1
done
sleep 20
import -window root "$out/flicker.png" || true
cat "$out/output.txt"; tail -40 "$log"
kill -0 $pid 2>/dev/null || { echo "Flicker closed by itself"; exit 1; }
[ -n "$shown" ] || { echo "Flicker didn't show its window within a minute"; exit 1; }
if grep -qE "  CRASH  |Crash:|Problem in the window|Exception in thread" "$log" "$out/output.txt"; then echo "Something went wrong while it was open"; exit 1; fi
echo "Flicker opened, kept running and played video ✓"
