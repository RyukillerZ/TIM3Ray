package com.v2ray.ang.hotspot;

import com.v2ray.ang.hotspot.ITetherCallback;

/** The hotspot helper, which runs as the shell user. */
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

    /**
     * Something about the phone's networks changed: look again at where to send the traffic.
     * phoneNetwork is the phone's own connection (0 for none), or -1 when the app cannot tell.
     */
    oneway void look(long phoneNetwork) = 5;

    /**
     * What the built-in helper does when it leaves: keep USB debugging on, or turn it off,
     * and Developer options with it.
     */
    oneway void atTheEnd(boolean keepDebugging, boolean turnDeveloperOff) = 6;

    /** What becomes of a hotspot without devices: keepOn, or off after ten minutes. Before start, and at any time. */
    oneway void withoutDevices(boolean keepOn) = 7;
}
