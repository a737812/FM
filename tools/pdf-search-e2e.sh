#!/usr/bin/env bash
# Search and annotations of the PDF viewer (#48), on an emulator with a debug build in English.
# Usage: tools/pdf-search-e2e.sh [app.apk]   (default apks/new.apk; "-" uses the installed one)
# Prints PASS/FAIL lines, leaves the screenshots and the saved documents in out/, and exits with
# 1 if anything failed.
set -u
PKG=com.y.om
VIEWER=$PKG/me.zhanghai.android.files.filelist.SmartOpenActivity
APK=${1:-apks/new.apk}
DIR=/sdcard/Download/om_pdf_e2e
FAILED=0
mkdir -p out
pass() { echo "PASS  $*"; }
fail() { echo "FAIL  $*"; FAILED=1; }
shot() { timeout 45 adb exec-out screencap -p > "out/$1.png"; }
omlog() { adb logcat -d -s OMPdf 2>/dev/null; }

# The center of the first node with one of these texts or descriptions.
at() {
    timeout 45 adb shell "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml" | python3 -c '
import html, re, sys
xml = sys.stdin.read()
for wanted in sys.argv[1:]:
    for n in re.findall(r"<node [^>]*>", xml):
        values = [html.unescape(v) for v in re.findall(r" (?:text|content-desc)=\"([^\"]*)\"", n)]
        if any(v.lower() == wanted.lower() for v in values):
            a, b, c, d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups())
            print((a + c) // 2, (b + d) // 2)
            sys.exit(0)
sys.exit(1)' "$@"
}
tap() { local p; p=$(at "$@") || { echo "      not on screen: $1"; return 1; }; adb shell input tap $p; sleep 1; }
shows() { at "$@" >/dev/null; }
gesture() { adb shell "am broadcast -a me.zhanghai.android.files.action.PDF_DEMO --es gesture '$1'" >/dev/null; sleep "${2:-2}"; }

open_pdf() {
    adb shell am force-stop $PKG; sleep 1; adb logcat -c
    adb shell am start -W -a android.intent.action.VIEW -t application/pdf -d "file://$DIR/$1" -n $VIEWER >/dev/null 2>&1
    sleep 7
}
annotate() { tap Annotate || { tap "More options" && tap Annotate; }; sleep 2; }

