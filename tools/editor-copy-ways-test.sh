#!/usr/bin/env bash
# The ways to select text in the editor with the finger, and the files that are drawn otherwise (one
# huge line, a long text): each time, what was copied is pasted into another file, which is saved.
FOLDER=/storage/emulated/0/om_copy_ways
. "$(dirname "$0")/editor-copy-lib.sh"

# copied <what> <least characters> <most>: Copy is tapped, and the file it is pasted into grows by that.
copied() {
    local size
    adb logcat -G 4M
    if ! tap_menu Copy; then
        fail "$1: the menu has no Copy"
        return
    fi
    # What Android says of a text that does not fit in the clipboard, if anything.
    adb logcat -d -t 400 | grep -E "FAILED BINDER|TransactionTooLarge|ClipboardService|lipboard.*(xception|denied)" |
        tail -4 | sed 's/^/      /'
    adb shell "echo > $FOLDER/target.txt"
    open_editor $FOLDER/target.txt
    if ! long_press $x $((top + 30)) || ! tap_menu Paste; then
        echo "      no Paste in the menu"
    fi
    tap_view action_save
    for _ in $(seq 20); do
        size=$(adb shell stat -c %s $FOLDER/target.txt | tr -d '\r')
        [ "$size" -ge "$2" ] && break
        sleep 0.5
    done
    if [ "$size" -ge "$2" ] && [ "$size" -le "$3" ]; then
        echo "PASS: $1 ($size characters)"
    else
        fail "$1: $size characters pasted, between $2 and $3 expected"
    fi
}

column() { adb logcat -d -s OMEditor | grep -o "cursor=[0-9:]*" | tail -1 | cut -d: -f2; }

finger() { adb shell input motionevent "$1" "$2" "$3"; }

adb shell "mkdir -p $FOLDER; i=0; while [ \$i -lt 60 ]; do echo wordwordwordword wordwordwordword; i=\$((i+1)); done > $FOLDER/words.txt"
python3 -c "print(('wordwordwordword ' * 17 + '\n') * 345, end='')" > /tmp/100k.txt
python3 -c "print(('wordwordwordword ' * 17 + '\n') * 1040, end='')" > /tmp/300k.txt
python3 -c "print('{\"key\":\"wordwordwordword\"},' * 5600, end='')" > /tmp/line.json
adb push /tmp/100k.txt /tmp/300k.txt /tmp/line.json $FOLDER/ >/dev/null
open_editor $FOLDER/words.txt
read -r left top right bottom <<< "$(bounds codeEditor)"
x=$((left + 190))

# The width of a letter, from the columns two taps land on.
adb shell input tap $x $((top + 30)); sleep 0.7; first=$(column)
adb shell input tap $((x + 200)) $((top + 30)); sleep 0.7; last=$(column)
echo "      columns $first and $last, 200 px apart"
end=$((x + (17 - first) * 200 / (last - first)))

open_editor $FOLDER/words.txt
before=$(menus)
adb shell "input tap $x $((top + 30)) & sleep 0.12; input tap $x $((top + 30)); wait"
sleep 1
menu_after "$before" && copied "a word by double tap" 16 18 || fail "a double tap shows no menu"

open_editor $FOLDER/words.txt
long_press $x $((top + 30)) || fail "no menu for a word"
sleep 0.5
before=$(menus)
finger DOWN $((end + 12)) $((top + 80))
for down in 100 200 300 400; do finger MOVE $((end + 12)) $((top + 80 + down)); done
finger UP $((end + 12)) $((top + 480))
menu_after "$before" && copied "several lines, dragging the handle of the selection" 40 2000 ||
    fail "the menu does not come back after dragging the handle of the selection"

open_editor $FOLDER/line.json
long_press $x $((top + 30)) && copied "a word of a line of 140 000 characters" 3 40 || fail "no menu in a huge line"

open_editor $FOLDER/100k.txt
long_press $x $((top + 30)) && tap_menu "Select all" && copied "a whole text of 100 000 characters" 95000 105000 ||
    fail "no menu for a whole text"

open_editor $FOLDER/300k.txt
long_press $x $((top + 30)) && tap_menu "Select all" && copied "a whole text of 300 000 characters" 280000 310000 ||
    fail "no menu for a whole long text"

adb shell am start -W -S -n com.y.om/me.zhanghai.android.files.settings.SettingsActivity --es DEMO_PERF_MODE on >/dev/null
sleep 2
open_editor $FOLDER/words.txt
long_press $x $((top + 30)) && copied "a word in Ultra Performance mode" 16 18 || fail "no menu in Ultra Performance mode"

adb shell am force-stop com.y.om
adb shell rm -rf $FOLDER
rm -f "$UI" /tmp/100k.txt /tmp/300k.txt /tmp/line.json
exit $FAILED
