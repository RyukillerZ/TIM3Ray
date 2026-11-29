package com.v2ray.ang.ui.main

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StartFailureReportTest {

    private fun build(message: String?) = StartFailureReport.build(
        message = message,
        appVersion = "1.0.2",
        distribution = "Play Store",
        androidRelease = "16",
        sdkInt = 36,
        device = "Google Pixel 10 Pro",
    )

    @Test
    fun `initial state has no report`() {
        assertNull(MainUiState().startFailureReport)
    }

    @Test
    fun `null or blank message gives no report`() {
        assertNull(build(null))
        assertNull(build(""))
        assertNull(build("  \n "))
    }

    @Test
    fun `report starts with app and device line and keeps the whole error`() {
        val error = "config error: infra/conf: failed to build routing configuration > " +
            "common/geodata: failed to open geoip-only-cn-private.dat > stat /data/user/0/my.tim3.ray/files/assets/" +
            "geoip-only-cn-private.dat: no such file or directory"
        val report = build("  $error\n")!!
        assertEquals(
            "TIM3Ray 1.0.2 (Play Store), Android 16 (API 36), Google Pixel 10 Pro",
            report.lineSequence().first()
        )
        assertTrue(report.endsWith(error))
    }
}
