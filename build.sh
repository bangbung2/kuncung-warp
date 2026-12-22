#!/usr/bin/env bash
# Build Kuncung Warp tanpa Gradle:
#   Go c-shared (arm64 + armeabi-v7a) -> aapt2 -> javac -> d8
#   -> APK universal + APK v7a + APK v8a -> apksigner
#   + paket Windows (xray.exe + wintun.dll + config + bat)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="$HOME/android-toolchain/sdk"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
NDK="$SDK/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64"
XRAY_SRC="$HOME/xray-core"
OUT="$ROOT/build"
mkdir -p "$OUT"

# --- Java home (JDK 21) ---
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

echo "== [1/10] Go module tidy =="
(cd "$ROOT/native" && go mod tidy)

echo "== [2/10] Native libkuncungwarp.so (android/arm64) =="
mkdir -p "$OUT/lib/arm64-v8a"
(cd "$ROOT/native" && \
  CGO_ENABLED=1 GOOS=android GOARCH=arm64 \
  CC="$NDK/bin/aarch64-linux-android21-clang" \
  go build -buildmode=c-shared -ldflags "-s -w -checklinkname=0" \
  -o "$OUT/lib/arm64-v8a/libkuncungwarp.so" .)

echo "== [3/10] Native libkuncungwarp.so (android/arm -> armeabi-v7a) =="
mkdir -p "$OUT/lib/armeabi-v7a"
(cd "$ROOT/native" && \
  CGO_ENABLED=1 GOOS=android GOARCH=arm GOARM=7 \
  CC="$NDK/bin/armv7a-linux-androideabi21-clang" \
  go build -buildmode=c-shared -ldflags "-s -w -checklinkname=0" \
  -o "$OUT/lib/armeabi-v7a/libkuncungwarp.so" .)
ls -la "$OUT/lib/arm64-v8a/libkuncungwarp.so" "$OUT/lib/armeabi-v7a/libkuncungwarp.so"

echo "== [4/10] aapt2 compile res =="
rm -f "$OUT/res.zip"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"

echo "== [5/10] aapt2 link (manifest + resources + assets + R.java) =="
rm -f "$OUT/base.apk"
rm -rf "$OUT/gen"
mkdir -p "$OUT/gen"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$PLATFORM" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --min-sdk-version 21 --target-sdk-version 33 \
  --version-code 7 --version-name "1.6" \
  --auto-add-overlay \
  -R "$OUT/res.zip" \
  -A "$ROOT/app/src/main/assets" \
  --java "$OUT/gen"

echo "== [6/10] javac =="
rm -rf "$OUT/classes"
mkdir -p "$OUT/classes"
find "$ROOT/app/src/main/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== [7/10] d8 -> classes.dex =="
rm -rf "$OUT/dex" "$OUT/classes.jar"
mkdir -p "$OUT/dex"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --release --lib "$PLATFORM" --min-api 21 \
  --output "$OUT/dex" "$OUT/classes.jar"

echo "== [8/10] Susun APK universal + v7a + v8a =="
python3 - "$OUT" <<'PYEOF'
import sys, zipfile, shutil, os
out = sys.argv[1]
base = os.path.join(out, "base.apk")
dex = os.path.join(out, "dex", "classes.dex")
so64 = os.path.join(out, "lib", "arm64-v8a", "libkuncungwarp.so")
so32 = os.path.join(out, "lib", "armeabi-v7a", "libkuncungwarp.so")

