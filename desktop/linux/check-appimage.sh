#!/bin/bash
# Opens the finished .AppImage on Arch Linux (what the Steam Deck's SteamOS is made from) with a
# pretend screen the Deck's size: does it start, stay open, and really play video?
# Run inside archlinux with the .AppImage's folder at /work and this folder at /scripts.
set -euo pipefail
pacman -Syu --noconfirm --needed xorg-server-xvfb xorg-xauth openbox xdotool imagemagick ffmpeg python mesa libglvnd \
  fontconfig ttf-dejavu noto-fonts-emoji libx11 libxext libxi libxrender libxtst libxrandr alsa-lib kwin xorg-xwayland xorg-xprop xorg-xwininfo dbus libcap pulseaudio procps-ng > /dev/null
out=/work/check; mkdir -p "$out"
export DISPLAY=:9 LIBGL_ALWAYS_SOFTWARE=1 HOME=/root APPIMAGE_EXTRACT_AND_RUN=1
# (Its RANDR part says the screen is 1280x1024 whatever size it really is, so it is left out.)
Xvfb :9 -screen 0 1280x800x24 -extension RANDR & sleep 2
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
kill $pid || true; sleep 3

echo "== The same on KDE's own window manager, which the Deck's Desktop Mode uses"
# (Containers don't allow the extra priority it asks for.)
setcap -r /usr/bin/kwin_wayland || true
export XDG_RUNTIME_DIR=/tmp/kde KWIN_COMPOSE=Q; mkdir -p -m 700 $XDG_RUNTIME_DIR
before="$(ls /tmp/.X11-unix)"
dbus-run-session kwin_wayland --virtual --width 1280 --height 800 --xwayland --no-lockscreen --socket kde > "$out/kwin.txt" 2>&1 &
d=
for _ in $(seq 20); do sleep 1; d="$(ls /tmp/.X11-unix | grep -vxF "$before" | tail -1 || true)"; [ -z "$d" ] || break; done
[ -n "$d" ] || { cat "$out/kwin.txt"; echo "KDE's window manager didn't start"; exit 1; }
export DISPLAY=":${d#X}"; echo "KDE's screen is $DISPLAY"; sleep 2
echo '{"sources":[{"type":"m3u","id":"t","name":"Test","url":"http://127.0.0.1:8123/test.m3u","epg":""}]}' > "$HOME/.tuner/settings.json"
"$app" > "$out/output.txt" 2>&1 & pid=$!
sleep 20
# Size, place and state of Flicker's windows. (xdotool's search can hang here, so xwininfo looks.)
windows() {
  timeout 10 xwininfo -root -tree | awk '/"Flicker": \(/{print $1}' | while read -r w; do
    timeout 5 xwininfo -id "$w" | awk '/Absolute.*X:/{x=$NF} /Absolute.*Y:/{y=$NF} /Width:/{w=$NF} /Height:/{h=$NF} /Map State:/{m=$NF} END{printf "%sx%s at %s,%s %s ", w, h, x, y, m}'
    timeout 5 xprop -id "$w" _NET_WM_STATE | cut -d= -f2
  done
}
echo "Open:"; windows | tee "$out/kde-open.txt"
[ -s "$out/kde-open.txt" ] || trouble "Flicker didn't open on KDE"
win="$(timeout 10 xwininfo -root -tree | awk '/"Flicker": \(/{print $1; exit}')"
timeout 10 xdotool key --window "$win" 1 || true; sleep 7; timeout 10 xdotool key --window "$win" F11 || true; sleep 6
timeout 10 xwininfo -root -tree | head -30
echo "Full screen:"; windows | tee "$out/kde-full.txt"
kill -0 $pid 2>/dev/null || trouble "Flicker closed by itself on KDE"
tail -8 "$log"
grep -q "^1280x800 at 0,0 .*FULLSCREEN" "$out/kde-full.txt" || trouble "It didn't fill the screen on KDE"
echo "Works on KDE too ✓"
