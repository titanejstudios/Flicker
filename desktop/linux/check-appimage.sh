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
finish() { for p in "$out"/[1-9]*.png; do [ -e "$p" ] || continue; echo "IMG $(basename $p) $(magick "$p" -quality 55 jpg:- | base64 -w0)"; done
  cp "$log" "$out/flicker.log" 2>/dev/null || true; cp "$HOME/.tuner/video-check.png" "$out/" 2>/dev/null || true; chmod -R a+rwX "$out"; }
trap finish EXIT

# A test channel like the real ones: H.264 and AAC in a transport stream, over the web.
cd /tmp
ffmpeg -v error -f lavfi -i testsrc2=s=1280x720:r=25:d=25 -f lavfi -i sine=f=440:d=25 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -f mpegts "test clip.ts"
python -m http.server 8123 > /dev/null 2>&1 & sleep 1

echo "== Video from the web"; "$app" --check-video "http://127.0.0.1:8123/test%20clip.ts"
echo "== Video from a file"; "$app" --check-video "/tmp/test clip.ts"
echo "== Again and again, in case it only goes wrong sometimes"
bad=0
for i in $(seq 25); do
  "$app" --check-video "/tmp/test clip.ts" > "$out/again.txt" 2>&1 || { bad=$((bad + 1)); echo "Run $i went wrong:"; tail -15 "$out/again.txt"; }
done
echo "$bad of 25 went wrong"; [ "$bad" = 0 ] || exit 1
grep -q "Using the VLC engine in" "$log" || { echo "It didn't use the VLC inside it"; exit 1; }

echo "== Flicker itself, with a playlist of two test channels"
printf '#EXTM3U\n#EXTINF:-1 group-title="Test",Test One\nhttp://127.0.0.1:8123/test%%20clip.ts\n#EXTINF:-1 group-title="Test",Test Two\nhttp://127.0.0.1:8123/test%%20clip.ts?2\n' > test.m3u
echo '{"sources":[{"type":"m3u","id":"t","name":"Test","url":"http://127.0.0.1:8123/test.m3u","epg":""}]}' > "$HOME/.tuner/settings.json"
"$app" > "$out/output.txt" 2>&1 & pid=$!
trouble() { cat "$out/output.txt"; tail -60 "$log"; echo "$1"; exit 1; }
picture() { import -window root "$out/$1.png"; }
# How many different colours are in the middle of the screen (a test picture has lots, a black one hardly any).
colours() { magick "$out/$1.png" -gravity center -crop 300x200+0+0 +repage -resize 60x40! -format %k info:; }
shown=
for _ in $(seq 60); do
  kill -0 $pid 2>/dev/null || break
  if grep -q "Speed (typical)" "$log"; then shown=yes; break; fi
  sleep 1
done
[ -n "$shown" ] || trouble "Flicker didn't show its window within a minute"
sleep 12; picture 1-home
win="$(xdotool search --onlyvisible --name '^Flicker$' | tail -1)"
xdotool windowactivate --sync "$win" || true
eval "$(xdotool getwindowgeometry --shell "$win")"; echo "Window: ${WIDTH}x$HEIGHT at $X,$Y"
[ "$WIDTH" -le 1280 ] && [ "$HEIGHT" -le 800 ] || trouble "The window doesn't fit the Deck's screen"
xdotool mousemove 700 780 key 1; sleep 7; picture 2-live
xdotool key F11; sleep 7; picture 3-full-screen
xdotool mousemove 640 400; sleep 0.3; xdotool mousemove 660 420; sleep 2; picture 4-controls
sleep 4; xdotool key Escape; sleep 6; picture 5-back
xdotool mousemove 80 675 click 1; sleep 3; picture 6-lower-page
kill -0 $pid 2>/dev/null || trouble "Flicker closed by itself"
if grep -qE "  CRASH  |Crash:|Problem in the window|Exception in thread" "$log" "$out/output.txt"; then trouble "Something went wrong while it was open"; fi
tail -30 "$log"
n="$(colours 3-full-screen)"; echo "Colours in the full-screen picture: $n"
[ "$n" -gt 5 ] || trouble "Full screen didn't show the channel"
echo "Flicker opened, played a channel full screen and kept running ✓"