# spot PAGE X Y: the pixel of the screen for a point of a page, in fractions from its top left.
spot() {
    omlog | python3 -c '
import re, sys
page, x, y = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
found = re.findall(r"place page=%s left=(-?\d+) top=(-?\d+) width=(\d+) height=(\d+)" % page, sys.stdin.read())
if not found: sys.exit(1)
l, t, w, h = map(int, found[-1])
print(round(l + x * w), round(t + y * h))' "$@"
}
# drag PAGE X1 Y1 X2 Y2
drag() {
    local from to
    from=$(spot "$1" "$2" "$3") && to=$(spot "$1" "$4" "$5") || { echo "      page $1 is not on screen"; return 1; }
    adb shell input swipe $from $to 700; sleep 2
}
# colored SHOT PAGE X1 Y1 X2 Y2: how much of that part of the page has a color, in percent.
# The pages are black on white, and the themes of the reader give them a single tone.
colored() {
    local a b
    a=$(spot "$2" "$3" "$4") && b=$(spot "$2" "$5" "$6") || { echo 0; return; }
    python3 - "out/$1.png" $a $b <<'PY'
import struct, sys, zlib
data = open(sys.argv[1], "rb").read()
x1, y1, x2, y2 = map(int, sys.argv[2:6])
i, idat = 8, b""
while i < len(data):
    n, kind = struct.unpack(">I4s", data[i:i + 8]); body = data[i + 8:i + 8 + n]; i += 12 + n
    if kind == b"IHDR": width, height, depth, color = struct.unpack(">IIBB", body[:10])
    if kind == b"IDAT": idat += body
bpp = {2: 3, 6: 4}[color] * depth // 8
raw = zlib.decompress(idat); stride = width * bpp; before = bytearray(stride); good = total = 0
for y in range(min(y2, height)):
    f = raw[y * (stride + 1)]; row = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
    for x in range(stride) if f else ():
        a = row[x - bpp] if x >= bpp else 0; b = before[x]; c = before[x - bpp] if x >= bpp else 0
        if f == 1: p = a
        elif f == 2: p = b
        elif f == 3: p = (a + b) // 2
        else:
            q = a + b - c; pa, pb, pc = abs(q - a), abs(q - b), abs(q - c)
            p = a if pa <= pb and pa <= pc else b if pb <= pc else c
        row[x] = (row[x] + p) & 255
    before = row
    if y >= y1:
        for x in range(max(x1, 0), min(x2, width)):
            r = row[x * bpp:x * bpp + 3]; total += 1; good += max(r) - min(r) > 60
print(good * 100 // total if total else 0)
PY
}
# check_saved ORIGINAL SAVED KINDS: the original is intact at the start, and what was added.
check_saved() {
    python3 - "$@" <<'PY'
import re, sys
old, new = open(sys.argv[1], "rb").read(), open(sys.argv[2], "rb").read()
if not new.startswith(old): sys.exit("the original bytes are not at the start")
added = new[len(old):]
kinds = sorted(k.decode() for k in re.findall(rb"/Type /Annot /Subtype /(\w+)", added))
print("      added %d bytes: %s" % (len(added), " ".join(kinds)))
if kinds != sorted(sys.argv[3].split()): sys.exit("expected " + sys.argv[3])
start = int(re.findall(rb"startxref\s+(\d+)", added)[-1])
if start < len(old) or not (new[start:start + 4] == b"xref" or re.match(rb"\d+ \d+ obj", new[start:start + 20])):
    sys.exit("startxref does not point to a cross-reference")
previous = re.findall(rb"startxref\s+(\d+)", old)[-1]
if not re.search(rb"/Prev " + previous + rb"\b", added): sys.exit("/Prev does not point to the one before")
PY
}

# --- The documents ---
python3 - out <<'PY'
import hashlib, sys, zlib
out = sys.argv[1]

def page_text(lines, size=20):
    s = ""
    for y, text, font in lines: s += "BT /%s %d Tf 60 %d Td %s Tj ET\n" % (font, size, y, text)
    return s.encode("cp1252")

def document(pages):
    """pages: (content, extra keys). Object 1 catalog, 2 pages, 3 and 4-6 fonts, then two for each page."""
    objs = {1: b"<</Type /Catalog /Pages 2 0 R>>",
            3: b"<</Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding>>",
            4: b"<</Type /Font /Subtype /Type0 /BaseFont /STSong-Light /Encoding /UniGB-UCS2-H /DescendantFonts [5 0 R]>>",
            5: b"<</Type /Font /Subtype /CIDFontType0 /BaseFont /STSong-Light /CIDSystemInfo <</Registry (Adobe) /Ordering (GB1) /Supplement 2>> /FontDescriptor 6 0 R /DW 1000>>",
            6: b"<</Type /FontDescriptor /FontName /STSong-Light /Flags 6 /FontBBox [-25 -254 1000 880] /ItalicAngle 0 /Ascent 880 /Descent -120 /CapHeight 880 /StemV 93>>"}
    kids = []
    for i, (content, extra) in enumerate(pages):
        p = 7 + 2 * i; kids.append(b"%d 0 R" % p)
        objs[p] = b"<</Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Resources <</Font <</F1 3 0 R /F2 4 0 R>>>> /Contents %d 0 R%s>>" % (p + 1, extra)
        objs[p + 1] = (b"", content)
    objs[2] = b"<</Type /Pages /Kids [" + b" ".join(kids) + b"] /Count %d>>" % len(pages)
    return objs

def body(n, o, crypt=None):
    if isinstance(o, tuple):
        data = crypt(n, o[1]) if crypt else o[1]
        return b"%d 0 obj\n<<%s/Length %d>>\nstream\n" % (n, o[0], len(data)) + data + b"\nendstream\nendobj\n"
    return b"%d 0 obj\n%s\nendobj\n" % (n, o)

def classic(objs, extra=b"", crypt=None):
    f = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n"); at = {}
    for n in sorted(objs): at[n] = len(f); f += body(n, objs[n], crypt)
    x = len(f); f += b"xref\n0 %d\n0000000000 65535 f \n" % (max(objs) + 1)
    for n in range(1, max(objs) + 1): f += b"%010d 00000 n \n" % at[n]
    return bytes(f + b"trailer\n<</Size %d /Root 1 0 R%s>>\nstartxref\n%d\n%%%%EOF\n" % (max(objs) + 1, extra, x))

def modern(objs):
    """PDF 1.5: the objects in a compressed stream, and the cross-reference in another."""
    f = bytearray(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n"); entry = {0: (0, 0, 65535)}
    inside = [n for n in sorted(objs) if not isinstance(objs[n], tuple)]
    head, data = b"", b""
    for i, n in enumerate(inside): head += b"%d %d " % (n, len(data)); data += objs[n] + b"\n"
    top = max(objs) + 1
    for i, n in enumerate(inside): entry[n] = (2, top, i)
    streams = {n: (b"/Filter /FlateDecode ", zlib.compress(o[1])) for n, o in objs.items() if isinstance(o, tuple)}
    streams[top] = (b"/Type /ObjStm /N %d /First %d /Filter /FlateDecode " % (len(inside), len(head)), zlib.compress(head + data))
    for n in sorted(streams): entry[n] = (1, len(f), 0); f += body(n, streams[n])
    x = len(f); entry[top + 1] = (1, x, 0)
    rows = b""; last = bytes(7)
    for n in range(top + 2):
        a, b, c = entry[n]; row = bytes([a]) + b.to_bytes(4, "big") + c.to_bytes(2, "big")
        rows += b"\x02" + bytes((p - q) & 255 for p, q in zip(row, last)); last = row
    f += body(top + 1, (b"/Type /XRef /Size %d /Root 1 0 R /W [1 4 2] /Filter /FlateDecode /DecodeParms <</Predictor 12 /Columns 7>> " % (top + 2), zlib.compress(rows)))
    return bytes(f + b"startxref\n%d\n%%%%EOF\n" % x)

def rc4(key, data):
    s = list(range(256)); j = 0; o = bytearray()
    for i in range(256): j = (j + s[i] + key[i % len(key)]) & 255; s[i], s[j] = s[j], s[i]
    i = j = 0
    for c in data:
        i = (i + 1) & 255; j = (j + s[i]) & 255; s[i], s[j] = s[j], s[i]; o.append(c ^ s[(s[i] + s[j]) & 255])
    return bytes(o)

def locked(objs):
    """Opens without asking (the user password is empty), but it is encrypted: RC4 of 40 bits."""
    pad = bytes.fromhex("28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A")
    ident = hashlib.md5(b"om").digest()
    owner = rc4(hashlib.md5(pad).digest()[:5], pad)
    key = hashlib.md5(pad + owner + (-44 & 0xFFFFFFFF).to_bytes(4, "little") + ident).digest()[:5]
    user = rc4(key, pad); n = max(objs) + 1
    crypt = lambda num, data: rc4(hashlib.md5(key + num.to_bytes(3, "little") + b"\0\0").digest()[:10], data)
    objs = dict(objs); objs[n] = b"<</Filter /Standard /V 1 /R 2 /O <%s> /U <%s> /P -44>>" % (owner.hex().encode(), user.hex().encode())
    return classic(objs, b" /Encrypt %d 0 R /ID [<%s> <%s>]" % (n, ident.hex().encode(), ident.hex().encode()), crypt)

chinese = "<" + "中文搜索测试".encode("utf-16-be").hex() + ">"
pages = []
for i in range(12):
    lines = [(700, "(Page %d of the document)" % (i + 1), "F1")]
    if i in (0, 4, 9): lines.append((600, "(Canci\xf3n de oto\xf1o)", "F1"))
    if i == 0: lines += [(500, "(Underline these words)", "F1")]
    if i == 2: lines.append((400, "(Turned sideways)", "F1"))
    if i == 6: lines.append((600, chinese, "F2"))
    pages.append((page_text(lines), b" /Rotate 90" if i == 2 else b""))
write = lambda name, data: open(out + "/" + name, "wb").write(data)
write("om_classic.pdf", classic(document(pages)))
write("om_modern.pdf", modern(document(pages[:3])))
write("om_scan.pdf", classic(document([(b"0.5 g 100 100 400 600 re f", b"")] * 2)))
write("om_locked.pdf", locked(document(pages[:2])))
PY
[ "${GENERATE_ONLY:-}" = 1 ] && exit 0

[ "$APK" = - ] || adb install -r -t "$APK" | tail -1
adb shell settings put global hide_error_dialogs 1
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null
adb shell "rm -rf $DIR; mkdir -p $DIR"
for f in om_classic om_modern om_scan om_locked; do adb push out/$f.pdf $DIR/$f.pdf >/dev/null; done

echo "=== Search ==="
# "Canción de otoño" is at 60,600 of 600 x 800 with 20 points: from 0.10 to 0.36 across, 0.232 to 0.255 down.
open_pdf om_classic.pdf
if tap "Find in Document"; then pass "the viewer has a search action"; else fail "no search action"; fi
adb shell input text cancion; sleep 4
R=$(omlog | grep "search done" | tail -1); echo "      ${R##*OMPdf}"
case "$R" in *"total=3 "*) pass "'cancion' finds the three 'Canción'" ;; *) fail "'cancion' does not give 3 matches" ;; esac
shows "1 of 3" && pass "the bar says 1 of 3" || fail "the bar does not say 1 of 3"
gesture places; shot pdf_search_first
IN=$(colored pdf_search_first 1 0.105 0.233 0.21 0.252); OUTSIDE=$(colored pdf_search_first 1 0.105 0.10 0.40 0.13)
[ "$IN" -ge 50 ] && [ "$OUTSIDE" -le 5 ] && pass "the match is marked in its place ($IN%, other text $OUTSIDE%)" || fail "the mark is not over the match ($IN%, other text $OUTSIDE%)"
adb shell input keyevent KEYCODE_ESCAPE >/dev/null 2>&1; sleep 1
shows "1 of 3" || { gesture "search:cancion" 4; }
tap Next; sleep 3; gesture places; shot pdf_search_next
shows "2 of 3" && spot 5 0 0 >/dev/null && pass "next goes to page 5" || fail "next did not go to page 5"
IN=$(colored pdf_search_next 5 0.105 0.233 0.21 0.252)
[ "$IN" -ge 50 ] && pass "the match of page 5 is marked ($IN%)" || fail "the match of page 5 is not marked ($IN%)"
tap Previous; sleep 3; shows "1 of 3" && pass "previous goes back" || fail "previous does not go back"
gesture "search:搜索" 5; R=$(omlog | grep "search done" | tail -1)
case "$R" in *"total=1 "*"page=7 "*) pass "Chinese text is found on page 7" ;; *) fail "Chinese text is not found: ${R##*OMPdf}" ;; esac
shot pdf_search_chinese
# Turned by 90 degrees: the text at 60,400 goes down from the top: x = 400/800, y = 60/600.
gesture "search:sideways" 5; gesture places; shot pdf_search_turned
IN=$(colored pdf_search_turned 3 0.500 0.25 0.518 0.33)
[ "$IN" -ge 50 ] && pass "the match of a turned page is in its place ($IN%)" || fail "the match of a turned page is not in its place ($IN%)"
gesture pinch 4; gesture places; shot pdf_search_zoomed
gesture double_tap 3
gesture "search:nothinglikethis" 4; shows "No matches" && pass "says that there are no matches" || fail "does not say that there are no matches"
tap "Close search"; shows "Find in Document" && pass "the search closes" || fail "the search does not close"
open_pdf om_scan.pdf; gesture "search:word" 4; shot pdf_search_scan
shows "This document has no text to search: its pages are images" && pass "a scanned document says it has no text" || fail "a scanned document does not say it has no text"

