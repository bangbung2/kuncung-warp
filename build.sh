#!/usr/bin/env bash
# Build APK Kuncung Warp dari nol tanpa Gradle:
#   Go c-shared -> aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="$HOME/android-toolchain/sdk"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
NDK="$SDK/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64"
OUT="$ROOT/build"
mkdir -p "$OUT"

# --- Java home (JDK 21) ---
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

echo "== [1/8] Go module tidy =="
(cd "$ROOT/native" && go mod tidy)

echo "== [2/8] Native libkuncungwarp.so (android/arm64) =="
(cd "$ROOT/native" && \
  CGO_ENABLED=1 GOOS=android GOARCH=arm64 \
  CC="$NDK/bin/aarch64-linux-android21-clang" \
  go build -buildmode=c-shared -ldflags "-s -w -checklinkname=0" -o "$OUT/libkuncungwarp.so" .)
ls -la "$OUT/libkuncungwarp.so"

echo "== [3/8] aapt2 compile res =="
rm -f "$OUT/res.zip"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"

echo "== [4/8] aapt2 link (manifest + resources + assets + R.java) =="
rm -f "$OUT/base.apk"
rm -rf "$OUT/gen"
mkdir -p "$OUT/gen"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$PLATFORM" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --min-sdk-version 21 --target-sdk-version 33 \
  --version-code 6 --version-name "1.5" \
  --auto-add-overlay \
  -R "$OUT/res.zip" \
  -A "$ROOT/app/src/main/assets" \
  --java "$OUT/gen"

echo "== [5/8] javac =="
rm -rf "$OUT/classes"
mkdir -p "$OUT/classes"
find "$ROOT/app/src/main/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== [6/8] d8 -> classes.dex =="
rm -rf "$OUT/dex" "$OUT/classes.jar"
mkdir -p "$OUT/dex"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --release --lib "$PLATFORM" --min-api 21 \
  --output "$OUT/dex" "$OUT/classes.jar"

echo "== [7/8] Susun APK (dex + native lib) =="
cp "$OUT/base.apk" "$OUT/app-unsigned.apk"
mkdir -p "$OUT/lib/arm64-v8a"
cp "$OUT/libkuncungwarp.so" "$OUT/lib/arm64-v8a/"
python3 - "$OUT" <<'PYEOF'
import sys, zipfile, os
out = sys.argv[1]
apk = os.path.join(out, "app-unsigned.apk")
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(os.path.join(out, "dex", "classes.dex"), "classes.dex")
    z.write(os.path.join(out, "lib", "arm64-v8a", "libkuncungwarp.so"),
            "lib/arm64-v8a/libkuncungwarp.so")
print("added classes.dex + lib/arm64-v8a/libkuncungwarp.so")
PYEOF
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"

echo "== [8/8] Sign =="
KS="$ROOT/kuncung.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias kuncung \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass kuncung123 -keypass kuncung123 \
    -dname "CN=Kuncung Warp, O=Personal" >/dev/null 2>&1
fi
rm -f "$OUT/KuncungWarp.apk"
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:kuncung123 --key-pass pass:kuncung123 \
  --out "$OUT/KuncungWarp.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT/KuncungWarp.apk" | head -5

echo
echo "DONE: $OUT/KuncungWarp.apk"
ls -la "$OUT/KuncungWarp.apk"
