/* Kuncung Warp native-lite — engine MASQUE Connect-IP (H2) + loop TUN.
 * Mengadaptasi modul warpmux (Apache-2.0) — lihat NOTICE di folder ini. */
#define _POSIX_C_SOURCE 200809L
#include "masque_core.h"

#include "warpmux/masque.h"
#include "warpmux/crypto.h"
#include "warpmux/net.h"

#include "cjson/cJSON.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <openssl/evp.h>
#include <openssl/pem.h>
#include <openssl/x509.h>

void (*kw_socket_hook)(int) = NULL;

static void set_err(char *err, size_t cap, const char *fmt, ...) {
    if (!err || cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, cap, fmt, ap);
    va_end(ap);
}

/* SHA-256 dari SPKI (SubjectPublicKeyInfo) sebuah pubkey PEM. 0 = sukses. */
static int spki_sha256_from_pem(const char *pem, uint8_t out[32]) {
    if (!pem || !out) return -1;
    BIO *b = BIO_new_mem_buf(pem, (int)strlen(pem));
    if (!b) return -1;
    EVP_PKEY *pk = PEM_read_bio_PUBKEY(b, NULL, NULL, NULL);
    BIO_free(b);
    if (!pk) return -1;
    int len = i2d_PUBKEY(pk, NULL);
    if (len <= 0) {
        EVP_PKEY_free(pk);
        return -1;
    }
    unsigned char *der = malloc((size_t)len);
    if (!der) {
        EVP_PKEY_free(pk);
        return -1;
    }
    unsigned char *p = der;
    i2d_PUBKEY(pk, &p);
    EVP_PKEY_free(pk);
    unsigned int md_len = 0;
    int ok = EVP_Digest(der, (size_t)len, out, &md_len, EVP_sha256(), NULL);
    free(der);
    return (ok == 1 && md_len == 32) ? 0 : -1;
}

static cJSON *find_masque_outbound(cJSON *root) {
    cJSON *arr = cJSON_GetObjectItemCaseSensitive(root, "outbounds");
    if (!arr || !cJSON_IsArray(arr)) return NULL;
    for (cJSON *el = arr->child; el; el = el->next) {
        cJSON *p = cJSON_GetObjectItemCaseSensitive(el, "protocol");
        if (p && cJSON_IsString(p) && p->valuestring &&
            strcmp(p->valuestring, "masque") == 0)
            return el;
    }
    for (cJSON *el = arr->child; el; el = el->next) {
        cJSON *t = cJSON_GetObjectItemCaseSensitive(el, "tag");
        if (t && cJSON_IsString(t) && t->valuestring &&
            strcmp(t->valuestring, "warp-masque") == 0)
            return el;
    }
    return NULL;
}

static void strip_slash(char *s) {
    char *sl = strchr(s, '/');
    if (sl) *sl = '\0';
}

