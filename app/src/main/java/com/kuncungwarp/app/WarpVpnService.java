package com.kuncungwarp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.Scanner;

/**
 * Service VPN: establish TUN -> serahkan fd ke Xray-core (MASQUE WARP).
 * Socket fisik ke server dilindungi lewat protectFd() (dipanggil dari JNI)
 * supaya tidak loop masuk ke TUN sendiri.
 *
 * Setelah start, thread warm-up menembak trace Cloudflare lewat proxy lokal
 * dengan beberapa percobaan: tunnel MASQUE yang establish-nya gagal sesaat
 * (mis. server menolak handshake saat reconnect cepat) akan pulih sendiri.
 */
public class WarpVpnService extends VpnService {
    public static final String ACTION_START = "com.kuncungwarp.app.action.START";
    public static final String ACTION_STOP = "com.kuncungwarp.app.action.STOP";

    private static final String CHANNEL_ID = "kuncung_warp";
    private static final int NOTIF_ID = 42;

    private static volatile boolean sRunning = false;
    private static volatile WarpVpnService sInstance = null;
    private static volatile String sLastError = "";
    private static volatile String sExitIp = "";
    private static volatile boolean sWarmDone = false;
    private static volatile boolean sLite = false; /* engine tanpa proxy lokal */
    private static volatile int sGen = 0;

    private ParcelFileDescriptor mTun = null;
    private PowerManager.WakeLock mWakeLock = null;
    private boolean mUserStopped = false;

    public static boolean isRunning() {
        return sRunning;
    }

    public static String getLastError() {
        return sLastError;
    }

    /** IP keluar hasil warm-up; "" bila belum diketahui. */
    public static String getExitIp() {
        return sExitIp;
    }

    public static boolean isWarmDone() {
        return sWarmDone;
    }

    public static boolean isLiteMode() {
        return sLite;
    }

    /** Dipanggil dari kode native (JNI) untuk mengecualikan fd dari VPN. */
    public static boolean protectFd(int fd) {
        WarpVpnService s = sInstance;
        try {
            return s != null && s.protect(fd);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Kuncung Warp", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopVpn();
            return START_NOT_STICKY;
        }
        startVpn();
        return START_STICKY;
    }

