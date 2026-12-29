package com.v2ray.ang.hotspot;

/** What the hotspot helper tells the app. Codes are those of TetherPhase and TetherEnd. */
oneway interface ITetherCallback {
    void onStatus(int phase, int end, int clients, String detail) = 1;
}
