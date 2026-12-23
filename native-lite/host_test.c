/* Uji host Linux untuk engine MASQUE Kuncung Warp:
 *   1) connect (mTLS self-signed + H2 CONNECT-IP)
 *   2) pinning SPKI endpoint
 *   3) ICMP echo lewat terowongan (bukti data-path)
 *   4) DNS query A ke 1.1.1.1 lewat terowongan
 * Pakai: ./host_test /path/config.json */
#define _POSIX_C_SOURCE 200809L
#include "masque_core.h"

#include "warpmux/masque.h"
#include "warpmux/crypto.h"
#include "warpmux/net.h"

#include <arpa/inet.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

typedef struct {
    int  icmp_ok;
    int  dns_ok;
    char icmp_src[64];
} rx_state_t;

/* checksum ones-complement dalam urutan jaringan (big-endian) */
static uint16_t cksum_net(const uint8_t *b, size_t len) {
    uint32_t sum = 0;
    for (size_t i = 0; i + 1 < len; i += 2)
        sum += ((uint32_t)b[i] << 8) | b[i + 1];
    if (len & 1) sum += (uint32_t)b[len - 1] << 8;
    while (sum >> 16) sum = (sum & 0xffff) + (sum >> 16);
    return (uint16_t)~sum;
}

static void rx_cb(const uint8_t *pkt, size_t len, void *ctx) {
    rx_state_t *st = (rx_state_t *)ctx;
    if (len < 28 || (pkt[0] >> 4) != 4) return;
    size_t ihl = (size_t)(pkt[0] & 0x0f) * 4;
    if (ihl < 20 || len < ihl + 8) return;
    uint8_t proto = pkt[9];
    if (proto == 1) {
        const uint8_t *ic = pkt + ihl;
        if (ic[0] == 0) { /* echo reply */
            uint16_t id = ((uint16_t)ic[4] << 8) | ic[5];
            if (id == 0x4b57) {
                st->icmp_ok = 1;
                inet_ntop(AF_INET, pkt + 12, st->icmp_src, sizeof st->icmp_src);
            }
        }
    } else if (proto == 17) {
        const uint8_t *udp = pkt + ihl;
        uint16_t sport = ((uint16_t)udp[0] << 8) | udp[1];
        if (sport == 53 && len >= ihl + 8 + 12) {
            const uint8_t *dns = udp + 8;
            if (dns[2] & 0x80) st->dns_ok = 1; /* QR=1 */
        }
    }
}

static int pump_until(wm_masque_h2_t *h2, const int *flag, int ms) {
    struct timespec t0, now;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    while (!*flag) {
        if (wm_masque_h2_pump(h2) != 0) return -1;
        clock_gettime(CLOCK_MONOTONIC, &now);
        long el = (now.tv_sec - t0.tv_sec) * 1000 +
                  (now.tv_nsec - t0.tv_nsec) / 1000000;
        if (el >= ms) return -2;
        usleep(5000);
    }
    return 0;
}

static size_t build_icmp(const kw_cfg_t *cfg, uint8_t *p) {
    const char payload[] = "KuncungWarpTest!";
    size_t plen          = sizeof payload - 1;
    size_t icmp_len      = 8 + plen;
    size_t tot           = 20 + icmp_len;
    memset(p, 0, tot);
    p[0]  = 0x45;
    p[2]  = (uint8_t)(tot >> 8);
    p[3]  = (uint8_t)(tot & 0xff);
    p[4]  = 0x00;
    p[5]  = 0x01; /* id */
    p[8]  = 64;   /* ttl */
    p[9]  = 1;    /* ICMP */
    inet_pton(AF_INET, cfg->local_v4, p + 12);
    inet_pton(AF_INET, "1.1.1.1", p + 16);
    uint16_t ipc = cksum_net(p, 20);
    p[10] = (uint8_t)(ipc >> 8);
    p[11] = (uint8_t)(ipc & 0xff);

    uint8_t *ic = p + 20;
    ic[0]      = 8; /* echo request */
    ic[4]      = 0x4b;
    ic[5]      = 0x57; /* id */
    ic[6]      = 0x00;
    ic[7]      = 0x01; /* seq */
    memcpy(ic + 8, payload, plen);
    uint16_t icc = cksum_net(ic, icmp_len);
    ic[2]        = (uint8_t)(icc >> 8);
    ic[3]        = (uint8_t)(icc & 0xff);
    return tot;
}

