#!/usr/bin/env bash
# The page of a Markdown file (#52), on an emulator with a debug build in English.
# Usage: tools/markdown-e2e.sh [app.apk]   (default apks/new.apk; "-" uses the installed one)
# Prints PASS/FAIL lines, leaves the screenshots in out/, and exits with 1 if anything failed.
set -u
PKG=com.y.om
OPEN=$PKG/me.zhanghai.android.files.filelist.SmartOpenActivity
APK=${1:-apks/new.apk}
DIR=/sdcard/Download/om_markdown_e2e
FAILED=0
mkdir -p out
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
pass() { echo "PASS  $*"; }
fail() { echo "FAIL  $*"; FAILED=1; }
check() { local what=$1; shift; if "$@"; then pass "$what"; else fail "$what"; fi; }
shot() { timeout 45 adb exec-out screencap -p > "out/$1.png"; }
dump() { timeout 45 adb shell "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml" > out/ui.xml 2>/dev/null; }
# The center of the first node whose text or description is the one given.
at() {
    python3 - "$1" <<'P'
import html, re, sys
for n in re.findall(r"<node [^>]*>", open("out/ui.xml", errors="replace").read()):
    if any(html.unescape(v).strip().lower() == sys.argv[1].lower() for v in re.findall(r' (?:text|content-desc)="([^"]*)"', n)):
        a, b, c, d = map(int, re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', n).groups())
        print((a + c) // 2, (b + d) // 2); break
P
}
has() { [ -n "$(at "$1")" ]; }
wait_for() { local end=$((SECONDS + ${2:-25})); while [ $SECONDS -lt $end ]; do dump; has "$1" && return 0; sleep 1; done; return 1; }
tap() { local p; p=$(at "$1"); [ -n "$p" ] || { dump; p=$(at "$1"); }; [ -n "$p" ] || { echo "      not on screen: $1"; return 1; }; adb shell input tap $p; sleep 2; }
top() { adb shell dumpsys activity activities 2>/dev/null | grep -aE 'topResumedActivity|mResumedActivity' | head -1; }
on_top() { local i; for i in 1 2 3 4 5 6 7 8; do top | grep -q "$1" && return 0; sleep 1; done; echo "      on top: $(top)"; return 1; }
# colors SHOT: the share of the screen, in percent, that is close to the red of the picture.
red() { ffmpeg -v error -i "out/$1.png" -f rawvideo -pix_fmt rgb24 - | python3 -c '
import sys
d = sys.stdin.buffer.read(); n = len(d) // 3
print(100 * sum(1 for i in range(0, n, 7) if d[3*i] > 200 and d[3*i+1] < 60 and d[3*i+2] < 60) * 7 // max(n, 1))'; }
open_md() {
    adb shell am force-stop $PKG; sleep 1; adb logcat -c
    adb shell am start -W -a android.intent.action.VIEW -t text/markdown -d "file://$DIR/$1" -n $OPEN >/dev/null 2>&1
}

[ "$APK" = - ] || adb install -r -t "$APK" | tail -1
adb shell settings put global hide_error_dialogs 1
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1

ffmpeg -v error -y -f lavfi -i color=red:s=600x400 -frames:v 1 "$WORK/red.png"
cat > "$WORK/doc.md" <<'M'
# Main title

Some **bold words** and a [second document](other.md).

![red](red.png)

| Name | Size |
|------|------|
| alpha | 12 |

- [x] task done
- [ ] task open

```kotlin
val answer = 42
```

<script>document.title = "ran"; document.body.innerHTML = "SCRIPT RAN"</script>
M
printf '# The other page\n\nIt came from a link.\n' > "$WORK/other.md"
{ echo '# Too long'; head -c 1300000 /dev/zero | tr '\0' 'a' | fold -w 90; } > "$WORK/long.md"
adb shell "rm -rf $DIR; mkdir -p $DIR"
for f in red.png doc.md other.md long.md; do adb push "$WORK/$f" "$DIR/$f" >/dev/null; done

open_md doc.md
check "a Markdown file opens as a page" on_top HtmlViewerActivity
check "the title is text of the page, without its mark" wait_for "Main title" 40
check "the table has cells" has "alpha"
check "the code block is there" wait_for "val answer = 42" 5
if has "SCRIPT RAN"; then fail "a script of the document ran"; else pass "the scripts of the document do not run"; fi
sleep 2; shot md_page
R=$(red md_page); [ "${R:-0}" -ge 3 ] && pass "the picture next to the document is shown ($R %)" || fail "the picture is not shown ($R %)"
tap "second document"
check "a link to another document opens it" wait_for "The other page" 25
shot md_link
adb shell input keyevent BACK; sleep 2
check "back returns to the first one" wait_for "Main title" 15
tap "Edit source" || tap "Edit"
check "the button opens the editor" on_top TextEditorActivity
sleep 3; shot md_editor
open_md doc.md
check "the editor is remembered" on_top TextEditorActivity
sleep 3; dump
tap "Preview" || { tap "More options" && tap "Preview"; }
check "Preview goes back to the page" on_top HtmlViewerActivity
check "and it shows the document" wait_for "Main title" 25
open_md doc.md
check "the page is remembered" on_top HtmlViewerActivity
open_md long.md
check "a file of more than 1 MB goes to the editor" on_top TextEditorActivity
sleep 3; shot md_long
if adb logcat -d | grep -a -A12 'FATAL EXCEPTION' | grep -a "$PKG"; then fail "the app crashed"; else pass "no crash"; fi
adb shell "rm -rf $DIR"
[ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
