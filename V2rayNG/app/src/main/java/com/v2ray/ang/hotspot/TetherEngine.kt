package com.v2ray.ang.hotspot

/**
 * libtim3tether.so (core/tether): carries the hotspot's traffic from the TUN to sockets pinned to one
 * network. Loaded only in the helper process. Nothing passes until [use] names a network.
 */
internal object TetherEngine {

    // The built-in starter launches the helper with bare app_process, whose library search path does not
    // include the app, so it passes the native dir in tim3.library.path for an absolute load. The normal
    // app process and the Shizuku helper both have the dir on their path, so there the property is unset.
    private val library by lazy {
        val dir = System.getProperty("tim3.library.path")
        if (dir.isNullOrEmpty()) System.loadLibrary("tim3tether") else System.load("$dir/libtim3tether.so")
    }

    @Volatile
    private var isRunning = false

    fun start(tunFd: Int, mtu: Int) {
        library
        check(nativeStart(tunFd, mtu)) { "engine: ${nativeLastError()}" }
        isRunning = true
    }

    /** Pins new connections to the network with this handle and drops the open ones; null refuses all. */
    fun use(networkHandle: Long?) {
        if (!isRunning) return
        if (networkHandle == null) nativeBlock() else nativeSetNetwork(networkHandle)
    }

    fun bytesUp(): Long = if (isRunning) nativeBytesUp() else 0

    fun bytesDown(): Long = if (isRunning) nativeBytesDown() else 0

    fun stop() {
        if (!isRunning) return
        isRunning = false
        nativeStop()
    }

    @JvmStatic private external fun nativeStart(fd: Int, mtu: Int): Boolean
    @JvmStatic private external fun nativeLastError(): String
    @JvmStatic private external fun nativeSetNetwork(handle: Long)
    @JvmStatic private external fun nativeBlock()
    @JvmStatic private external fun nativeBytesUp(): Long
    @JvmStatic private external fun nativeBytesDown(): Long
    @JvmStatic private external fun nativeStop()
}