    private void startVpn() {
        if (sRunning) {
            return;
        }
        sLastError = "";
        // startForeground dipanggil dulu (wajib dalam 5 detik setelah
        // startForegroundService), baru proses berikutnya.
        startForeground(NOTIF_ID, buildNotification("Menghubungkan..."));
        ParcelFileDescriptor tun = null;
        try {
            Builder b = new Builder();
            b.setSession("Kuncung Warp");
            b.setMtu(1500);
            b.addAddress("10.8.0.1", 32);
            b.addAddress("fd42::1", 128);
            b.addRoute("0.0.0.0", 0);
            b.addRoute("::", 0);
            b.addDnsServer("1.1.1.1");
            b.addDnsServer("2606:4700:4700::1111");
            tun = b.establish();
            if (tun == null) {
                throw new IllegalStateException("establish() gagal (izin VPN dicabut?)");
            }
            String cfg = buildConfig();
            int rc = XrayCore.nativeStart(cfg, tun.getFd());
            if (rc != 0) {
                throw new IllegalStateException(
                        "Xray gagal start (rc=" + rc + "): " + XrayCore.nativeLastError());
            }
            mTun = tun;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kuncungwarp:tunnel");
                mWakeLock.setReferenceCounted(false);
                mWakeLock.acquire();
            }
            sExitIp = "";
            sWarmDone = false;
            sLite = false;
            mUserStopped = false;
            sRunning = true;
            // Notifikasi via startForeground (lebih aman dari nm.notify),
            // tandai vpn_wanted (auto-reconnect), catat waktu + baseline rx/tx.
            startForeground(NOTIF_ID, buildNotification("Terhubung ke WARP"));
            android.content.SharedPreferences.Editor med =
                    getSharedPreferences("kuncung", MODE_PRIVATE).edit();
            med.putBoolean("vpn_wanted", true);
            med.putLong("connect_at", System.currentTimeMillis());
            int uid = android.os.Process.myUid();
            med.putLong("rx0", android.net.TrafficStats.getUidRxBytes(uid));
            med.putLong("tx0", android.net.TrafficStats.getUidTxBytes(uid));
            med.apply();
            startWarmup(++sGen);
        } catch (Throwable e) {
            sLastError = String.valueOf(e.getMessage());
            if (tun != null) {
                try {
                    tun.close();
                } catch (Throwable ignored) {
                }
            }
            try {
                XrayCore.nativeStop();
            } catch (Throwable ignored) {
            }
            releaseWakeLock();
            stopForeground(true);
            stopSelf();
        }
    }

    /**
     * Probe trace lewat proxy lokal, maks 5 percobaan tiap 2 detik.
     * Mengisi sExitIp / sWarmDone; dibatalkan bila VPN berhenti (gen beda).
     */
    private void startWarmup(final int gen) {
        boolean hasProxy;
        try {
            hasProxy = XrayCore.nativeHasProxy() != 0;
        } catch (UnsatisfiedLinkError e) {
            hasProxy = true; /* build penuh (Xray): selalu ada proxy :10809 */
        }
        if (!hasProxy) {
            /* Engine lite: nativeStart sukses = handshake + tunnel terbukti;
             * tidak ada proxy lokal untuk cek IP → langsung selesai. */
            sLite = true;
            sExitIp = "";
            sWarmDone = true;
            return;
        }
        new Thread(() -> {
            for (int attempt = 0; attempt < 5; attempt++) {
                if (gen != sGen || !sRunning) {
                    return;
                }
                try {
                    Proxy proxy = new Proxy(Proxy.Type.HTTP,
                            new InetSocketAddress("127.0.0.1", 10809));
                    URL url = new URL("http://www.cloudflare.com/cdn-cgi/trace");
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection(proxy);
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(6000);
                    String ip = "";
                    Scanner sc = new Scanner(conn.getInputStream(), "UTF-8");
                    while (sc.hasNextLine()) {
                        String line = sc.nextLine();
                        if (line.startsWith("ip=")) {
                            ip = line.substring(3);
                        }
                    }
                    sc.close();
                    conn.disconnect();
                    if (!ip.isEmpty()) {
                        if (gen == sGen) {
                            sExitIp = ip;
                            sWarmDone = true;
                        }
                        return;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (gen == sGen) {
                sWarmDone = true;
            }
        }, "warmup").start();
    }

    private void stopVpn() {
        mUserStopped = true;
        getSharedPreferences("kuncung", MODE_PRIVATE).edit()
                .putBoolean("vpn_wanted", false).apply();
        sGen++; // batalkan warm-up yang mungkin masih jalan
        try {
            XrayCore.nativeStop();
        } catch (Throwable ignored) {
        }
        if (mTun != null) {
            try {
                mTun.close();
            } catch (Throwable ignored) {
            }
            mTun = null;
        }
        releaseWakeLock();
        sRunning = false;
        stopForeground(true);
        stopSelf();
    }

    private void releaseWakeLock() {
        if (mWakeLock != null) {
            try {
                mWakeLock.release();
            } catch (Throwable ignored) {
            }
            mWakeLock = null;
        }
    }

    /**
     * Task ditutup pengguna (swipe dari recents): VPN tidak boleh berhenti.
     * Beberapa perangkat menghancurkan service saat task ditutup — pertahankan
     * foreground, lalu self-heal kalau ternyata service mati dalam 3 detik.
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try {
            if (sRunning && !mUserStopped) {
                startForeground(NOTIF_ID, buildNotification("Terhubung ke WARP"));
            }
        } catch (Throwable ignored) {
        }
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            try {
                if (!sRunning && !mUserStopped) {
                    Intent i = new Intent(this, WarpVpnService.class);
                    i.setAction(ACTION_START);
                    if (Build.VERSION.SDK_INT >= 26) {
                        startForegroundService(i);
                    } else {
                        startService(i);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, 3000);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onRevoke() {
        super.onRevoke();
        sLastError = "Izin VPN dicabut sistem";
        stopVpn();
    }

    @Override
    public void onDestroy() {
        boolean needRestart = sRunning && !mUserStopped;
        sGen++;
        try {
            XrayCore.nativeStop();
        } catch (Throwable ignored) {
        }
        if (mTun != null) {
            try {
                mTun.close();
            } catch (Throwable ignored) {
            }
            mTun = null;
        }
        releaseWakeLock();
        sRunning = false;
        sInstance = null;
        super.onDestroy();
        if (needRestart) {
            scheduleRestart();
        }
    }

    /**
     * Service dihancurkan sistem/perangkat padahal VPN harus tetap jalan
     * (bukan karena pengguna menekan Putuskan) — nyalakan lagi lewat alarm.
     */
    private void scheduleRestart() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(this, WarpVpnService.class);
            i.setAction(ACTION_START);
            int flags = 0;
            if (Build.VERSION.SDK_INT >= 23) {
                flags = PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi;
            if (Build.VERSION.SDK_INT >= 26) {
                pi = PendingIntent.getForegroundService(this, 77, i, flags);
            } else {
                pi = PendingIntent.getService(this, 77, i, flags);
            }
            am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 1500, pi);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Config dari assets, lalu ditimpa preferensi pengguna:
     * private key (akun WARP), alamat tunnel, dan SNI.
     * Kolom kosong = tetap memakai bawaan.
     */
    private String buildConfig() throws Exception {
        String cfg = readAssetConfig();
        SharedPreferences sp = getSharedPreferences("kuncung", MODE_PRIVATE);
        String key = sp.getString("warp_key", "").replaceAll("\\s", "");
        String addr = sp.getString("warp_addr", "");
        String sni = sp.getString("warp_sni", "").trim();
        String pub = sp.getString("warp_pubkey", "").trim();
        if (key.isEmpty() && addr.isEmpty() && sni.isEmpty() && pub.isEmpty()) {
            return cfg;
        }
        org.json.JSONObject root = new org.json.JSONObject(cfg);
        org.json.JSONArray outbounds = root.getJSONArray("outbounds");
        for (int i = 0; i < outbounds.length(); i++) {
            org.json.JSONObject ob = outbounds.getJSONObject(i);
            if (!"warp-masque".equals(ob.optString("tag"))) {
                continue;
            }
            org.json.JSONObject ss = ob.getJSONObject("streamSettings");
            if (!key.isEmpty() || !addr.isEmpty() || !pub.isEmpty()) {
                org.json.JSONObject warp =
                        ss.getJSONObject("masqueSettings").getJSONObject("warp");
                if (!key.isEmpty()) {
                    warp.put("privateKey", key);
                }
                if (!pub.isEmpty()) {
                    warp.put("publicKey", pub);
                }
                if (!addr.isEmpty()) {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    for (String a : addr.split("[,\\s]+")) {
                        if (!a.isEmpty()) {
                            arr.put(a);
                        }
                    }
                    if (arr.length() > 0) {
                        warp.put("address", arr);
                    }
                }
            }
            if (!sni.isEmpty()) {
                ss.getJSONObject("tlsSettings").put("serverName", sni);
            }
        }
        return root.toString();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = 0;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags = android.app.PendingIntent.FLAG_IMMUTABLE;
        }
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 0, open, piFlags);
        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            nb = new Notification.Builder(this, CHANNEL_ID);
        } else {
            nb = new Notification.Builder(this);
        }
        return nb.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Kuncung Warp")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private String readAssetConfig() throws Exception {
        try (InputStream in = getAssets().open("config.json")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toString("UTF-8");
        }
    }
}
