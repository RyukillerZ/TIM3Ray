package com.v2ray.ang.hotspot

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException

class EmbeddedBootstrapTest {
    @Test
    fun aCutConnection_isTriedOnceMore() {
        assertTrue(EmbeddedBootstrap.isCutOff(EOFException()))
        assertTrue(EmbeddedBootstrap.isCutOff(SocketException("Connection reset")))
    }

    @Test
    fun anAnswerOrSilence_isNot() {
        assertFalse(EmbeddedBootstrap.isCutOff(IOException("fatal: can't access apk")))
        assertFalse(EmbeddedBootstrap.isCutOff(ConnectException("Connection refused")))
        assertFalse(EmbeddedBootstrap.isCutOff(SocketTimeoutException()))
    }
}
