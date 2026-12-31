#!/usr/bin/env bash
# Text selected with the finger in the text editor can be copied (Telegram #1198), also in read-only
# mode and after a search. The screen is in touch mode, as on a phone: there Android 9 and later
# gives no view the focus when a window opens.
FILE=/storage/emulated/0/om_copy_test.txt
. "$(dirname "$0")/editor-copy-lib.sh"

echo ">>> Copying text in the editor with the finger..."
adb shell "echo copiedcopiedcopied > $FILE; i=0; while [ \$i -lt 60 ]; do echo targettargettarget >> $FILE; i=\$((i+1)); done"
# One touch, on any screen, and the system is in touch mode.
adb shell input tap 540 1200
sleep 1

open_editor $FILE
read -r left top right bottom <<< "$(bounds codeEditor)"
if [ -z "$bottom" ]; then
    fail "the editor is not on the screen"
    exit 1
fi
x=$((left + 190))
focus "in a file just opened"
if long_press $x $((top + 30)); then
    echo "PASS: a long press in a file just opened shows the menu with Copy"
else
    fail "a long press in a file just opened shows no menu: there is no way to copy"
fi

open_editor $FILE
tap_view action_toggle_edit || fail "no read-only button"
if long_press $x $((top + 30)) && tap_menu Copy; then
    tap_view action_toggle_edit
    # Pasted over a word of another line, and saved.
    if long_press $x $((top + 500)) && tap_menu Paste; then
        tap_view action_save
        sleep 1
    fi
    if [ "$(adb shell cat $FILE | grep -c copiedcopiedcopied)" = 2 ]; then
        echo "PASS: what is copied in read-only mode can be pasted"
    else
        fail "the text copied in read-only mode did not reach the clipboard"
    fi
else
    fail "a long press in read-only mode shows no menu: there is no way to copy"
fi

# The search field takes the focus: what was searched for can be copied, with the panel open or closed.
for mode in "edit" "read-only"; do
    open_editor $FILE
    [ "$mode" = "edit" ] || tap_view action_toggle_edit
    tap_view action_search || fail "no search button"
    focus "searching, $mode mode"
    if long_press $x $((top + 30)); then
        echo "PASS: a long press shows the menu with the search open ($mode mode)"
    else
        fail "a long press shows no menu with the search open ($mode mode)"
    fi
    open_editor $FILE
    [ "$mode" = "edit" ] || tap_view action_toggle_edit
    tap_view action_search
    tap_view searchCloseBtn || fail "the search has no close button"
    focus "after the search, $mode mode"
    if long_press $x $((top + 30)); then
        echo "PASS: a long press shows the menu after a search ($mode mode)"
    else
        fail "a long press shows no menu after a search ($mode mode)"
    fi
done

adb shell am force-stop com.y.om
adb shell rm -f $FILE $FILE.bak
rm -f "$UI"
exit $FAILED
