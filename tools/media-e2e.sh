#!/usr/bin/env bash
# Tests on an emulator the gallery that mixes images and videos, and the music player (#47).
#   tools/media-e2e.sh [apk]     (apks/new.apk by default; without the file, the app installed)
# It needs adb with one device, python3 and ffmpeg: the images, videos and songs are made here. The
# APK has to be a debug one. Screenshots and logs are left in out/, and it fails if any check does.
set -u
APK=${1:-apks/new.apk}
PKG=com.y.om
NS=me.zhanghai.android.files
MAIN=$PKG/$NS.filelist.FileListActivity
IMAGES=$PKG/$NS.viewer.image.ImageViewerActivity
PLAYER=$PKG/$NS.viewer.audio.AudioPlayerActivity
DIR=/storage/emulated/0/om47
OUT=out
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$OUT"
FAILED=0

pass() { echo "PASS  $*"; }
fail() { echo "FAIL  $*"; FAILED=1; }
note() { echo "      $*"; }
# check "what" command...
check() { local what=$1; shift; if "$@"; then pass "$what"; else fail "$what"; fi; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }

# The screen as XML. It changes every second while something plays, which can make a dump miss it.
dump() {
    local xml=
    for _ in 1 2 3 4; do
        xml=$(timeout 45 adb shell "rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml" 2>/dev/null)
        case "$xml" in *"<node"*) break ;; esac
        sleep 1
    done
    printf '%s' "$xml"
}
# node FIELD KEY VALUE: a field ("center", "bounds" or an attribute) of the first node on screen
# whose KEY (id, text, desc, has: a text that contains it) is VALUE.
node() {
    dump | python3 -c '
import html, re, sys
field, key, value = sys.argv[1:4]
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    a = {k: html.unescape(v) for k, v in re.findall(r"([\w-]+)=\"([^\"]*)\"", n)}
    if not {"id": a.get("resource-id", "").split("/")[-1] == value, "text": a.get("text") == value,
            "desc": a.get("content-desc") == value, "has": value in a.get("text", "")}[key]:
        continue
    l, t, r, b = map(int, re.findall(r"\d+", a["bounds"]))
    if r <= l or b <= t:
        continue
    print({"center": f"{(l + r) // 2} {(t + b) // 2}", "bounds": f"{l} {t} {r} {b}"}.get(field, a.get(field, "")))
    break' "$1" "$2" "$3"
}
text_of() { node text id "$1"; }
tap() {
    local at
    at=$(node center "$1" "$2")
    if [ -z "$at" ]; then note "nothing on screen with $1 $2"; return 1; fi
    adb shell input tap $at
}
# wait_log SECONDS TAG REGEX
wait_log() {
    local end=$((SECONDS + $1))
    while [ $SECONDS -lt $end ]; do
        adb logcat -d -s "$2" 2>/dev/null | grep -qE "$3" && return 0
        sleep 1
    done
    return 1
}
size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
W=${size%x*}; H=${size#*x}
# An emulator loses many of the swipes of 200 ms, with any version of the app, and none this slow.
rotate() { # rotate <0|1>: turns the phone; Android 14 may not follow the setting alone
    adb shell settings put system user_rotation "$1"
    adb shell "cmd window user-rotation lock $1 || cmd window set-user-rotation lock $1" >/dev/null 2>&1
}
swipe_next() { adb shell input swipe $((W * 85 / 100)) $((H / 2)) $((W * 15 / 100)) $((H / 2)) ${1:-600}; sleep 2; }
swipe_back() { adb shell input swipe $((W * 15 / 100)) $((H / 2)) $((W * 85 / 100)) $((H / 2)) ${1:-600}; sleep 2; }
# The page of the gallery, "2/6": of the subtitle of its bar, which a tap shows if it is hidden.
page() {
    local p
    p=$(dump | grep -oE 'text="[0-9]+/[0-9]+"' | head -1 | grep -oE '[0-9]+/[0-9]+')
    if [ -z "$p" ]; then
        # Not in the middle: there is the button of a video.
        adb shell input tap $((W / 2)) $((H * 30 / 100)); sleep 1
        p=$(dump | grep -oE 'text="[0-9]+/[0-9]+"' | head -1 | grep -oE '[0-9]+/[0-9]+')
    fi
    printf '%s' "$p"
}
on_page() { local p; p=$(page); [ "$p" = "$1" ] || { note "on page ${p:-?}, not $1"; return 1; }; }
crashes() { adb logcat -d -b crash 2>/dev/null | grep -A12 "Process: $PKG" || true; }
# The number of the state in the media session of the app: 3 playing, 2 paused.
music_state() {
    sh_ dumpsys media_session | python3 -c '
import re, sys
text = sys.stdin.read(); i = text.find("package=" + sys.argv[1])
m = re.search(r"PlaybackState \{state=\w*\(?(\d+)", text[i:]) if i >= 0 else None
print(m.group(1) if m else "")' "$PKG"
}
state_is() { local s; for _ in 1 2 3 4 5; do s=$(music_state); [ "$s" = "$1" ] && return 0; sleep 1; done; note "state ${s:-none}, not $1"; return 1; }
seconds() { python3 -c 'import sys
s = 0
for p in sys.argv[1].split(":"): s = s * 60 + int(p)
print(s)' "${1:-0}"; }
finish() {
    adb shell settings put system user_rotation 0
    adb shell am force-stop $PKG
    [ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
}

echo "== Files"
mkdir -p "$WORK/gallery" "$WORK/music"
ff() { ffmpeg -nostdin -loglevel error -y "$@" || fail "ffmpeg: $*"; }
colors=(red green blue orange purple cyan)
for i in 1 3 5 6; do
    ff -f lavfi -i "color=${colors[i - 1]}:s=1600x1000,drawgrid=w=200:h=200" -frames:v 1 "$WORK/gallery/0$i.jpg"
done
for i in 2 4; do
    ff -f lavfi -i "testsrc=s=640x360:r=24:d=40" -f lavfi -i "sine=f=$((i * 110)):d=40" \
        -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 24 -c:a aac -shortest "$WORK/gallery/0$i.mp4"
done
echo "not media" > "$WORK/gallery/notes.txt"
ff -f lavfi -i "mandelbrot=s=600x600" -frames:v 1 "$WORK/cover.jpg"
ff -f lavfi -i "sine=f=220:d=60" -i "$WORK/cover.jpg" -map 0 -map 1 -c:a libmp3lame -c:v copy \
    -disposition:v attached_pic -id3v2_version 3 -metadata title="First song" -metadata artist="Singer" \
    -metadata album="Album" "$WORK/music/1 one.mp3"
lrc() { python3 -c 'for i in range(12): print(f"[00:{i * 5:02}.00]" + __import__("sys").argv[1] + f" {i + 1}")' "$1"; }
{ echo "[ti:First song]"; echo "[offset:0]"; lrc "line"; } > "$WORK/music/1 one.lrc"
ff -f lavfi -i "sine=f=330:d=60" -metadata title="Second song" -metadata artist="Singer" \
    -metadata LYRICS="$(lrc inside)" "$WORK/music/2 two.flac"
ff -f lavfi -i "sine=f=440:d=60" "$WORK/music/10 ten.mp3"
lrc "你好世界" | iconv -f UTF-8 -t GBK > "$WORK/music/10 ten.lrc"
[ -f "$APK" ] && adb install -r -t -g "$APK" | tail -1
adb shell rm -rf $DIR
adb shell mkdir -p $DIR
adb push "$WORK/gallery" $DIR/ >/dev/null; adb push "$WORK/music" $DIR/ >/dev/null
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do
    adb shell pm grant $PKG android.permission.$p 2>/dev/null
done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
# Dialogs of the system that would cover the app: other apps not responding, "Viewing full screen".
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c; adb logcat -b crash -c

echo "== Gallery"
open_gallery() {
    adb shell am force-stop $PKG; adb logcat -c
    adb shell am start -W -n $IMAGES --es DEMO_IMAGE_DIR $DIR/gallery --es DEMO_IMAGE_NAME "$1" >/dev/null 2>&1
    sleep 4
}
open_gallery 01.jpg
shot 01_image
check "the gallery has the 4 images and the 2 videos, and not the text" on_page 1/6
swipe_next; shot 02_video_page
check "swiping goes from the image to the video after it" on_page 2/6
check "a video page has a play button" test -n "$(node center id playButton)"
tap id playButton
check "the video plays in its page" wait_log 10 OMGallery "Video 02.mp4 at=0 playing=true"
sleep 6; shot 03_video_playing
swipe_next
check "leaving the page releases its player" wait_log 5 OMGallery "Video released 02.mp4"
check "the next page is the image after the video" on_page 3/6
shot 04_image_after_video
swipe_back
check "and swiping back returns to the video" on_page 2/6
adb logcat -c
tap id playButton
sleep 2
at=$(adb logcat -d -s OMGallery | grep -oE "Video 02.mp4 at=[0-9]+" | tail -1 | grep -oE "[0-9]+$")
note "it goes on at ${at:-?} ms"
check "the video goes on where it was" test "${at:-0}" -gt 2000
rotate 1; sleep 5; shot 05_video_landscape
check "the screen turned" sh -c "adb shell dumpsys input | grep -qE '(SurfaceOrientation|orientation[=:]) ?(1|Rotation90)'"
at2=$(adb logcat -d -s OMGallery | grep -oE "Video 02.mp4 at=[0-9]+" | tail -1 | grep -oE "[0-9]+$")
note "after turning the phone it goes on at ${at2:-?} ms"
check "turning the phone keeps the video and its position" test "${at2:-0}" -gt "${at:-0}"
rotate 0; sleep 4
players=$(adb logcat -d -s OMGallery | awk '/Video [^ ]+ at=/{n++} /Video released/{n--} {if (n > m) m = n} END {print m + 0}')
check "there is never more than one player ($players)" test "$players" -le 1

# Its button is with the controls of a video that was started. Paused, or the screen changes too
# much to be read.
open_gallery 02.mp4
tap id playButton; sleep 2; adb shell input tap $((W / 2)) $((H / 2)); sleep 2
tap id openPlayer; sleep 4; shot 06_full_player
check "the button opens the video player" \
    sh -c "adb shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -q VideoPlayerActivity"
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell dumpsys activity activities | grep -E ResumedActivity | grep -q VideoPlayerActivity && adb shell input keyevent KEYCODE_BACK
sleep 3; shot 07_back_from_player
check "and Back returns to the same page" on_page 2/6

open_gallery 03.jpg
adb shell "input tap $((W / 2)) $((H / 2)); input tap $((W / 2)) $((H / 2))"; sleep 2; shot 08_zoomed
# A zoomed image moves under the finger; one swipe from its middle does not reach the next page.
adb shell input swipe $((W * 60 / 100)) $((H / 2)) $((W * 45 / 100)) $((H / 2)) 400; sleep 2
check "moving a zoomed image stays on its page" on_page 3/6
for _ in 1 2 3; do swipe_next 120; swipe_next 120; swipe_next 120; swipe_back 120; swipe_back 120; swipe_back 120; done
check "swiping quickly back and forth does not crash" test -z "$(crashes)"

adb shell am force-stop $PKG
adb shell am start -W -n $IMAGES --es $PKG.extra.PATH_URI "file://$DIR/gallery/05.jpg" >/dev/null 2>&1
sleep 4; shot 09_single_image
check "a single image without its folder still opens" \
    sh -c "adb shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -q ImageViewerActivity"
# From the list, with its own order.
adb shell am force-stop $PKG; adb logcat -c
adb shell am start -W -n $MAIN -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "file://$DIR/gallery" >/dev/null 2>&1
sleep 6; shot 10_list
if tap text 03.jpg; then sleep 4; shot 11_from_list; check "from the file list the gallery has the videos too" on_page 3/6
else fail "03.jpg is not in the file list"; fi
check "no crash in the gallery" test -z "$(crashes)"

echo "== Music"
open_song() {
    adb shell am force-stop $PKG; adb logcat -c
    # The remote shell splits its arguments again.
    adb shell "am start -W -n $PLAYER --es $PKG.extra.PATH_URI 'file://$DIR/music/$1'" >/dev/null 2>&1
    sleep 5
}
pause() { adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 2; }
play() { adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 2; }
has() { case "$1" in *"$2"*) return 0 ;; esac; note "\"$1\" does not have \"$2\""; return 1; }
adb shell cmd uimode night no >/dev/null 2>&1
open_song "1%20one.mp3"
shot 20_player_light
check "the song plays" state_is 3
pause
check "a headset's pause button pauses it" state_is 2
check "the title is the one of the tags" has "$(text_of tvAudioTitle)" "First song"
check "with the artist and the album" has "$(text_of tvAudioArtist)" "Singer — Album"
check "the songs of the folder are the queue" has "$(text_of tvAudioSubtitle)" "1 of 3"
check "the .lrc next to the song is found" wait_log 5 OMMusic "Lyrics lines=12 synced=true"
tap id btnAudioLyrics; sleep 2; shot 21_lyrics
if tap text "line 4"; then
    sleep 2
    check "a tap on a line of the lyrics goes to it" test "$(seconds "$(text_of tvAudioElapsed)")" -ge 15
    check "and it is the line that stands out" test "$(node selected text "line 4")" = true
else fail "the lyrics are not on screen"; fi
bar=$(node bounds id seekBarAudio); set -- $bar
if [ $# = 4 ]; then
    adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 2
    s=$(seconds "$(text_of tvAudioElapsed)"); note "half of the bar is second $s"
    check "the bar seeks" test "$s" -ge 26 -a "$s" -le 34
else fail "no progress bar"; fi
tap id btnAudioLyrics; sleep 1
tap id btnAudioNext; sleep 3
check "Next goes to the next song in natural order" has "$(text_of tvAudioTitle)" "Second song"
check "the lyrics inside a FLAC are found" wait_log 5 OMMusic "Lyrics lines=12 synced=true"
adb logcat -c
tap id btnAudioNext; sleep 3
check "a song without tags shows its name" has "$(text_of tvAudioTitle)" "10 ten.mp3"
check "a GBK .lrc is found" wait_log 5 OMMusic "Lyrics lines=12 synced=true"
tap id btnAudioLyrics; sleep 1
check "and read in its encoding" test -n "$(node center text '你好世界 1')"
shot 22_lyrics_gbk
adb shell settings put system user_rotation 1; sleep 4; shot 23_landscape
check "turning the phone keeps the song" has "$(text_of tvAudioTitle)" "10 ten.mp3"
rotate 0; sleep 4

tap id btnAudioQueue; sleep 2; shot 24_queue
check "the queue lists the songs" test -n "$(node center text '10 ten.mp3')" -a -n "$(node center id btnQueueDrag)"
if tap text "1 one.mp3"; then
    sleep 3; pause
    check "a tap in the queue goes to that song" has "$(node text has 'Queue (')" "(1/3)"
else fail "1 one.mp3 is not in the queue"; fi
# Its first song down to the second place.
from=$(node center id btnQueueDrag); second=$(node center text "2 two.flac")
if [ -n "$from" ] && [ -n "$second" ]; then
    adb shell input draganddrop $from ${from% *} $((${second#* } + 30)) 1500; sleep 2; shot 25_queue_moved
    check "a song can be dragged to another place" has "$(node text has 'Queue (')" "(2/3)"
fi
tap id btnQueueRemove; sleep 2
check "and be taken out" has "$(node text has 'Queue (')" "/2)"
adb shell input keyevent KEYCODE_BACK; sleep 1

tap id btnAudioShuffle; sleep 1; tap id btnAudioLoop; sleep 1; shot 26_modes
check "shuffle turns on" test "$(node selected id btnAudioShuffle)" = true
check "repeat turns on" test "$(node selected id btnAudioLoop)" = true
tap id btnAudioSpeed; sleep 1
tap text "1.5×" || tap text "1.5x"; sleep 1
check "the speed changes" has "$(text_of btnAudioSpeed)" "1.5"
tap id btnAudioSleep; sleep 1; shot 27_sleep
tap text "15 min"; sleep 1
check "the sleep timer is on" has "$(text_of tvAudioSleep)" "15"
tap id btnAudioSleep; sleep 1; tap text "At the end of the song"; sleep 1
play
adb logcat -c
bar=$(node bounds id seekBarAudio); set -- $bar
[ $# = 4 ] && adb shell input tap $(($3 - ($3 - $1) * 9 / 100)) $((($2 + $4) / 2))
check "with the timer the music stops at the end of the song" wait_log 30 OMMusic "Sleep timer: paused at the end"
check "and it is paused" state_is 2

echo "== Music while looking at the files"
play
adb shell cmd uimode night yes >/dev/null 2>&1; sleep 4; shot 28_player_dark
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 5; shot 29_bar
check "the music goes on" state_is 3
check "its notification is there" sh -c "adb shell dumpsys notification --noredact | grep -A40 'pkg=$PKG' | grep -qE 'MediaStyle|mediaSession'"
check "the file list has the bar with the song" test -n "$(node center id tvMusicBarTitle)"
tap id btnMusicBarPlayPause; sleep 1
check "its button pauses" state_is 2
tap id btnMusicBarPlayPause; sleep 1
check "and plays" state_is 3
tap id tvMusicBarTitle; sleep 3; shot 30_player_from_bar
pause  # The screen changes all the time while it plays, and then it cannot be read.
check "a tap on it opens the player" test -n "$(node center id btnAudioPlayPause)"
tap id btnAudioMinimize; sleep 3
check "the arrow goes back to the files" test -n "$(node center id tvMusicBarTitle)"
play; check "it plays again" state_is 3
tap id btnMusicBarClose; sleep 3; shot 31_bar_closed
check "its X stops the music" test "$(music_state)" != 3
check "and the bar goes away" test -z "$(node center id tvMusicBarTitle)"
adb shell cmd uimode night no >/dev/null 2>&1
check "no crash in the player" test -z "$(crashes)"
adb logcat -d > "$OUT/logcat.txt"
crashes > "$OUT/crashes.txt"
finish
