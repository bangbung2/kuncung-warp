#include <jni.h>
#include <stdlib.h>

#ifdef __ANDROID__
#include <android/log.h>
#define KW_LOG(level, ...) __android_log_print(level, "KuncungWarp", __VA_ARGS__)
#else
#define KW_LOG(level, ...) ((void)0)
#define ANDROID_LOG_ERROR 6
#define ANDROID_LOG_WARN 5
#endif

#define TAG "KuncungWarp"

/* Implemented in Go (//export). */
int KwStart(char *config, int tunFd);
int KwStop(void);
int KwIsRunning(void);
char *KwLastError(void);

static JavaVM *g_vm = NULL;
static jclass g_vpn_class = NULL;
static jmethodID g_protect_fd = NULL;

/* Called by System.loadLibrary via XrayCore's static initializer. */
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
  (void)reserved;
  g_vm = vm;
  JNIEnv *env = NULL;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
    return JNI_ERR;
  }
  jclass cls = (*env)->FindClass(env, "com/kuncungwarp/app/WarpVpnService");
  if (cls == NULL) {
    (*env)->ExceptionClear(env);
    KW_LOG(ANDROID_LOG_ERROR, "WarpVpnService class not found; protect() disabled");
    return JNI_VERSION_1_6;
  }
  g_vpn_class = (jclass)(*env)->NewGlobalRef(env, cls);
  g_protect_fd = (*env)->GetStaticMethodID(env, g_vpn_class, "protectFd", "(I)Z");
  if (g_protect_fd == NULL) {
    (*env)->ExceptionClear(env);
    KW_LOG(ANDROID_LOG_ERROR, "protectFd(int) not found; protect() disabled");
  }
  return JNI_VERSION_1_6;
}

/*
 * Called from the Go dialer controller on a Go-created thread right before a
 * socket connects. Marks the socket so it bypasses the VPN: without this the
 * masque connection to 162.159.198.2 would route into our own TUN and loop.
 */
void KwProtectSocket(int fd) {
  if (g_vm == NULL || g_protect_fd == NULL || g_vpn_class == NULL) {
    return;
  }
  JNIEnv *env = NULL;
  int attached = 0;
  if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
#ifdef __ANDROID__
    /* Android's jni.h: AttachCurrentThread(JavaVM*, JNIEnv**, void*) */
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
#else
    if ((*g_vm)->AttachCurrentThread(g_vm, (void **)&env, NULL) != JNI_OK) {
#endif
      return;
    }
    attached = 1;
  }
  jboolean ok = (*env)->CallStaticBooleanMethod(env, g_vpn_class, g_protect_fd,
                                                (jint)fd);
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    ok = JNI_FALSE;
  }
  if (!ok) {
    KW_LOG(ANDROID_LOG_WARN, "protect(%d) failed", fd);
  }
  if (attached) {
    (*g_vm)->DetachCurrentThread(g_vm);
  }
}

/*
 * JNI entry points for com.kuncungwarp.app.XrayCore.
 * The Java side declares these as `native` methods.
 */

JNIEXPORT jint JNICALL
Java_com_kuncungwarp_app_XrayCore_nativeStart(JNIEnv *env, jclass clazz,
                                              jstring config, jint tunFd) {
  const char *cfg = (*env)->GetStringUTFChars(env, config, NULL);
  if (cfg == NULL) {
    return -1;
  }
  jint rc = (jint)KwStart((char *)cfg, (int)tunFd);
  (*env)->ReleaseStringUTFChars(env, config, cfg);
  return rc;
}

JNIEXPORT jint JNICALL
Java_com_kuncungwarp_app_XrayCore_nativeStop(JNIEnv *env, jclass clazz) {
  return (jint)KwStop();
}

JNIEXPORT jint JNICALL
Java_com_kuncungwarp_app_XrayCore_nativeIsRunning(JNIEnv *env, jclass clazz) {
  return (jint)KwIsRunning();
}

JNIEXPORT jstring JNICALL
Java_com_kuncungwarp_app_XrayCore_nativeLastError(JNIEnv *env, jclass clazz) {
  char *err = KwLastError();
  jstring result = (*env)->NewStringUTF(env, err != NULL ? err : "");
  free(err);
  return result;
}
