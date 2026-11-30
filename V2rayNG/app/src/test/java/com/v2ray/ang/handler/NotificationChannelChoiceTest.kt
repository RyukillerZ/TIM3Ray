package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class NotificationChannelChoiceTest {

    @Test
    fun normalModeKeepsTheExistingChannel() {
        assertEquals(AppConfig.RAY_NG_CHANNEL_ID, NotificationManager.channelIdFor(hidden = false))
    }

    @Test
    fun hiddenModeUsesItsOwnChannel() {
        // A separate channel is what lets the user switch the hidden one off without losing the
        // normal one, so turning the option back off shows the notification again.
        assertEquals(AppConfig.TIM3_HIDDEN_CHANNEL_ID, NotificationManager.channelIdFor(hidden = true))
        assertNotEquals(AppConfig.RAY_NG_CHANNEL_ID, AppConfig.TIM3_HIDDEN_CHANNEL_ID)
    }
}
