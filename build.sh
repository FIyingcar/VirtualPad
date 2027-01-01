#!/usr/bin/env bash
# 免 Gradle 构建脚本：aapt2 -> javac -> d8 -> zipalign -> apksigner
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK:-/c/Windows/Temp/android-sdk}"
BT="$SDK/build-tools/35.0.0"
AJ="$SDK/platforms/android-35/android.jar"
BUILD="${VPAD_BUILD:-/c/Windows/Temp/vpad-build}"
KS="$ROOT/vpad.jks"
KS_PASS="vpad1234"
OUT="$ROOT/VirtualPad.apk"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/libs"

echo "== aapt2"
cd "$ROOT"
"$BT/aapt2.exe" compile --dir res -o "$BUILD/res.zip"
"$BT/aapt2.exe" link -o "$BUILD/base.apk" --manifest AndroidManifest.xml -I "$AJ" \
  --java "$BUILD/gen" --auto-add-overlay "$BUILD/res.zip"

echo "== javac"
cp "$ROOT"/libs/*.jar "$BUILD/libs/"
{
  find "$ROOT/src" -name "*.java"
  find "$BUILD/gen" -name "*.java"
} | while read -r f; do cygpath -m "$f"; done > "$BUILD/sources.txt"
CP="$(cygpath -m "$AJ")"
for j in "$BUILD"/libs/*.jar; do CP="$CP;$(cygpath -m "$j")"; done
javac --release 8 -encoding UTF-8 -nowarn -cp "$CP" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== d8"
find "$BUILD/classes" -name "*.class" | while read -r f; do cygpath -m "$f"; done > "$BUILD/classes.txt"
for j in "$BUILD"/libs/*.jar; do echo "$(cygpath -m "$j")" >> "$BUILD/classes.txt"; done
"$BT/d8.bat" --release --lib "$AJ" --min-api 26 --output "$BUILD/dex" @"$BUILD/classes.txt" > "$BUILD/d8.log" 2>&1 || { cat "$BUILD/d8.log"; exit 1; }

echo "== package"
"D:/python/python.exe" - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk" <<'PY'
import sys, zipfile
src, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]
zin = zipfile.ZipFile(src, 'r')
zout = zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    zout.writestr(item, zin.read(item.filename))
zout.write(dex, 'classes.dex')
zout.close(); zin.close()
PY

echo "== zipalign"
"$BT/zipalign.exe" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

if [ ! -f "$KS" ]; then
  echo "== create keystore"
  keytool -genkeypair -keystore "$KS" -alias vpad -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=vpad,O=Whale,C=CN" >/dev/null 2>&1
fi

echo "== sign"
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT" "$BUILD/aligned.apk"

echo "== done: $OUT"
ls -lh "$OUT"
