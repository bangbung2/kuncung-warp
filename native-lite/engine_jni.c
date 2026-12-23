/* JNI bridge Kuncung Warp native-lite.
 * Kontrak SAMA dengan XrayCore.java (drop-in replacement libkuncungwarp.so):
 *   nativeStart(String configJson, int tunFd) → 0 ok / <0 gagal
 *   nativeStop() / nativeIsRunning() / nativeLastError()
 *   nativeHasProxy() → 0 (lite tidak punya inbound socks/http — warmup dilewati)
 */
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>

#include "masque_core.h"

static JavaVM     *g_vm;
static jclass      g_svc;    /* global ref: com.kuncungwarp.app.WarpVpnService */
static jmethodID   g_protect; /* static boolean protectFd(int) */
static kw_engine_t *g_eng;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static char g_err[512];

static void protect_fd(int fd) {
    if (!g_vm || !g_svc || !g_protect) return; /* tanpa Java: abaikan */
    JNIEnv *env    = NULL;
    int     attach = 0;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
#ifdef __ANDROID__
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK)
#else
        if ((*g_vm)->AttachCurrentThread(g_vm, (void **)&env, NULL) != JNI_OK)
#endif
            return;
        attach = 1;
    }
    (*env)->CallStaticBooleanMethod(env, g_svc, g_protect, (jint)fd);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attach) (*g_vm)->DetachCurrentThread(g_vm);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;
    jclass cls = (*env)->FindClass(env, "com/kuncungwarp/app/WarpVpnService");
    if (!cls) return JNI_ERR; /* class tidak ada → gagal load */
    g_svc = (*env)->NewGlobalRef(env, cls);
    g_protect = (*env)->GetStaticMethodID(env, cls, "protectFd", "(I)Z");
    kw_socket_hook = protect_fd;
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_kuncungwarp_app_XrayCore_nativeStart(JNIEnv *env, jclass cls,
                                              jstring jcfg, jint tunfd) {
    (void)cls;
    if (!jcfg || tunfd < 0) {
        snprintf(g_err, sizeof g_err, "argumen nativeStart tidak valid");
        return -1;
    }
    const char *json = (*env)->GetStringUTFChars(env, jcfg, NULL);
    if (!json) return -1;

    kw_cfg_t cfg;
    char     err[512];
    int      rc = kw_cfg_from_json(json, &cfg, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, jcfg, json);
    if (rc != 0) {
        snprintf(g_err, sizeof g_err, "%s", err);
        return -1;
    }

    pthread_mutex_lock(&g_mu);
    if (g_eng) {
        kw_stop(g_eng);
        g_eng = NULL;
    }
    kw_engine_t *e = kw_start(&cfg, (int)tunfd, err, sizeof err);
    if (!e) {
        snprintf(g_err, sizeof g_err, "%s", err);
        pthread_mutex_unlock(&g_mu);
        return -2;
    }
    g_eng      = e;
    g_err[0]   = '\0';
    pthread_mutex_unlock(&g_mu);
    return 0;
}

JNIEXPORT jint JNICALL Java_com_kuncungwarp_app_XrayCore_nativeStop(
    JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pthread_mutex_lock(&g_mu);
    if (g_eng) {
        kw_stop(g_eng);
        g_eng = NULL;
    }
    pthread_mutex_unlock(&g_mu);
    return 0;
}

JNIEXPORT jint JNICALL Java_com_kuncungwarp_app_XrayCore_nativeIsRunning(
    JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pthread_mutex_lock(&g_mu);
    int r = kw_running(g_eng);
    pthread_mutex_unlock(&g_mu);
    return r;
}

JNIEXPORT jstring JNICALL Java_com_kuncungwarp_app_XrayCore_nativeLastError(
    JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&g_mu);
    const char *msg = g_err[0] ? g_err
                               : (g_eng ? kw_last_error(g_eng) : "");
    jstring s = (*env)->NewStringUTF(env, msg);
    pthread_mutex_unlock(&g_mu);
    return s;
}

/* Lite tidak punya inbound SOCKS/HTTP → warmup cek-IP via :10809 dilewati. */
JNIEXPORT jint JNICALL Java_com_kuncungwarp_app_XrayCore_nativeHasProxy(
    JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return 0;
}
