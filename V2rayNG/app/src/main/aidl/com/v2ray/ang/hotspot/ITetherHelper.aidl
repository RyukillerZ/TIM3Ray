package com.v2ray.ang.hotspot;

import com.v2ray.ang.hotspot.ITetherCallback;

/** The hotspot helper, which Shizuku runs as the shell user. */
interface ITetherHelper {
    /** Shizuku's own number for "end this process". */
    void destroy() = 16777114;

    /** Starts sharing, or restarts it in another mode. The outcome arrives through the callback. */
    oneway void start(int mode, ITetherCallback callback) = 1;

    oneway void stop() = 2;

    /** Bytes carried in this session: from the devices, to the devices. */
    long[] traffic() = 3;

    /** Turns off what a helper that died left behind. True once the hotspot is off. */
    boolean cleanUp() = 4;
}
