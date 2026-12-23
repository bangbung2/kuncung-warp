#ifndef KW_MASQUE_CORE_H
#define KW_MASQUE_CORE_H
/* Kuncung Warp native-lite: engine MASQUE Connect-IP (HTTP/2) + loop TUN.
 * API ini dipakai dua target: host_test (uji Linux) dan engine_jni (Android). */
#include <stddef.h>
#include <stdint.h>

typedef struct {
    char     priv_b64[600];        /* privateKey PKCS8 base64 (dari config) */
    char     peer_ip[64];          /* endpoint WARP (mis. 162.159.198.2) */
    uint16_t port;                 /* 443 */
    char     sni[256];             /* tlsSettings.serverName */
    char     authority[256];       /* :authority (default = sni) */
    char     client_cert_pem[4608];/* self-signed P-256 dari privateKey */
    char     client_key_pem[4608];
    char     local_v4[64];         /* alamat tunnel IPv4 (strip /prefix) */
    char     local_v6[128];
    uint8_t  pin_spki[32];         /* SHA-256(SPKI endpoint_pub_key) */
    int      has_pin;
} kw_cfg_t;

typedef struct kw_engine kw_engine_t;

/* Dipanggil tepat sebelum connect() socket masque.
 * Android: trampoline ke VpnService.protectFd. Host: NULL (default). */
extern void (*kw_socket_hook)(int fd);

/* Parse config.json Xray (outbound masque) + derive sertifikat + hitung pin.
 * 0 = sukses, -1 = gagal (err terisi). */
int kw_cfg_from_json(const char *json, kw_cfg_t *cfg, char *err, size_t errcap);

/* Jalankan engine pada tun_fd (di-duplikat). Blokir sampai hasil connect
 * pertama (sukses/k gagal, maks ~16 dtk). Sukses → engine (wajib kw_stop). */
kw_engine_t *kw_start(const kw_cfg_t *cfg, int tun_fd, char *err, size_t errcap);

void        kw_stop(kw_engine_t *e);     /* idempoten */
int         kw_running(kw_engine_t *e);  /* 1 bila terowongan aktif */
const char *kw_last_error(kw_engine_t *e);

#endif /* KW_MASQUE_CORE_H */
