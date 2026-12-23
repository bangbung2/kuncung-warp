#!/usr/bin/env bash
# Build KuncungWarp-lite.apk — engine native (MASQUE H2, tanpa Xray/Go), arm64 saja.
# Target ukuran: ~1 MB (setara Embeng MASQUE).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="$HOME/android-toolchain/sdk"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
OUT="$ROOT/build"
mkdir -p "$OUT"

if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

echo "== [1/6] Engine native-lite (android/arm64) =="
make -C "$ROOT/native-lite" android

echo "== [2/6] aapt2 compile res =="
rm -f "$OUT/res.zip"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"

echo "== [3/6] aapt2 link =="
rm -f "$OUT/base.apk"
rm -rf "$OUT/gen"
mkdir -p "$OUT/gen"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$PLATFORM" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --min-sdk-version 21 --target-sdk-version 33 \
  --version-code 8 --version-name "1.7" \
  --auto-add-overlay \
  -R "$OUT/res.zip" \
  -A "$ROOT/app/src/main/assets" \
  --java "$OUT/gen"

echo "== [4/6] javac =="
rm -rf "$OUT/classes"
mkdir -p "$OUT/classes"
find "$ROOT/app/src/main/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== [5/6] d8 -> classes.dex =="
rm -rf "$OUT/dex" "$OUT/classes.jar"
mkdir -p "$OUT/dex"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --release --lib "$PLATFORM" --min-api 21 \
  --output "$OUT/dex" "$OUT/classes.jar"

echo "== [6/6] Paket APK lite (arm64 saja) + sign =="
python3 - "$OUT" "$ROOT" <<'PYEOF'
import sys, zipfile, shutil, os
out, root = sys.argv[1], sys.argv[2]
base = os.path.join(out, "base.apk")
dex = os.path.join(out, "dex", "classes.dex")
so = os.path.join(root, "native-lite", "libkuncungwarp.so")
if not os.path.exists(so):
    sys.exit("libkuncungwarp.so tidak ada — jalankan make android dulu")
u = os.path.join(out, "lite-unsigned.apk")
shutil.copy(base, u)
with zipfile.ZipFile(u, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    z.write(so, "lib/arm64-v8a/libkuncungwarp.so")
print("paket OK: classes.dex + lib/arm64-v8a (lite)")
PYEOF

"$BT/zipalign" -f 4 "$OUT/lite-unsigned.apk" "$OUT/lite-aligned.apk"
KS="$ROOT/kuncung.keystore"
rm -f "$OUT/KuncungWarp-lite.apk"
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:kuncung123 --key-pass pass:kuncung123 \
  --out "$OUT/KuncungWarp-lite.apk" "$OUT/lite-aligned.apk"
"$BT/apksigner" verify "$OUT/KuncungWarp-lite.apk" > /dev/null && echo "sign OK"

echo
echo "DONE:"
ls -la "$OUT/KuncungWarp-lite.apk"