int kw_cfg_from_json(const char *json, kw_cfg_t *cfg, char *err, size_t errcap) {
    if (err && errcap) err[0] = '\0';
    if (!json || !cfg) {
        set_err(err, errcap, "argumen null");
        return -1;
    }
    memset(cfg, 0, sizeof *cfg);

    cJSON *root = cJSON_Parse(json);
    if (!root) {
        set_err(err, errcap, "JSON parse gagal");
        return -1;
    }

    int rc = -1;
    cJSON *ob = find_masque_outbound(root);
    if (!ob) {
        set_err(err, errcap, "outbound masque tidak ditemukan");
        goto out;
    }

    cJSON *settings = cJSON_GetObjectItemCaseSensitive(ob, "settings");
    cJSON *addr = settings ? cJSON_GetObjectItemCaseSensitive(settings, "address") : NULL;
    snprintf(cfg->peer_ip, sizeof cfg->peer_ip, "%s",
             (addr && cJSON_IsString(addr) && addr->valuestring)
                 ? addr->valuestring
                 : "162.159.198.2");
    cJSON *port = settings ? cJSON_GetObjectItemCaseSensitive(settings, "port") : NULL;
    cfg->port = 443;
    if (port) {
        if (cJSON_IsNumber(port))
            cfg->port = (uint16_t)port->valueint;
        else if (cJSON_IsString(port) && port->valuestring)
            cfg->port = (uint16_t)atoi(port->valuestring);
    }

    cJSON *ss = cJSON_GetObjectItemCaseSensitive(ob, "streamSettings");
    cJSON *ms = ss ? cJSON_GetObjectItemCaseSensitive(ss, "masqueSettings") : NULL;
    cJSON *w = ms ? cJSON_GetObjectItemCaseSensitive(ms, "warp") : NULL;
    if (!w) {
        set_err(err, errcap, "masqueSettings.warp tidak ada");
        goto out;
    }

    cJSON *priv = cJSON_GetObjectItemCaseSensitive(w, "privateKey");
    if (!priv || !cJSON_IsString(priv) || !priv->valuestring ||
        !priv->valuestring[0]) {
        set_err(err, errcap, "privateKey warp kosong");
        goto out;
    }
    snprintf(cfg->priv_b64, sizeof cfg->priv_b64, "%s", priv->valuestring);

    cJSON *pub = cJSON_GetObjectItemCaseSensitive(w, "publicKey");
    if (pub && cJSON_IsString(pub) && pub->valuestring &&
        spki_sha256_from_pem(pub->valuestring, cfg->pin_spki) == 0)
        cfg->has_pin = 1;

    cJSON *addrs = cJSON_GetObjectItemCaseSensitive(w, "address");
    if (addrs && cJSON_IsArray(addrs)) {
        cJSON *a0 = addrs->child;
        if (a0 && cJSON_IsString(a0) && a0->valuestring) {
            snprintf(cfg->local_v4, sizeof cfg->local_v4, "%s", a0->valuestring);
            strip_slash(cfg->local_v4);
        }
        cJSON *a1 = a0 ? a0->next : NULL;
        if (a1 && cJSON_IsString(a1) && a1->valuestring) {
            snprintf(cfg->local_v6, sizeof cfg->local_v6, "%s", a1->valuestring);
            strip_slash(cfg->local_v6);
        }
    }

    cJSON *tls = ss ? cJSON_GetObjectItemCaseSensitive(ss, "tlsSettings") : NULL;
    cJSON *sni = tls ? cJSON_GetObjectItemCaseSensitive(tls, "serverName") : NULL;
    if (sni && cJSON_IsString(sni) && sni->valuestring && sni->valuestring[0])
        snprintf(cfg->sni, sizeof cfg->sni, "%s", sni->valuestring);
    else {
        set_err(err, errcap, "tlsSettings.serverName kosong");
        goto out;
    }
    snprintf(cfg->authority, sizeof cfg->authority, "%s", cfg->sni);
    if (!cfg->local_v4[0])
        snprintf(cfg->local_v4, sizeof cfg->local_v4, "172.16.0.2");

    {
        wm_error_t werr = wm_err_ok();
        char *cert = NULL;
        char *key = NULL;
        werr = wm_p256_self_signed_cert(cfg->priv_b64, &cert, &key);
        if (!cert || !key) {
            set_err(err, errcap, "gagal derive sertifikat: %s", werr.message);
            free(cert);
            free(key);
            goto out;
        }
        snprintf(cfg->client_cert_pem, sizeof cfg->client_cert_pem, "%s", cert);
        snprintf(cfg->client_key_pem, sizeof cfg->client_key_pem, "%s", key);
        free(cert);
        free(key);
    }

    rc = 0;
out:
    cJSON_Delete(root);
    return rc;
}

/* ---------------- engine ---------------- */

struct kw_engine {
    kw_cfg_t        cfg;
    volatile int    tun_fd; /* di-duplikat; -1 setelah ditutup */
    volatile int    stop;
    volatile int    running;
    pthread_t       th;
    int             th_valid;
    pthread_mutex_t mu;
    pthread_cond_t  cv;
    int             first_done;
    int             first_ok;
    char            last_err[256];
};

static void on_ip(const uint8_t *pkt, size_t len, void *ctx) {
    kw_engine_t *e = (kw_engine_t *)ctx;
    int fd = e->tun_fd;
    if (fd < 0 || e->stop || len == 0) return;
    ssize_t n = write(fd, pkt, len);
    (void)n; /* EAGAIN (antrean TUN penuh) → buang, TCP/UDP nanti retry */
}

