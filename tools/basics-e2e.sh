#!/usr/bin/env bash
# The five points of issue #46 on an emulator, with a debug APK: whole tree in the exported list,
# items and size of folders, side menu with a swipe, disk analysis and browser access with its chat.
#   bash tools/basics-e2e.sh [app.apk]      screenshots and page answers in out/
set -u
PKG=com.y.om; MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
APK=${1:-}; D=/storage/emulated/0/om46; PORT=18088; FAILED=0; mkdir -p out
pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }
shot() { adb exec-out screencap -p > "out/$1.png" 2>/dev/null; }
dump() { timeout 45 adb shell "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml" > out/ui.xml 2>/dev/null; }
# at <text>: the center of the first view whose text or description contains it (or is it, with "="),
# in the last dump.
at() { python3 - "$1" <<'P'
import html, re, sys
for n in re.findall(r"<node [^>]*>", open("out/ui.xml", errors="replace").read()):
    values = [html.unescape(v) for v in re.findall(r' (?:text|content-desc)="([^"]*)"', n)]
    wanted = sys.argv[1].lower()
    if any(v.lower() == wanted[1:] if wanted[0] == "=" else wanted in v.lower() for v in values):
        a, b, c, d = map(int, re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', n).groups())
        print((a + c) // 2, (b + d) // 2); break
P
}
has() { [ -n "$(at "$1")" ]; }
tap() { dump; local p; p=$(at "$1"); [ -n "$p" ] || { echo "      nothing says \"$1\""; return 1; }; adb shell input tap $p; }
# wait_for <text> <seconds>
wait_for() { local end=$((SECONDS + $2)); while [ $SECONDS -lt $end ]; do dump; has "$1" && return 0; sleep 1; done; return 1; }
# scroll_to <text>: down the screen until it is there.
scroll_to() { for _ in 1 2 3 4 5 6 7 8; do dump; has "$1" && return 0; adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H * 2 / 5)) 400; sleep 1; done; return 1; }
# option <name>: closing the app at once would lose what it is still saving.
option() { demo "$1"; sleep 3; }
demo() { adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG "$@" >/dev/null 2>&1; }
open_folder() { adb shell am force-stop $PKG; adb shell am start -W -n $MAIN -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "file://$1" >/dev/null 2>&1; sleep 6; }
drawer_open() { dump; grep -q "drawerItemDiskAnalysis\|drawerScrollView" out/ui.xml; }

[ -z "$APK" ] || adb install -r -t "$APK" | tail -1
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done
[ "$SDK" -lt 30 ] || adb shell appops set --uid $PKG MANAGE_EXTERNAL_STORAGE allow
read -r W H < <(adb shell wm size | tail -1 | grep -o '[0-9]*x[0-9]*' | tr 'x' ' ')
adb shell settings put global hide_error_dialogs 1
adb logcat -c 2>/dev/null
adb shell "rm -rf $D /storage/emulated/0/Download/OpenManager; mkdir -p $D/big/deep/deeper $D/pictures $D/empty
dd if=/dev/zero of=$D/big/movie.mp4 bs=1024 count=6144 2>/dev/null; dd if=/dev/zero of=$D/big/deep/deeper/song.mp3 bs=1024 count=2048 2>/dev/null
dd if=/dev/zero of=$D/pictures/photo.jpg bs=1024 count=1024 2>/dev/null; echo hello > $D/note.txt"

echo "== 1. Export of the whole tree"
open_folder $D; demo export_list; sleep 2
if tap "Include everything inside"; then
    sleep 1; shot export; tap "Save to file_list.txt"; sleep 5
    adb shell cat $D/file_list.txt > out/file_list.txt 2>/dev/null
    grep -q "song.mp3" out/file_list.txt && grep -q "photo.jpg" out/file_list.txt && pass "files of every level are in the list" || fail "the inner files are missing (out/file_list.txt)"
    adb shell rm -f $D/file_list.txt
else shot export; fail "there is no option for all levels"; fi

echo "== 2. Items and size of folders"
option folder_stats_off; open_folder $D; dump; shot stats-off
has "2 items" && fail "they show while the option is off" || pass "nothing shows while the option is off"
option folder_stats_on; open_folder $D
if wait_for "2 items" 20; then pass "the items of a folder show"; else fail "the items do not show"; fi
wait_for "8.00 MB" 15 && pass "its size counts what is inside its folders" || fail "the size does not show"
shot stats-on; option folder_stats_off

echo "== 3. Side menu with a swipe"
swipe_right() { adb shell input swipe $((W / 5)) $((H * 3 / 5)) $((W / 5 + W / 4)) $((H * 3 / 5)) 180; sleep 2; }
option drawer_swipe_off; open_folder $D; swipe_right
drawer_open && fail "it opens while the option is off" || pass "it stays closed while the option is off"
option drawer_swipe_on; open_folder $D; swipe_right; shot drawer
drawer_open && pass "a swipe to the right opens it" || fail "the swipe does not open it"
adb shell input keyevent BACK; sleep 1; adb shell input swipe $((W / 4)) $((H * 3 / 4)) $((W / 4)) $((H / 3)) 300; sleep 2
drawer_open && fail "scrolling opens it" || pass "scrolling does not open it"
option drawer_swipe_off

