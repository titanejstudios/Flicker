#!/bin/bash
# Opens the finished .AppImage on Arch Linux (what the Steam Deck's SteamOS is made from) with a
# pretend screen the Deck's size: does it start, stay open, and really play video?
# Run inside archlinux with the .AppImage's folder at /work and this folder at /scripts.
set -euo pipefail
pacman -Syu --noconfirm --needed xorg-server-xvfb xorg-xauth openbox xdotool imagemagick ffmpeg python mesa libglvnd \
  fontconfig ttf-dejavu noto-fonts-emoji libx11 libxext libxi libxrender libxtst libxrandr alsa-lib pulseaudio procps-ng nss nspr at-spi2-core cups libxkbcommon libxcomposite libxdamage libxfixes pango cairo dbus gtk3 > /dev/null
out=/work/check; mkdir -p "$out"
export DISPLAY=:9 LIBGL_ALWAYS_SOFTWARE=1 HOME=/root APPIMAGE_EXTRACT_AND_RUN=1
# (Its RANDR part says the screen is 1280x1024 whatever size it really is, so it is left out.)
Xvfb :9 -screen 0 1280x800x24 -extension RANDR & sleep 2
openbox & sleep 1
pulseaudio --start --exit-idle-time=-1 || true
app=/work/Flicker-SteamDeck.AppImage
log=$HOME/.tuner/flicker.log
finish() { for p in "$out"/youtube*.png "$out"/[1-9]*.png; do [ -e "$p" ] || continue; echo "IMG $(basename $p) $(magick "$p" -quality 55 jpg:- | base64 -w0)"; done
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
for i in $(seq 1); do
  "$app" --check-video "/tmp/test clip.ts" > "$out/again.txt" 2>&1 || { bad=$((bad + 1)); echo "Run $i went wrong:"; tail -15 "$out/again.txt"; }
done
echo "$bad of 5 went wrong"; [ "$bad" = 0 ] || exit 1
grep -q "Using the VLC engine in" "$log" || { echo "It didn't use the VLC inside it"; exit 1; }

echo "== The built-in browser (for YouTube): a video like YouTube's own"
ffmpeg -v error -stream_loop 3 -i "test clip.ts" -t 60 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -b:v 1M -c:a libopus clip.webm
"$app" --check-browser /tmp/clip.webm > "$out/browser.txt" 2>&1 & bpid=$!
sleep 14; import -window root "$out/8-browser.png" || true
for _ in $(seq 200); do grep -q "Browser check" "$out/browser.txt" && break; kill -0 $bpid 2>/dev/null || break; sleep 1; done
for _ in $(seq 20); do kill -0 $bpid 2>/dev/null || break; sleep 1; done
if kill -0 $bpid 2>/dev/null; then
  echo "It didn't close by itself. What it was doing:"
  pkill -QUIT -f app-path || pkill -QUIT Flicker || true; sleep 3; tail -c 14000 "$out/browser.txt"; ps axf | cut -c1-160 | tail -30
  tail -30 "$log"; import -window root "$out/browser.png" || true
  pkill -9 Flicker || true; pkill -9 jcef || true; echo "The built-in browser got stuck"; exit 1
fi
wait $bpid || { tail -60 "$out/browser.txt"; grep -v dbus "$HOME/.tuner/browser.log" | tail -60; ls -la "$HOME/.tuner/browser" "$HOME/.tuner"; ldd "$HOME/.tuner/browser/libcef.so" | grep "not found"; tail -3 "$log"; echo "The built-in browser didn't play"; exit 1; }
tail -5 "$out/browser.txt"
# YouTube itself often turns away GitHub's machines, so this one's only for information.
timeout 90 "$app" --check-browser "jNQXAC9IVRw" > "$out/youtube.txt" 2>&1 & sleep 25; import -window root "$out/youtube.png" || true; wait $! || true
grep "Browser check" "$out/youtube.txt" || tail -5 "$out/youtube.txt"

echo "== Flicker itself, with a playlist of two test channels"
printf '#EXTM3U\n#EXTINF:-1 group-title="Test",Test One\nhttp://127.0.0.1:8123/test%%20clip.ts\n#EXTINF:-1 group-title="Test",Test Two\nhttp://127.0.0.1:8123/test%%20clip.ts?2\n' > test.m3u
echo '{"sources":[{"type":"m3u","id":"t","name":"Test","url":"http://127.0.0.1:8123/test.m3u","epg":""}]}' > "$HOME/.tuner/settings.json"
"$app" > "$out/output.txt" 2>&1 & pid=$!
trouble() { cat "$out/output.txt"; tail -90 "$log"; echo "$1"; exit 1; }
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

echo "== YouTube's page in Flicker, with that same video"
pkill Flicker || true; sleep 4
# A second screen, as Java only does real full screen where the RANDR part is there (always 1280x1024 here).
Xvfb :10 -screen 0 1280x1024x24 & sleep 2
export DISPLAY=:10; openbox & sleep 1
FLICKER_CHECK_CLIP=/tmp/clip.webm "$app" --youtube check > "$out/output.txt" 2>&1 & pid=$!
sleep 22; picture youtube-1-page
# Full screen: black above the video at the very top of the screen, not a title bar.
full() { local c; c="$(magick "$out/$1.png" -crop 4x4+600+4 +repage -resize 1x1! -depth 8 -format '%[hex:u.p{0,0}]' info:)"; echo "$1: the top is $c"; [ "${c:0:6}" = 000000 ] || trouble "$1 isn't full screen"; }
xdotool windowactivate --sync "$(xdotool search --onlyvisible --name '^Flicker$' | tail -1)" || true
echo "$(date +%T) test key" >> "$log"; xdotool key F11; sleep 4; picture youtube-2-key; full youtube-2-key
echo "$(date +%T) test key" >> "$log"; xdotool key Escape; sleep 4; picture youtube-3-back
xdotool mousemove 286 990 click 1; sleep 4; picture youtube-4-button; full youtube-4-button
xdotool mousemove 640 500 click 1; sleep 1; echo "$(date +%T) test key" >> "$log"; xdotool key F11; sleep 4; picture youtube-5-from-video
[ "$(magick "$out/youtube-5-from-video.png" -crop 4x4+600+4 +repage -resize 1x1! -depth 8 -format '%[hex:u.p{0,0}]' info: | cut -c1-6)" != 000000 ] || trouble "F11 on the video didn't leave full screen"
xdotool mousemove 500 500 click 1; sleep 1; echo "$(date +%T) test key" >> "$log"; xdotool key F11; sleep 4; picture youtube-6-full-from-video; full youtube-6-full-from-video
xdotool mousemove 640 500 click 1; sleep 1; echo "$(date +%T) test key" >> "$log"; xdotool key Escape; sleep 4; picture youtube-7-esc-from-video
[ "$(magick "$out/youtube-7-esc-from-video.png" -crop 4x4+600+4 +repage -resize 1x1! -depth 8 -format '%[hex:u.p{0,0}]' info: | cut -c1-6)" != 000000 ] || trouble "Esc on the video didn't leave full screen"
kill -0 $pid 2>/dev/null || trouble "Flicker closed by itself on YouTube's page"
if grep -qE "  CRASH  |Crash:|Problem in the window|Exception in thread" "$log" "$out/output.txt"; then trouble "Something went wrong on YouTube's page"; fi
for p in "$out"/youtube-*.png; do p="$(basename "$p" .png)"; n="$(colours $p)"; echo "$p: $n colours"; [ "$n" -gt 5 ] || trouble "The video isn't there in $p"; done
echo "YouTube's page works ✓"