# annotate_and_save NAME: one of each kind, an undo, and save.
annotate_and_save() {
    local name=$1
    open_pdf "$name.pdf"; annotate; gesture places
    if ! shows "Highlight"; then shot "${name}_no_bar"; fail "$name: the annotation bar did not open"; return; fi
    drag 1 0.105 0.243 0.34 0.243; shot "${name}_highlight"
    IN=$(colored "${name}_highlight" 1 0.105 0.234 0.21 0.252)
    [ "$IN" -ge 50 ] && pass "$name: dragging over the text highlights it ($IN%)" || fail "$name: the text is not highlighted ($IN%)"
    tap Underline; drag 1 0.105 0.368 0.40 0.368
    tap Draw; drag 1 0.55 0.55 0.85 0.60
    drag 1 0.55 0.65 0.85 0.65; tap Undo
    tap Note; adb shell input tap $(spot 1 0.8 0.3); sleep 2; adb shell input text hello; sleep 1; tap OK; sleep 1
    shot "${name}_all"
    omlog | grep "annotations edited" | tail -1 | grep -q "here=4 unsaved=4" && pass "$name: four annotations, and the undone one is gone" || fail "$name: not four annotations: $(omlog | grep 'annotations edited' | tail -1)"
    tap Save; sleep 5; shot "${name}_saved"
    omlog | grep -q "annotations saved" && pass "$name: saved" || fail "$name: not saved"
    adb pull "$DIR/$name.pdf" "out/${name}_annotated.pdf" >/dev/null 2>&1
    if check_saved "out/$name.pdf" "out/${name}_annotated.pdf" "Highlight Underline Ink Text"; then
        pass "$name: the original bytes are intact and the annotations come after them"
    else fail "$name: the saved document is not as expected"; fi
    [ "$(adb shell ls -A $DIR | tr -d '\r' | grep -c "om-tmp\|\.tmp")" = 0 ] && pass "$name: no temporary files are left" || fail "$name: a temporary file was left"
}

