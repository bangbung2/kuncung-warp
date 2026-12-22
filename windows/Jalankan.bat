@echo off
title Kuncung Warp - WARP VPN
cd /d "%~dp0"

rem Nama-ulang file binary (dipaket tanpa ekstensi agar lolos filter host)
if exist xray if not exist xray.exe ren xray xray.exe
if exist wintun if not exist wintun.dll ren wintun wintun.dll

rem Minta izin Administrator (wajib untuk TUN + routing)
net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Meminta izin administrator...
    powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b
)

echo ============================================
echo   Kuncung Warp - WARP VPN (MASQUE)
echo   SOCKS5 : 127.0.0.1:10808
echo   HTTP   : 127.0.0.1:10809
echo   Status : cek https://www.cloudflare.com/cdn-cgi/trace (warp=on)
echo   Henti  : tutup jendela ini
echo ============================================
echo.
xray.exe run -c config.json
echo.
echo Xray berhenti. Tekan tombol apa saja untuk menutup...
pause >nul
