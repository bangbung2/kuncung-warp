# Setup build native-lite (sekali jalan)

Engine lite memakai **warpmux** (Apache-2.0) + **BoringSSL** + **nghttp2**.
Modifikasi kecil terhadap warpmux ada di `warpmux-changes.patch`.

```bash
# 1) clone warpmux (di luar repo, mis. /home/user/warpmux)
git clone https://github.com/onmux/warpmux.git ../warpmux
cd ../warpmux && git apply ../kuncung-warp/native-lite/warpmux-changes.patch && cd -

# 2) dependensi
git clone --depth 1 https://github.com/google/boringssl \
    ../warpmux/third_party/boringssl          # tag sesuai THIRD_PARTY.md
git clone --depth 1 https://github.com/nghttp2/nghttp2 \
    ../warpmux/third_party/nghttp2
cd ../warpmux/third_party/nghttp2 && git apply ../../../../kuncung-warp/native-lite/nghttp2-changes.patch && cd -

# 3) BoringSSL host (uji Linux) + android (APK)
cmake -S ../warpmux/third_party/boringssl -B ../warpmux/third_party/boringssl/build \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
cmake --build ../warpmux/third_party/boringssl/build --target ssl crypto -j$(nproc)

cmake -S ../warpmux/third_party/boringssl -B ../warpmux/third_party/boringssl/build-android \
      -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-21 \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
cmake --build ../warpmux/third_party/boringssl/build-android --target ssl crypto -j$(nproc)

# 4) uji host (warp=on?) lalu build APK
make -C native-lite host && ./native-lite/host_test ../warptest/config.json
./build-lite.sh          # → build/KuncungWarp-lite.apk
```

Catatan patch: hook `kw_socket_hook` (protect Android), `wm_masque_h2_peer_spki`
(pinning), rename `SSL_get1_peer_certificate` → `SSL_get_peer_certificate`,
cast `memchr` di sfparse.c (clang).