echo "=== Annotations: document with a cross-reference table ==="
annotate_and_save om_classic
open_pdf om_classic.pdf; gesture places; shot pdf_reopened
R=$(omlog | grep "annotations page=1 " | tail -1)
case "$R" in *HIGHLIGHT*) case "$R" in *UNDERLINE*) case "$R" in *INK*) case "$R" in *NOTE*) R=all ;; esac ;; esac ;; esac ;; esac
[ "$R" = all ] && pass "the four annotations are read when it is opened again" || fail "they are not read again: $R"
IN=$(colored pdf_reopened 1 0.105 0.234 0.21 0.252)
[ "$IN" -ge 50 ] && pass "they are seen without annotating ($IN%)" || fail "they are not seen when it is opened again ($IN%)"
adb shell input tap $(spot 1 0.8 0.3); sleep 2; shows hello && pass "touching the note shows its text" || fail "the note does not show its text"
tap OK
echo "=== Deleting a saved annotation ==="
annotate; tap "Delete annotation"; gesture places; adb shell input tap $(spot 1 0.15 0.243); sleep 2
tap Save; sleep 5; adb pull $DIR/om_classic.pdf out/om_classic_deleted.pdf >/dev/null 2>&1
open_pdf om_classic.pdf; gesture places; shot pdf_deleted
R=$(omlog | grep "annotations page=1 " | tail -1)
case "$R" in *HIGHLIGHT*|"") fail "the highlight is still there: $R" ;; *) pass "the deleted highlight is gone, the others stay" ;; esac
check_saved out/om_classic_annotated.pdf out/om_classic_deleted.pdf "" && pass "deleting is also added at the end" || fail "deleting changed the document in another way"

