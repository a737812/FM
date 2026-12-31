#!/usr/bin/env bash
# A binary XML on its own, outside its APK, becomes text from its menu (Tools > Decode binary XML).
FOLDER=/storage/emulated/0/om_axml
. "$(dirname "$0")/editor-copy-lib.sh"

decode() {  # <file>: Tools > Decode binary XML in its menu
    adb shell am force-stop com.y.om
    adb shell am start -W -n com.y.om/me.zhanghai.android.files.filelist.FileListActivity \
        --es SHOW_DEMO_DIALOG file_menu --es DEMO_FILE "$FOLDER/$1" >/dev/null
    for _ in 1 2 3 4 5; do tap_view btnTools && break; done
    for _ in 1 2 3; do
        tap_view toolDecodeXml && return
        adb shell input swipe 540 1700 540 1000 300
    done
    fail "no Decode binary XML in the menu of $1"
}

unzip -p apk-to-test/app-debug.apk AndroidManifest.xml > /tmp/manifest.xml
echo '<a>plain text</a>' > /tmp/plain.xml
adb shell mkdir -p $FOLDER
adb push /tmp/manifest.xml /tmp/plain.xml $FOLDER/ >/dev/null
decode manifest.xml
decode manifest.xml
decode plain.xml
bounds none >/dev/null
sleep 1
echo "      $(adb shell ls $FOLDER | tr -d '\r' | tr '\n' ' ')"
if adb shell cat $FOLDER/manifest.decoded.xml | grep -q 'package="com.y.om"' &&
    adb shell "cmp $FOLDER/manifest.decoded.xml '$FOLDER/manifest.decoded (2).xml' && echo same" | grep -q same; then
    echo "PASS: a binary manifest is decoded beside it, and the second time into another file"
else
    fail "the binary manifest was not decoded: $(adb shell head -c 300 $FOLDER/manifest.decoded.xml)"
fi
if [ "$(adb shell cat $FOLDER/manifest.xml | sha256sum)" = "$(sha256sum < /tmp/manifest.xml)" ]; then
    echo "PASS: the original stays as it was"
else
    fail "the original changed"
fi
if grep -q "not binary XML" "$UI" && ! adb shell ls $FOLDER | grep -q plain.decoded; then
    echo "PASS: a plain text XML is refused with a message"
else
    fail "a plain text XML gave no message, or a file"
fi

adb shell am force-stop com.y.om
adb shell rm -rf $FOLDER
rm -f "$UI" /tmp/manifest.xml /tmp/plain.xml
exit $FAILED
