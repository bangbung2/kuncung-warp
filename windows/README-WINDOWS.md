# Kuncung Warp untuk Windows

VPN WARP (MASQUE) untuk Windows — engine Xray-core + TUN (wintun).

## Isi paket

| File | Fungsi |
|---|---|
| `xray` | Engine Xray-core (otomatis jadi `xray.exe` saat pertama dijalankan) |
| `wintun` | Driver TUN untuk Windows (otomatis jadi `wintun.dll`) |
| `config.json` | Config: TUN (routing otomatis) + SOCKS5 `:10808` + HTTP `:10809` |
| `Jalankan` | Launcher — rename dulu (lihat di bawah) |

## Cara pakai

1. Ekstrak semua file ke satu folder (mis. `C:\KuncungWarp`)
2. **Rename `Jalankan` → `Jalankan.cmd`** (klik kanan → Rename; tambahkan `.cmd` di belakangnya)
3. **Klik kanan `Jalankan.cmd` → Run as administrator** (atau klik 2x — muncul prompt UAC)
   - Saat pertama jalan, `xray` & `wintun` otomatis dinamai ulang jadi `xray.exe` & `wintun.dll`
4. Selesai — semua trafik Windows masuk tunnel WARP (logo jaringan jadi globe/terproksi)

Verifikasi: buka `https://www.cloudflare.com/cdn-cgi/trace` di browser — harus `warp=on`.

## Detail

- **Routing**: `0.0.0.0/0` + `::/0` masuk TUN otomatis (fitur `autoSystemRoutingTable`)
- **Anti-loop**: socket keluar ke server WARP diikat ke interface fisik otomatis (`autoOutboundsInterface`) — tidak perlu pengaturan manual
- **LAN & DNS router**: alamat privat (192.168.x/10.x/172.16.x, DNS ke router) diarahkan `direct` — printer/admin router tetap jalan
- **Proxy**: aplikasi yang mendukung proxy bisa dikonfigurasi ke `127.0.0.1:10808` (SOCKS5) / `10809` (HTTP)
- **Henti**: tutup jendela hitam xray → adapter TUN & route dilepas otomatis
- Ganti akun/SNI: edit `config.json` (field `privateKey`, `address`, `serverName`)

## Catatan

- Butuh Windows 10/11 64-bit
- Beberapa aplikasi (game/VPN lain) mungkin bentrok dengan TUN — hentikan dulu