static size_t build_dns(const kw_cfg_t *cfg, uint8_t *p) {
    /* query A untuk example.com */
    static const uint8_t qname[] = {7, 'e', 'x', 'a', 'm', 'p', 'l', 'e',
                                    3, 'c', 'o', 'm', 0};
    size_t dns_len = 12 + sizeof qname + 4;
    size_t udp_len = 8 + dns_len;
    size_t tot     = 20 + udp_len;
    memset(p, 0, tot);
    p[0]  = 0x45;
    p[2]  = (uint8_t)(tot >> 8);
    p[3]  = (uint8_t)(tot & 0xff);
    p[4]  = 0x00;
    p[5]  = 0xd5; /* id IP */
    p[8]  = 64;
    p[9]  = 17; /* UDP */
    inet_pton(AF_INET, cfg->local_v4, p + 12);
    inet_pton(AF_INET, "1.1.1.1", p + 16);
    uint16_t ipc = cksum_net(p, 20);
    p[10]        = (uint8_t)(ipc >> 8);
    p[11]        = (uint8_t)(ipc & 0xff);

    uint8_t *u = p + 20;
    u[0]       = 0xd5; /* sport 54720 */
    u[1]       = 0xc0;
    u[2]       = 0x00;
    u[3]       = 53; /* dport */
    u[4]       = (uint8_t)(udp_len >> 8);
    u[5]       = (uint8_t)(udp_len & 0xff);
    /* csum 0 (opsional untuk IPv4) */

    uint8_t *d = u + 8;
    d[0]       = 0x47;
    d[1]       = 0x57; /* id */
    d[2]       = 0x01;
    d[3]       = 0x00; /* RD */
    d[5]       = 1;    /* qdcount */
    memcpy(d + 12, qname, sizeof qname);
    size_t off = 12 + sizeof qname;
    d[off + 1] = 1; /* A */
    d[off + 3] = 1; /* IN */
    return tot;
}

static char *read_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (n <= 0) {
        fclose(f);
        return NULL;
    }
    char *b = malloc((size_t)n + 1);
    if (!b) {
        fclose(f);
        return NULL;
    }
    if (fread(b, 1, (size_t)n, f) != (size_t)n) {
        free(b);
        fclose(f);
        return NULL;
    }
    b[n]  = '\0';
    *out_len = (size_t)n;
    fclose(f);
    return b;
}

int main(int argc, char **argv) {
    const char *path = argc > 1 ? argv[1] : "config.json";
    size_t len       = 0;
    char *json       = read_file(path, &len);
    if (!json) {
        printf("FAIL: tidak bisa baca %s\n", path);
        return 2;
    }

    kw_cfg_t cfg;
    char err[512];
    if (kw_cfg_from_json(json, &cfg, err, sizeof err) != 0) {
        printf("FAIL config: %s\n", err);
        free(json);
        return 2;
    }
    free(json);
    printf("config OK: endpoint=%s:%u sni=%s v4=%s pin=%d cert=%zuB\n",
           cfg.peer_ip, cfg.port, cfg.sni, cfg.local_v4, cfg.has_pin,
           strlen(cfg.client_cert_pem));

    rx_state_t st;
    memset(&st, 0, sizeof st);

    wm_masque_h2_cfg_t h;
    memset(&h, 0, sizeof h);
    h.peer_ip         = cfg.peer_ip;
    h.port            = cfg.port;
    h.sni             = cfg.sni;
    h.authority       = cfg.authority;
    h.path            = "/";
    h.client_cert_pem = cfg.client_cert_pem;
    h.client_key_pem  = cfg.client_key_pem;
    h.insecure        = true;
    h.timeout_ms      = 6000;
    h.frag            = wm_frag_disabled();
    h.on_packet       = rx_cb;
    h.on_packet_ctx   = &st;

    wm_error_t err2 = wm_err_ok();
    wm_masque_h2_t *h2 = wm_masque_h2_connect(&h, &err2);
    if (!h2 || wm_masque_h2_status(h2) != 200) {
        printf("FAIL connect: status=%d err=%s\n",
               h2 ? wm_masque_h2_status(h2) : -1, err2.message);
        if (h2) wm_masque_h2_close(h2);
        return 3;
    }
    printf("connect OK: HTTP 200 (TLS + mTLS + H2 CONNECT-IP)\n");

    if (cfg.has_pin) {
        uint8_t spki[32];
        if (!wm_masque_h2_peer_spki(h2, spki)) {
            printf("FAIL pin: SPKI peer tidak terbaca\n");
            wm_masque_h2_close(h2);
            return 4;
        }
        if (memcmp(spki, cfg.pin_spki, 32) != 0) {
            printf("FAIL pin: SPKI TIDAK COCOK (kemungkinan MITM!)\n");
            wm_masque_h2_close(h2);
            return 4;
        }
        printf("pin OK: SPKI cocok endpoint_pub_key\n");
    } else {
        printf("pin: dilewati (publicKey tidak ada di config)\n");
    }

    uint8_t pkt[128];
    size_t n = build_icmp(&cfg, pkt);
    wm_masque_h2_send_ip(h2, pkt, n);
    int r = pump_until(h2, &st.icmp_ok, 6000);
    printf("ICMP 1.1.1.1: %s%s%s\n", st.icmp_ok ? "OK" : "FAIL",
           st.icmp_ok ? " (balasan dari " : "",
           st.icmp_ok ? st.icmp_src : (r == -1 ? " [sesi mati]" : ""));
    if (st.icmp_ok) printf(")\n");

    if (!st.icmp_ok) {
        n = build_dns(&cfg, pkt);
        wm_masque_h2_send_ip(h2, pkt, n);
        pump_until(h2, &st.dns_ok, 5000);
        printf("DNS 1.1.1.1: %s\n", st.dns_ok ? "OK" : "FAIL");
    }

    wm_masque_h2_close(h2);
    if (st.icmp_ok || st.dns_ok) {
        printf("HASIL: TUNNEL HIDUP — data-path MASQUE berfungsi\n");
        return 0;
    }
    printf("HASIL: TUNNEL MATI (connect OK tapi tidak ada balasan)\n");
    return 6;
}