echo "=== Leaving without saving ==="
BEFORE=$(adb shell md5sum $DIR/om_classic.pdf | cut -c1-32)
annotate; gesture places; drag 1 0.105 0.118 0.40 0.118; adb shell input keyevent KEYCODE_BACK; sleep 2; shot pdf_unsaved
if shows "There are annotations that are not saved."; then pass "asks before losing the annotations"; tap Discard; else fail "does not ask about the annotations"; fi
AFTER=$(adb shell md5sum $DIR/om_classic.pdf | cut -c1-32)
[ -n "$BEFORE" ] && [ "$BEFORE" = "$AFTER" ] && pass "discarding leaves the document as it was" || fail "the document changed without saving"

echo "=== Annotations: document with a cross-reference stream ==="
annotate_and_save om_modern

echo "=== Encrypted document ==="
BEFORE=$(adb shell md5sum $DIR/om_locked.pdf | cut -c1-32)
open_pdf om_locked.pdf; annotate; shot pdf_locked
shows "This document is protected, so annotations cannot be added to it. It has not been changed." && pass "an encrypted document says that it cannot be annotated" || fail "an encrypted document does not say why"
AFTER=$(adb shell md5sum $DIR/om_locked.pdf | cut -c1-32)
[ -n "$BEFORE" ] && [ "$BEFORE" = "$AFTER" ] && pass "and it is not touched" || fail "the encrypted document changed"

adb shell am force-stop $PKG
adb logcat -d -s AndroidRuntime | grep -A3 "FATAL EXCEPTION" | grep -q "$PKG" && fail "the app crashed (see logcat)"
[ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