echo "== 4. Disk analysis"
adb shell am force-stop $PKG; demo disk_analysis --es DEMO_FILE $D
if wait_for "Analyzed" 30; then
    shot analysis; pass "the analysis ends"
    has "9.00 MB" && pass "the total is right" || fail "the total is not 9 MB"
    has "Video" && has "Audio" && has "Images" && pass "the categories show" || fail "categories are missing"
    scroll_to "pictures" && pass "the folders show" || fail "the folders do not show"
    tap "=big" && sleep 2 && scroll_to "deep" && pass "a folder opens" || fail "a folder does not open"; shot analysis-folder
    scroll_to "movie.mp4" && pass "the largest files show" || fail "the largest files do not show"
    tap "movie.mp4"; sleep 1; dump; shot analysis-file
    has "Open location" && pass "a file has its options" || fail "a file has no options"
    tap "=Delete"; sleep 2; dump; shot analysis-delete
    adb shell ls $D/big/movie.mp4 >/dev/null 2>&1 && pass "it asks before deleting" || fail "it was deleted without asking"
    adb shell input keyevent BACK
else shot analysis; fail "the analysis does not end"; fi

echo "== 5. Browser access"
adb shell am force-stop $PKG; demo web_access
if wait_for "http://" 25; then
    shot web
    CODE=$(python3 -c '
import re
print(next(iter(re.findall(r" text=\"([A-HJ-NP-Z2-9]{8})\"", open("out/ui.xml", errors="replace").read())), ""))')
    REMOTE=$(grep -o 'http://[0-9.]*:[0-9]*' out/ui.xml | head -1 | grep -o '[0-9]*$')
    adb forward tcp:$PORT tcp:"$REMOTE" >/dev/null; URL=http://127.0.0.1:$PORT
    # web <method> <path?query> [curl options]
    web() { local m=$1 p=$2; shift 2; curl -s -m 20 -X "$m" -H "X-OM-Key: $CODE" "$@" "$URL$p"; }
    status() { local m=$1 p=$2; shift 2; curl -s -m 20 -o /dev/null -w '%{http_code}' -X "$m" "$@" "$URL$p"; }
    NETS=$(adb shell ip -4 -o addr 2>/dev/null | grep -c "wlan\|eth\|ap[0-9]")
    LINKS=$(grep -o 'http://[0-9.]*' out/ui.xml | sort -u | wc -l); echo "      $NETS networks, $LINKS links"
    [ "$LINKS" -ge 1 ] && { [ "$NETS" -lt 2 ] || [ "$LINKS" -ge 2 ]; } && pass "there is a link for each network" || fail "links are missing"
    [ "$(status GET /api/chat)$(status POST /api/chat -d x)$(status PUT '/api/chat/up?n=a' -d x)$(status GET '/api/chat/dl?id=1')" = 401401401401 ] \
        && pass "the chat needs the code" || fail "the chat answers without the code"
    web POST /api/chat --data-binary '<b>from the browser</b>' > out/chat-send.json
    printf 'file from the browser' | web PUT '/api/chat/up?n=..%2F..%2Fsent.txt' --data-binary @- > out/chat-file.json
    [ "$(adb shell cat /storage/emulated/0/Download/OpenManager/sent.txt | tr -d '\r')" = "file from the browser" ] && pass "a file arrives, only in its folder" || fail "the file did not arrive"
    scroll_to "Chat with the browser"; tap "Chat with the browser"; wait_for "from the browser" 15; shot chat
    has "<b>from the browser</b>" && pass "the message shows in the phone as it was written" || fail "the message does not show"
    has "sent.txt" && pass "the file shows in the phone" || fail "the file does not show"
    tap "=Message"; sleep 1; adb shell input text "hello_browser"; sleep 1; tap "=Send"; sleep 2; shot chat-sent
    web GET '/api/chat?since=0' > out/chat.json
    grep -q hello_browser out/chat.json && pass "a message goes from the phone to the browser" || fail "the message did not reach the browser"
    grep -q '<' out/chat.json && fail "the answer has raw markup" || pass "the answer has no markup"
    adb shell input keyevent BACK; adb shell input keyevent BACK; sleep 1
    # Not every emulator can create one: then it has to say so, not hang or crash.
    if [ "$SDK" -ge 26 ]; then
        for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION NEARBY_WIFI_DEVICES; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done
        adb shell settings put secure location_mode 3; demo web_access; sleep 2
        if scroll_to "Create hotspot"; then
            tap "Create hotspot"; sleep 2; shot hotspot-ask; tap "Create hotspot"; sleep 8; scroll_to "Password:" >/dev/null || scroll_to "Android could not" >/dev/null; shot hotspot
            if has "Password:"; then
                pass "the hotspot shows its network and password"
            elif has "Android could not"; then
                echo "SKIP  this emulator cannot create a hotspot; the app says so"
            else fail "the hotspot says nothing"; fi
        else shot hotspot; fail "there is no button for the hotspot"; fi
    fi
    adb shell am force-stop $PKG; sleep 2
    [ "$(status GET /)" = 000 ] && pass "it is over when the app stops" || fail "it still answers"
    adb forward --remove tcp:$PORT 2>/dev/null
else shot web; fail "the browser access does not start"; fi

adb logcat -d 2>/dev/null > out/logcat.txt
grep -A3 "FATAL EXCEPTION" out/logcat.txt | grep -q "$PKG" && { fail "the app crashed"; grep -A25 "FATAL EXCEPTION" out/logcat.txt | head -60; } || pass "no crashes"
adb shell rm -rf $D /storage/emulated/0/Download/OpenManager
[ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
