package com.kuncungwarp.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Base64;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/**
 * Pengaturan: akun WARP (private key + alamat + pub key endpoint), SNI,
 * buat akun baru via API Cloudflare, export akun, dan pintasan anti-kill.
 */
public class SettingsActivity extends Activity {
    private static final String REG_API = "https://api.cloudflareclient.com/v0a4471/reg";

    private EditText etKey;
    private EditText etAddr;
    private EditText etSni;
    private EditText etPub;
    private EditText etLicense;
    private TextView tvStatus;
    private SharedPreferences sp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        etKey = (EditText) findViewById(R.id.et_key);
        etAddr = (EditText) findViewById(R.id.et_addr);
        etSni = (EditText) findViewById(R.id.et_sni);
        etPub = (EditText) findViewById(R.id.et_pub);
        etLicense = (EditText) findViewById(R.id.et_license);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        sp = getSharedPreferences("kuncung", MODE_PRIVATE);

        etKey.setText(sp.getString("warp_key", ""));
        etAddr.setText(sp.getString("warp_addr", ""));
        etSni.setText(sp.getString("warp_sni", ""));
        etPub.setText(sp.getString("warp_pubkey", ""));

        ((Button) findViewById(R.id.btn_back)).setOnClickListener(v -> finish());
        ((Button) findViewById(R.id.btn_save)).setOnClickListener(v -> save());
        ((Button) findViewById(R.id.btn_reset)).setOnClickListener(v -> reset());
        ((Button) findViewById(R.id.btn_create)).setOnClickListener(v -> createAccount());
        ((Button) findViewById(R.id.btn_import)).setOnClickListener(v -> importAccount());
        ((Button) findViewById(R.id.btn_export)).setOnClickListener(v -> exportAccount());
        ((Button) findViewById(R.id.btn_notif)).setOnClickListener(v -> notificationSettings());
        ((Button) findViewById(R.id.btn_battery)).setOnClickListener(v -> batterySettings());
    }

    private void storePrefs() {
        sp.edit()
                .putString("warp_key", etKey.getText().toString().trim())
                .putString("warp_addr", etAddr.getText().toString().trim())
                .putString("warp_sni", etSni.getText().toString().trim())
                .putString("warp_pubkey", etPub.getText().toString().trim())
                .apply();
    }

    private void save() {
        storePrefs();
        Toast.makeText(this, "Tersimpan", Toast.LENGTH_SHORT).show();
        applyIfRunning();
        finish();
    }

    private void reset() {
        sp.edit()
                .putString("warp_key", "")
                .putString("warp_addr", "")
                .putString("warp_sni", "")
                .putString("warp_pubkey", "")
                .putString("warp_id", "")
                .putString("warp_token", "")
                .apply();
        etKey.setText("");
        etAddr.setText("");
        etSni.setText("");
        etPub.setText("");
        Toast.makeText(this, "Kembali ke bawaan", Toast.LENGTH_SHORT).show();
        applyIfRunning();
    }

    /** Kalau VPN jalan: putus lalu sambung ulang dengan config baru. */
    private void applyIfRunning() {
        if (!WarpVpnService.isRunning()) {
            return;
        }
        Intent stop = new Intent(this, WarpVpnService.class);
        stop.setAction(WarpVpnService.ACTION_STOP);
        startService(stop);
        new Handler(getMainLooper()).postDelayed(() -> {
            Intent start = new Intent(this, WarpVpnService.class);
            start.setAction(WarpVpnService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(start);
            } else {
                startService(start);
            }
        }, 900);
    }

    // ------------------------------------------------------------------
    // Buat akun WARP baru (API Cloudflare, urutan sama seperti skrip JS)
    // ------------------------------------------------------------------

    private void createAccount() {
        final String license = etLicense.getText().toString().trim();
        tvStatus.setText("Mendaftar ke Cloudflare...");
        new Thread(() -> {
            try {
                JSONObject result = registerWarp(license);
                final String priv = result.getString("private_key");
                final String addr = result.getString("address");
                final String pub = result.getString("endpoint_pub_key");
                final String id = result.getString("id");
                final String token = result.getString("access_token");
                final String warning = result.optString("warning", "");
                runOnUiThread(() -> {
                    etKey.setText(priv);
                    etAddr.setText(addr);
                    etPub.setText(pub);
                    sp.edit()
                            .putString("warp_key", priv)
                            .putString("warp_addr", addr)
                            .putString("warp_pubkey", pub)
                            .putString("warp_id", id)
                            .putString("warp_token", token)
                            .apply();
                    tvStatus.setText(warning.isEmpty() ? "Akun dibuat & tersimpan ✓" : warning);
                    Toast.makeText(this, "Akun WARP baru dibuat", Toast.LENGTH_SHORT).show();
                    applyIfRunning();
                });
            } catch (final Exception e) {
                runOnUiThread(() ->
                        tvStatus.setText("Gagal: " + e.getMessage()));
            }
        }, "create-account").start();
    }

    private JSONObject registerWarp(String license) throws Exception {
        // 1) registrasi awal (placeholder curve25519)
        byte[] rnd = new byte[32];
        new SecureRandom().nextBytes(rnd);
        JSONObject body = new JSONObject();
        body.put("key", Base64.encodeToString(rnd, Base64.NO_WRAP));
        body.put("install_id", "");
        body.put("fcm_token", "");
        body.put("tos", isoNow());
        body.put("model", "PC");
        body.put("serial_number", UUID.randomUUID().toString().substring(0, 18));
        body.put("os_version", "");
        body.put("key_type", "curve25519");
        body.put("tunnel_type", "wireguard");
        body.put("locale", "en-US");
        JSONObject reg = new JSONObject(
                httpJson("POST", REG_API, body.toString(), null, null));
        final String id = reg.getString("id");
        final String token = reg.getString("token");

        // 2) keypair P-256 -> format SEC1 (MHcCAQEE...) seperti usque
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] pkcs8 = kp.getPrivate().getEncoded();
        byte[] spki = kp.getPublic().getEncoded();
        String sec1 = sec1Base64(pkcs8, spki);

        // 3) daftarkan kunci masque (secp256r1 + tunnel masque)
        JSONObject patch = new JSONObject();
        patch.put("key", Base64.encodeToString(spki, Base64.NO_WRAP));
        patch.put("key_type", "secp256r1");
        patch.put("tunnel_type", "masque");
        JSONObject dev = new JSONObject(httpJson(
                "PATCH", REG_API + "/" + id, patch.toString(), token, null));
        JSONObject cfg = dev.getJSONObject("config");
        String ipv4 = cfg.getJSONObject("interface")
                .getJSONObject("addresses").getString("v4");
        String ipv6 = cfg.getJSONObject("interface")
                .getJSONObject("addresses").getString("v6");
        String peer = cfg.getJSONArray("peers")
                .getJSONObject(0).getString("public_key");

        // 4) license WARP+ (opsional) — gagal pun akun tetap jadi
        String warning = "";
        if (license != null && !license.isEmpty()) {
            try {
                JSONObject lic = new JSONObject();
                lic.put("license", license);
                httpJson("PUT", REG_API + "/" + id + "/account",
                        lic.toString(), token, null);
            } catch (Exception e) {
                warning = "Akun jadi, tapi license gagal: " + e.getMessage();
            }
        }

        JSONObject out = new JSONObject();
        out.put("private_key", sec1);
        out.put("address", ipv4 + "/32, " + ipv6 + "/128");
        out.put("endpoint_pub_key", peer);
        out.put("id", id);
        out.put("access_token", token);
        out.put("warning", warning);
        return out;
    }

    /** Susun SEC1 ECPrivateKey (30 77 02 01 01 04 20 <d> ...) + pub x,y. */
    private static String sec1Base64(byte[] pkcs8, byte[] spki) throws Exception {
        byte[] d = null;
        for (int i = 0; i + 37 <= pkcs8.length; i++) {
            if (pkcs8[i] == 0x02 && pkcs8[i + 1] == 0x01 && pkcs8[i + 2] == 0x01
                    && pkcs8[i + 3] == 0x04 && pkcs8[i + 4] == 0x20) {
                d = Arrays.copyOfRange(pkcs8, i + 5, i + 37);
                break;
            }
        }
        if (d == null) {
            throw new Exception("gagal membaca private key");
        }
        // 64 byte terakhir SPKI = x || y (BIT STRING: 03 42 00 04 x y)
        byte[] xy = Arrays.copyOfRange(spki, spki.length - 64, spki.length);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0x30);
        o.write(0x77);
        o.write(new byte[]{0x02, 0x01, 0x01, 0x04, 0x20}, 0, 5);
        o.write(d, 0, 32);
        o.write(hex("a00a06082a8648ce3d030107"));
        o.write(new byte[]{(byte) 0xa1, 0x44, 0x03, 0x42, 0x00, 0x04}, 0, 6);
        o.write(xy, 0, 64);
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }

    private static String isoNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String httpJson(String method, String url, String body,
                                   String bearer, String jwt) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "WARP for Android");
        c.setRequestProperty("CF-Client-Version", "a-6.35-4471");
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (bearer != null && !bearer.isEmpty()) {
            c.setRequestProperty("Authorization", "Bearer " + bearer);
        }
        if (jwt != null && !jwt.isEmpty()) {
            c.setRequestProperty("CF-Access-Jwt-Assertion", jwt);
        }
        if (body != null) {
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line);
        }
        br.close();
        c.disconnect();
        String resp = sb.toString();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + ": "
                    + resp.substring(0, Math.min(200, resp.length())));
        }
        return resp;
    }

    // ------------------------------------------------------------------
    // Import akun (tempel JSON: backup kita, backup usque, atau config Xray)
    // ------------------------------------------------------------------

    private void importAccount() {
        final EditText input = new EditText(this);
        input.setHint("Tempel JSON akun di sini...");
        input.setMinLines(6);
        input.setGravity(android.view.Gravity.TOP);
        input.setTextSize(12);
        android.widget.ScrollView wrap = new android.widget.ScrollView(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, 0, pad, 0);
        wrap.addView(input);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Import Akun")
                .setView(wrap)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Import", (d, w) -> applyImport(input.getText().toString()))
                .show();
    }

    private void applyImport(String text) {
        try {
            String t = text.trim();
            if (t.isEmpty()) {
                throw new Exception("tempelan kosong");
            }
            JSONObject root = new JSONObject(t);
            String key = "";
            String addr = "";
            String pub = "";
            String sni = "";
            String id = "";
            String token = "";

            String type = root.optString("type", "");
            if ("kuncung_warp_account_backup".equals(type) && root.has("account")) {
                // Format export aplikasi ini
                JSONObject a = root.getJSONObject("account");
                key = a.optString("private_key");
                addr = a.optString("address");
                pub = a.optString("endpoint_pub_key");
                sni = a.optString("sni");
                id = a.optString("id");
                token = a.optString("access_token");
            } else if ("usque_accounts_backup".equals(type)) {
                // Format export usque / skrip JS
                JSONObject a = root.has("warp") ? root.getJSONObject("warp")
                        : root.getJSONObject("zero_trust");
                key = a.optString("private_key");
                String v4 = a.optString("ipv4");
                String v6 = a.optString("ipv6");
                if (!v4.isEmpty()) {
                    addr = v4 + "/32";
                }
                if (!v6.isEmpty()) {
                    addr = (addr.isEmpty() ? "" : addr + ", ") + v6 + "/128";
                }
                pub = a.optString("endpoint_pub_key");
                id = a.optString("id");
                token = a.optString("access_token");
            } else if (root.has("outbounds")) {
                // Config Xray JSON — ambil outbound warp-masque
                org.json.JSONArray obs = root.getJSONArray("outbounds");
                for (int i = 0; i < obs.length(); i++) {
                    JSONObject ob = obs.getJSONObject(i);
                    if (!"warp-masque".equals(ob.optString("tag"))) {
                        continue;
                    }
                    JSONObject ss = ob.getJSONObject("streamSettings");
                    JSONObject warp = ss.getJSONObject("masqueSettings")
                            .getJSONObject("warp");
                    key = warp.optString("privateKey");
                    pub = warp.optString("publicKey");
                    org.json.JSONArray addrs = warp.optJSONArray("address");
                    if (addrs != null) {
                        StringBuilder sb = new StringBuilder();
                        for (int j = 0; j < addrs.length(); j++) {
                            if (j > 0) {
                                sb.append(", ");
                            }
                            sb.append(addrs.getString(j));
                        }
                        addr = sb.toString();
                    }
                    sni = ss.getJSONObject("tlsSettings").optString("serverName", "");
                    break;
                }
            } else if (root.has("private_key")) {
                // Objek akun polos
                key = root.optString("private_key");
                addr = root.optString("address");
                pub = root.optString("endpoint_pub_key");
                sni = root.optString("sni");
                id = root.optString("id");
                token = root.optString("access_token");
            } else {
                throw new Exception("format tidak dikenali");
            }

            key = key.replaceAll("\\s", "");
            if (key.isEmpty()) {
                throw new Exception("private key tidak ditemukan");
            }

            etKey.setText(key);
            if (!addr.isEmpty()) {
                etAddr.setText(addr);
            }
            if (!pub.isEmpty()) {
                etPub.setText(pub);
            }
            if (!sni.isEmpty()) {
                etSni.setText(sni);
            }
            SharedPreferences.Editor ed = sp.edit()
                    .putString("warp_key", key)
                    .putString("warp_pubkey", pub)
                    .putString("warp_id", id)
                    .putString("warp_token", token);
            if (!addr.isEmpty()) {
                ed.putString("warp_addr", addr);
            }
            if (!sni.isEmpty()) {
                ed.putString("warp_sni", sni);
            }
            ed.apply();
            Toast.makeText(this, "Akun diimport ✓", Toast.LENGTH_SHORT).show();
            applyIfRunning();
        } catch (Exception e) {
            Toast.makeText(this, "Import gagal: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // Export akun (JSON) lewat share sheet
    // ------------------------------------------------------------------

    private void exportAccount() {
        try {
            JSONObject acc = new JSONObject();
            acc.put("private_key", sp.getString("warp_key", ""));
            acc.put("address", sp.getString("warp_addr", ""));
            acc.put("endpoint_pub_key", sp.getString("warp_pubkey", ""));
            acc.put("endpoint_v4", "162.159.198.2");
            acc.put("endpoint_port", 443);
            acc.put("sni", sp.getString("warp_sni", ""));
            acc.put("id", sp.getString("warp_id", ""));
            acc.put("access_token", sp.getString("warp_token", ""));
            JSONObject out = new JSONObject();
            out.put("version", "1.0");
            out.put("type", "kuncung_warp_account_backup");
            out.put("exported_at", isoNow());
            out.put("account", acc);

            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Kuncung Warp - Akun WARP");
            send.putExtra(Intent.EXTRA_TEXT, out.toString(2));
            startActivity(Intent.createChooser(send, "Export akun"));
        } catch (Exception e) {
            Toast.makeText(this, "Export gagal: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // Pintasan izin notifikasi (wajib agar notifikasi VPN terlihat)
    // ------------------------------------------------------------------

    private void notificationSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(i);
            } else {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception e) {
            Toast.makeText(this, "Buka pengaturan aplikasi manual",
                    Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------
    // Pintasan izin background (anti-kill di HP agresif)
    // ------------------------------------------------------------------

    private void batterySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
                Toast.makeText(this, "Buka pengaturan aplikasi manual",
                        Toast.LENGTH_SHORT).show();
            }
        }
    }
}