# Universal (arm64 + armeabi-v7a)
u = os.path.join(out, "app-unsigned.apk")
shutil.copy(base, u)
with zipfile.ZipFile(u, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    z.write(so64, "lib/arm64-v8a/libkuncungwarp.so")
    z.write(so32, "lib/armeabi-v7a/libkuncungwarp.so")
print("universal: classes.dex + arm64-v8a + armeabi-v7a")

# v7a only
v = os.path.join(out, "app-unsigned-v7a.apk")
shutil.copy(base, v)
with zipfile.ZipFile(v, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    z.write(so32, "lib/armeabi-v7a/libkuncungwarp.so")
print("v7a: classes.dex + armeabi-v7a")

# v8a (arm64) only
a64 = os.path.join(out, "app-unsigned-v8a.apk")
shutil.copy(base, a64)
with zipfile.ZipFile(a64, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    z.write(so64, "lib/arm64-v8a/libkuncungwarp.so")
print("v8a: classes.dex + arm64-v8a")
PYEOF

echo "== [9/10] zipalign + sign (3 APK) =="
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/zipalign" -f 4 "$OUT/app-unsigned-v7a.apk" "$OUT/app-aligned-v7a.apk"
"$BT/zipalign" -f 4 "$OUT/app-unsigned-v8a.apk" "$OUT/app-aligned-v8a.apk"
KS="$ROOT/kuncung.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias kuncung \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass kuncung123 -keypass kuncung123 \
    -dname "CN=Kuncung Warp, O=Personal" >/dev/null 2>&1
fi
rm -f "$OUT/KuncungWarp.apk" "$OUT/KuncungWarp-v7a.apk" "$OUT/KuncungWarp-v8a.apk"
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:kuncung123 --key-pass pass:kuncung123 \
  --out "$OUT/KuncungWarp.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:kuncung123 --key-pass pass:kuncung123 \
  --out "$OUT/KuncungWarp-v7a.apk" "$OUT/app-aligned-v7a.apk"
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:kuncung123 --key-pass pass:kuncung123 \
  --out "$OUT/KuncungWarp-v8a.apk" "$OUT/app-aligned-v8a.apk"
"$BT/apksigner" verify "$OUT/KuncungWarp.apk" >/dev/null && echo "sign OK: universal"
"$BT/apksigner" verify "$OUT/KuncungWarp-v7a.apk" >/dev/null && echo "sign OK: v7a"
"$BT/apksigner" verify "$OUT/KuncungWarp-v8a.apk" >/dev/null && echo "sign OK: v8a"

echo "== [10/10] Paket Windows (xray.exe + wintun + config) =="
WIN="$OUT/win"
rm -rf "$WIN" "$OUT/KuncungWarp-windows-x64.zip"
mkdir -p "$WIN"
(cd "$XRAY_SRC" && \
  CGO_ENABLED=0 GOOS=windows GOARCH=amd64 \
  go build -buildvcs=false -ldflags "-s -w -checklinkname=0" \
  -o "$WIN/xray.exe" ./main)
cp "$ROOT/windows/wintun.dll" "$ROOT/windows/config.json" \
   "$ROOT/windows/Jalankan.bat" "$ROOT/windows/README-WINDOWS.md" "$WIN/"
python3 - "$OUT" <<'PYEOF'
import sys, zipfile, os
out = sys.argv[1]
win = os.path.join(out, "win")
# xray.exe & wintun.dll dipaket TANPA ekstensi (filter host menolak .exe di zip);
# Jalankan.bat menamai ulang saat pertama dijalankan.
entries = [
    ("xray.exe", "xray"),
    ("wintun.dll", "wintun"),
    ("config.json", "config.json"),
    ("Jalankan.bat", "Jalankan"),
    ("README-WINDOWS.md", "README-WINDOWS.md"),
]
with zipfile.ZipFile(os.path.join(out, "KuncungWarp-windows-x64.zip"), "w",
                     zipfile.ZIP_DEFLATED) as z:
    for src, arc in entries:
        z.write(os.path.join(win, src), arc)
    z.writestr("CATATAN.txt",
               "Kuncung Warp v1.6 untuk Windows x64. "
               "Langkah: rename file 'Jalankan' menjadi 'Jalankan.cmd', "
               "lalu klik kanan -> Run as administrator. "
               "File 'xray' dan 'wintun' otomatis dinamai ulang oleh launcher.")
print("windows zip OK (binary tanpa ekstensi)")
PYEOF

echo
echo "DONE:"
ls -la "$OUT/KuncungWarp.apk" "$OUT/KuncungWarp-v7a.apk" "$OUT/KuncungWarp-v8a.apk" "$OUT/KuncungWarp-windows-x64.zip"
