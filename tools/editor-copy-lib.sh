# What the two tests of copying in the text editor share: editor-copy-test.sh, editor-copy-ways-test.sh.
ACTIVITY=com.y.om/me.zhanghai.android.files.viewer.text.TextEditorActivity
UI=$(mktemp)
FAILED=0

fail() {
    echo "FAIL: $1"
    FAILED=1
    adb logcat -d -s OMEditMenu OMEditor | tail -3 | sed 's/^/      /'
}

# In the flags of a view (V.E...... .F......) the F is the focus.
focus() {
    echo "      focus $1: $(adb shell dumpsys activity top | tr -d '\r' |
        grep -oE "[VIG][.F][.E][^ ]* .[.F][^ ]* [^ ]* #[0-9a-f]+ app:id/(codeEditor|searchEdit)" | tr '\n' ' ')"
}

bounds() {  # <view id>: "left top right bottom"
    adb shell rm -f /data/local/tmp/ui.xml
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    adb shell cat /data/local/tmp/ui.xml > "$UI" 2>/dev/null
    grep -o "resource-id=\"[^\"]*:id/$1\"[^>]*" "$UI" | head -1 |
        sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'
}

tap_view() {
    local left top right bottom
    read -r left top right bottom <<< "$(bounds "$1")"
    [ -n "$bottom" ] || return 1
    adb shell input tap $(((left + right) / 2)) $(((top + bottom) / 2))
    sleep 1
}

# The floating menu is a popup window, which is not in the dump: the debug build logs its buttons.
menus() { adb logcat -d -s OMEditMenu | grep -c "shown"; }

menu_after() {  # <count of menus before>: whether another one came up
    for _ in $(seq 20); do
        [ "$(menus)" -gt "$1" ] && return 0
        sleep 0.3
    done
    return 1
}

long_press() {  # <x> <y>: whether the floating menu came up
    local before
    before=$(menus)
    adb shell input swipe "$1" "$2" "$1" "$2" 1000
    menu_after "$before"
}

tap_menu() {  # <button>
    local at
    at=$(adb logcat -d -s OMEditMenu | grep "shown" | tail -1 | sed 's/.*shown //' | tr ';' '\n' |
        sed -n "s/^$1@\([0-9]*\),\([0-9]*\),.*/\1 \2/p")
    [ -n "$at" ] || return 1
    adb shell input tap $at
    sleep 1
}

open_editor() {  # <file>
    adb shell am force-stop com.y.om
    adb shell am start -W -n "$ACTIVITY" --es com.y.om.extra.PATH_URI "file://$1" >/dev/null
    # The text is drawn once the progress circle goes away.
    for _ in $(seq 10); do
        [ -n "$(bounds codeEditor)" ] && ! grep -q ':id/progress"' "$UI" && break
        sleep 0.3
    done
    sleep 0.5
}
