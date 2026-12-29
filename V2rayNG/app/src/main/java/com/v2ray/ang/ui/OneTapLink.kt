package com.v2ray.ang.ui

import java.net.URLDecoder

/** TIM3Ray: the config text inside a one-tap link's `url` parameter. Pure, JVM-tested. */
object OneTapLink {

    /**
     * [param] is the parameter as Android returns it, already URL-decoded once. Some links are
     * encoded twice, so text that is not a link yet is decoded again. A text that already is a link
     * is left alone: a second decode turned "+" into a space and "%2B" into "+", which broke
     * passwords, payloads and private keys that contain them.
     */
    fun configText(param: String): String {
        if (param.contains("://")) return param
        return try {
            URLDecoder.decode(param, "UTF-8")
        } catch (_: IllegalArgumentException) {
            param
        }
    }
}
