package com.kuncungwarp.app;

/** JNI bridge ke library native libkuncungwarp.so (Xray-core + MASQUE). */
public final class XrayCore {
    static {
        System.loadLibrary("kuncungwarp");
    }

    private XrayCore() {}

    /** Mulai Xray. tunFd = fd TUN dari VpnService.Builder.establish(). */
    public static native int nativeStart(String configJson, int tunFd);

    /** Hentikan Xray. 0 = ok / tidak sedang jalan. */
    public static native int nativeStop();

    /** 1 bila instance aktif. */
    public static native int nativeIsRunning();

    /** Error terakhir ("" bila tidak ada). */
    public static native String nativeLastError();

    /**
     * 1 bila build punya inbound SOCKS/HTTP (warmup cek IP jalan).
     * Build lite (engine native) mengembalikan 0; build penuh (Xray) tidak
     * mengekspor metode ini → UnsatisfiedLinkError ditangkap pemanggil.
     */
    public static native int nativeHasProxy();
}
