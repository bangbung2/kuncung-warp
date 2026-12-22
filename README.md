# Kuncung Warp

Aplikasi VPN **WARP super ringan** untuk Android — engine Xray-core (protokol MASQUE) + `VpnService`, dibangun tanpa Gradle (build pipeline langsung: aapt2 → javac → d8 → apksigner).

## Fitur

- 🔌 Satu ketukan terhubung ke Cloudflare WARP (MASQUE), DNS `1.1.1.1` ikut ke dalam tunnel (anti-bocor)
- 🧦 SOCKS5 `127.0.0.1:10808` & HTTP proxy `127.0.0.1:10809`
- 📊 Monitor **waktu terhubung** + **rx/tx** sejak tersambung
- 👤 **Buat akun WARP baru** (registrasi via API Cloudflare), **import** & **export** akun, ganti **SNI**, license WARP+ opsional
- 🔁 Auto-reconnect, notifikasi foreground, anti-kill (izin background), tombol kembali
- 🎨 Logo & UI gelap, tanpa dependensi pihak ketiga (murni framework Android)

## Build

Prasyarat: Go 1.27+, Android SDK (build-tools 34, platform 34), NDK r27, JDK 21.

```bash
./build.sh
```

Output: `build/KuncungWarp.apk` (arm64-v8a, minSdk 21 / Android 5.0).

## Install

Unduh APK dari halaman **Releases**, install di HP (izinkan "sumber tidak dikenal"), lalu:

1. Izinkan **notifikasi** saat diminta (wajib agar VPN tidak mudah dimatikan sistem)
2. Pengaturan → **Izinkan Background (Anti-Kill)** → "Tanpa pembatasan"
3. Tap **Hubungkan** → izin VPN → selesai

## Struktur

```
native/          Go c-shared (Xray-core + JNI glue + protect socket)
app/src/main/    Android: VpnService, UI, assets/config.json (bawaan WARP)
build.sh         Pipeline build tanpa Gradle
```

## Lisensi

Personal use.
