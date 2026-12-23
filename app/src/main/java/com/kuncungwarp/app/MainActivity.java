package com.kuncungwarp.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.TrafficStats;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;

import java.util.Locale;

/**
 * Layar utama: logo, status, tombol hubungkan/putuskan, IP keluar,
 * monitor rx/tx + waktu terhubung. Juga auto-reconnect bila VPN mati
 * dibunuh sistem (vpn_wanted), aplikasi menyambungkan ulang saat dibuka.
 */
public class MainActivity extends Activity {
    private static final int REQ_PREPARE = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView statusView;
    private TextView ipView;
    private TextView tvUptime;
    private TextView tvStats;
    private Button toggle;
    private long lastNotifAsk = 0;
    private long lastAutoStart = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        statusView = (TextView) findViewById(R.id.status);
        ipView = (TextView) findViewById(R.id.ip);
        tvUptime = (TextView) findViewById(R.id.tv_uptime);
        tvStats = (TextView) findViewById(R.id.tv_stats);
        toggle = (Button) findViewById(R.id.toggle);
        toggle.setOnClickListener(v -> onToggle());
        findViewById(R.id.settings).setOnClickListener(
                v -> startActivity(new Intent(this, SettingsActivity.class)));

        maybeAskNotif(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(poller);
        maybeAskNotif(false);
    }

    @Override
    protected void onPause() {
        super.onPause(); // WAJIB — tanpa ini SuperNotCalledException & app crash
        handler.removeCallbacks(poller);
    }

    /**
     * Android 13+: notifikasi mati secara default. Tanpa izin ini, notifikasi
     * foreground service tidak terlihat dan HP agresif mudah mematikan VPN.
     */
    private void maybeAskNotif(boolean force) {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        String perm = android.Manifest.permission.POST_NOTIFICATIONS;
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (!force && SystemClock.elapsedRealtime() - lastNotifAsk < 30000) {
            return;
        }
        if (force || shouldShowRequestPermissionRationale(perm)) {
            lastNotifAsk = SystemClock.elapsedRealtime();
            requestPermissions(new String[]{perm}, REQ_NOTIF);
        }
    }

    private void refresh() {
        boolean running = WarpVpnService.isRunning();
        SharedPreferences sp = getSharedPreferences("kuncung", MODE_PRIVATE);
        boolean wanted = sp.getBoolean("vpn_wanted", false);

        // VPN seharusnya nyala tapi service mati (dibunuh sistem) -> nyalakan lagi
        if (!running && wanted
                && SystemClock.elapsedRealtime() - lastAutoStart > 8000) {
            lastAutoStart = SystemClock.elapsedRealtime();
            startVpnService();
        }

        if (running) {
            statusView.setText("Terhubung");
            toggle.setText("Putuskan");

            // Monitor: waktu terhubung
            long connectAt = sp.getLong("connect_at", 0);
            long uptime = connectAt > 0 ? System.currentTimeMillis() - connectAt : 0;
            tvUptime.setText("Terhubung: " + fmtDuration(uptime));

            // Monitor: rx/tx sejak terhubung (trafik UID aplikasi = trafik tunnel)
            int uid = android.os.Process.myUid();
            long rx = TrafficStats.getUidRxBytes(uid) - sp.getLong("rx0", 0);
            long tx = TrafficStats.getUidTxBytes(uid) - sp.getLong("tx0", 0);
            tvStats.setText("↓ " + fmtBytes(rx) + "    ↑ " + fmtBytes(tx));

            if (WarpVpnService.isWarmDone()) {
                String ip = WarpVpnService.getExitIp();
                ipView.setText(ip.isEmpty()
                        ? (WarpVpnService.isLiteMode()
                                ? "WARP aktif (tunnel teruji)"
                                : "Gagal cek IP")
                        : "IP: " + ip + "  |  WARP aktif");
            } else {
                ipView.setText("Memeriksa IP...");
            }
        } else {
            String err = WarpVpnService.getLastError();
            statusView.setText(err != null && !err.isEmpty() ? "Gagal: " + err : "Terputus");
            toggle.setText("Hubungkan");
            ipView.setText("");
            tvUptime.setText("");
            tvStats.setText("");
        }
    }

    private static String fmtDuration(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        return String.format(Locale.US, "%d:%02d:%02d", h, m, sec);
    }

    private static String fmtBytes(long b) {
        if (b < 1024) {
            return b + " B";
        }
        double kb = b / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private void onToggle() {
        if (WarpVpnService.isRunning()) {
            Intent i = new Intent(this, WarpVpnService.class);
            i.setAction(WarpVpnService.ACTION_STOP);
            startService(i);
        } else {
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                startActivityForResult(prep, REQ_PREPARE);
            } else {
                startVpnService();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PREPARE && resultCode == RESULT_OK) {
            startVpnService();
        }
    }

    private void startVpnService() {
        Intent i = new Intent(this, WarpVpnService.class);
        i.setAction(WarpVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }
}
