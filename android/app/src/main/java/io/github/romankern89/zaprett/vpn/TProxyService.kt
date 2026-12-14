package io.github.romankern89.zaprett.vpn

/**
 * JNI bridge to hev-socks5-tunnel (libhev-socks5-tunnel.so). The native side registers these methods
 * on this exact class name (PKGNAME/CLSNAME in app/src/main/jni/Application.mk), so the class must not be
 * renamed or obfuscated (see proguard-rules.pro).
 */
object TProxyService {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    @JvmStatic external fun TProxyStartService(configPath: String, fd: Int): Boolean
    @JvmStatic external fun TProxyStopService(): Boolean
    @JvmStatic external fun TProxyIsRunning(): Boolean

    /** [tx packets, tx bytes, rx packets, rx bytes] of the tunnel. */
    @JvmStatic external fun TProxyGetStats(): LongArray?
}