static void *thread_fn(void *arg) {
    kw_engine_t *e = (kw_engine_t *)arg;

    wm_masque_h2_cfg_t hcfg;
    memset(&hcfg, 0, sizeof hcfg);
    hcfg.peer_ip         = e->cfg.peer_ip;
    hcfg.port            = e->cfg.port;
    hcfg.sni             = e->cfg.sni;
    hcfg.authority       = e->cfg.authority;
    hcfg.path            = "/";
    hcfg.client_cert_pem = e->cfg.client_cert_pem;
    hcfg.client_key_pem  = e->cfg.client_key_pem;
    hcfg.insecure        = true; /* verifikasi = pin SPKI manual (Xray-style) */
    hcfg.timeout_ms      = 4000;
    hcfg.upstream        = NULL;
    hcfg.frag            = wm_frag_disabled();
    hcfg.on_packet       = on_ip;
    hcfg.on_packet_ctx   = e;

    int first       = 1;
    int first_tries = 0;

    while (!e->stop) {
        wm_error_t   err     = wm_err_ok();
        wm_masque_h2_t *h2   = wm_masque_h2_connect(&hcfg, &err);
        int          ok      = (h2 != NULL && wm_masque_h2_status(h2) == 200);
        char         fail[256];

        fail[0] = '\0';
        if (!ok) {
            snprintf(fail, sizeof fail, "connect gagal (status=%d): %s",
                     h2 ? wm_masque_h2_status(h2) : -1,
                     err.message[0] ? err.message : "unknown");
            if (h2) wm_masque_h2_close(h2);
            h2 = NULL;
        } else if (e->cfg.has_pin) {
            uint8_t spki[32];
            if (!wm_masque_h2_peer_spki(h2, spki) ||
                memcmp(spki, e->cfg.pin_spki, 32) != 0) {
                snprintf(fail, sizeof fail,
                         "SPKI peer tidak cocok dengan endpoint_pub_key");
                wm_masque_h2_close(h2);
                h2 = NULL;
                ok = 0;
            }
        }

        if (ok) {
            if (first) {
                pthread_mutex_lock(&e->mu);
                e->first_done = 1;
                e->first_ok   = 1;
                pthread_cond_broadcast(&e->cv);
                pthread_mutex_unlock(&e->mu);
                first = 0;
            }
            e->running = 1;

            /* loop data: baca TUN → kirim; pump → tulis TUN (via on_ip) */
            while (!e->stop) {
                struct pollfd pfd;
                pfd.fd     = e->tun_fd;
                pfd.events = POLLIN;
                int pr = poll(&pfd, 1, 20);
                if (e->stop) break;
                if (pr < 0) {
                    if (errno == EINTR) continue;
                    break; /* fd ditutup */
                }
                if (pr > 0 && (pfd.revents & POLLIN)) {
                    for (;;) {
                        uint8_t buf[2048];
                        ssize_t n = read(e->tun_fd, buf, sizeof buf);
                        if (n > 0) {
                            wm_error_t se =
                                wm_masque_h2_send_ip(h2, buf, (size_t)n);
                            if (se.code != WM_OK) goto dead;
                        } else {
                            break; /* EAGAIN / EOF */
                        }
                    }
                }
                if (wm_masque_h2_pump(h2) != 0) goto dead;
            }
        dead:
            e->running = 0;
            wm_masque_h2_close(h2);
            if (e->stop) break;
            /* putus → backoff 1,5 dtk lalu sambung lagi */
            for (int i = 0; i < 15 && !e->stop; i++) usleep(100000);
            continue;
        }

        /* gagal */
        snprintf(e->last_err, sizeof e->last_err, "%s", fail);
        if (first) {
            first_tries++;
            if (first_tries >= 3) {
                pthread_mutex_lock(&e->mu);
                e->first_done = 1;
                e->first_ok   = 0;
                pthread_cond_broadcast(&e->cv);
                pthread_mutex_unlock(&e->mu);
                return NULL;
            }
            for (int i = 0; i < 10 && !e->stop; i++) usleep(100000);
            continue;
        }
        for (int i = 0; i < 15 && !e->stop; i++) usleep(100000);
    }
    return NULL;
}

kw_engine_t *kw_start(const kw_cfg_t *cfg, int tun_fd, char *err,
                      size_t errcap) {
    if (!cfg || tun_fd < 0) {
        set_err(err, errcap, "argumen start tidak valid");
        return NULL;
    }
    kw_engine_t *e = calloc(1, sizeof *e);
    if (!e) {
        set_err(err, errcap, "oom");
        return NULL;
    }
    e->cfg    = *cfg;
    e->tun_fd = dup(tun_fd);
    if (e->tun_fd < 0) {
        free(e);
        set_err(err, errcap, "dup tun fd gagal");
        return NULL;
    }
    int fl = fcntl(e->tun_fd, F_GETFL, 0);
    fcntl(e->tun_fd, F_SETFL, fl | O_NONBLOCK);
    pthread_mutex_init(&e->mu, NULL);
    pthread_cond_init(&e->cv, NULL);

    if (pthread_create(&e->th, NULL, thread_fn, e) != 0) {
        close(e->tun_fd);
        pthread_mutex_destroy(&e->mu);
        pthread_cond_destroy(&e->cv);
        free(e);
        set_err(err, errcap, "pthread_create gagal");
        return NULL;
    }
    e->th_valid = 1;

    /* tunggu hasil connect pertama (maks 16 dtk) */
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    ts.tv_sec += 16;
    pthread_mutex_lock(&e->mu);
    while (!e->first_done) {
        if (pthread_cond_timedwait(&e->cv, &e->mu, &ts) == ETIMEDOUT) break;
    }
    int ok = (e->first_done && e->first_ok);
    char why[256];
    snprintf(why, sizeof why, "%s",
             e->last_err[0] ? e->last_err : "timeout connect pertama");
    pthread_mutex_unlock(&e->mu);

    if (!ok) {
        kw_stop(e);
        set_err(err, errcap, "%s", why);
        return NULL;
    }
    return e;
}

void kw_stop(kw_engine_t *e) {
    if (!e) return;
    e->stop = 1;
    int fd  = e->tun_fd;
    e->tun_fd = -1;
    if (fd >= 0) close(fd); /* membangunkan poll thread */
    if (e->th_valid) {
        pthread_join(e->th, NULL);
        e->th_valid = 0;
    }
    pthread_mutex_destroy(&e->mu);
    pthread_cond_destroy(&e->cv);
    free(e);
}

int kw_running(kw_engine_t *e) { return e && e->running; }

const char *kw_last_error(kw_engine_t *e) {
    return e ? e->last_err : "engine tidak ada";
}
