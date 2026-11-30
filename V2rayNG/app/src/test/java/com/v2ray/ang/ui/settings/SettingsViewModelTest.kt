package com.v2ray.ang.ui.settings

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SettingsViewModelTest {
    @Test
    fun vpnSettingsVisibilityFollowsActivityAvailability() = runBlocking(Dispatchers.IO) {
        val packageManager = mock<PackageManager>()
        val application = mock<Application>()
        whenever(application.packageManager).thenReturn(packageManager)
        var activity: ComponentName? = null

        mockConstruction(Intent::class.java) { intent, context ->
            assertEquals(listOf(Settings.ACTION_VPN_SETTINGS), context.arguments())
            whenever(intent.resolveActivity(packageManager)).thenAnswer { activity }
        }.use {
            val viewModel = SettingsViewModel(application)
            assertFalse(viewModel.systemVpnSettingsAvailable.value)
            viewModel.refreshSystemVpnSettingsAvailability()
            assertFalse(viewModel.systemVpnSettingsAvailable.value)

            activity = mock<ComponentName>()
            viewModel.refreshSystemVpnSettingsAvailability()
            assertTrue(viewModel.systemVpnSettingsAvailable.value)

            activity = null
            viewModel.refreshSystemVpnSettingsAvailability()
            assertFalse(viewModel.systemVpnSettingsAvailable.value)
        }
    }

    private fun tim3ViewModel(prefs: Tim3ConnectionPrefs) = SettingsViewModel(mock<Application>(), prefs)

    @Test
    fun tim3InitialStateIsTheDefaults() {
        val viewModel = tim3ViewModel(mock())
        assertEquals(SettingsViewModel.Tim3ConnectionState(), viewModel.tim3Connection.value)
        assertTrue(viewModel.tim3Connection.value.autoReconnect)
        assertFalse(viewModel.tim3Connection.value.hideNotification)
        assertFalse(viewModel.tim3Connection.value.hiddenChannelOff)
    }

    @Test
    fun tim3RefreshReadsStoredValuesAndChannelState() = runBlocking(Dispatchers.IO) {
        val prefs = mock<Tim3ConnectionPrefs>()
        whenever(prefs.isAutoReconnectEnabled()).thenReturn(false)
        whenever(prefs.isNotificationHidden()).thenReturn(true)
        whenever(prefs.isHiddenChannelOff()).thenReturn(true)
        val viewModel = tim3ViewModel(prefs)

        viewModel.refreshTim3Connection()

        assertEquals(
            SettingsViewModel.Tim3ConnectionState(autoReconnect = false, hideNotification = true, hiddenChannelOff = true),
            viewModel.tim3Connection.value
        )
    }

    @Test
    fun tim3SavingUpdatesStateThenNotifiesDaemon() = runBlocking(Dispatchers.IO) {
        val prefs = mock<Tim3ConnectionPrefs>()
        val viewModel = tim3ViewModel(prefs)

        assertTrue(viewModel.setAutoReconnect(false))
        assertFalse(viewModel.tim3Connection.value.autoReconnect)
        assertTrue(viewModel.setHideNotification(true))
        assertTrue(viewModel.tim3Connection.value.hideNotification)

        inOrder(prefs) {
            verify(prefs).setAutoReconnectEnabled(false)
            verify(prefs).notifyDaemon()
            verify(prefs).setNotificationHidden(true)
            verify(prefs).notifyDaemon()
        }
    }

    @Test
    fun tim3FailedSaveKeepsStateAndSkipsDaemon() = runBlocking(Dispatchers.IO) {
        val prefs = mock<Tim3ConnectionPrefs>()
        val failure = IllegalStateException("disk full")
        doThrow(failure).whenever(prefs).setNotificationHidden(true)
        doThrow(failure).whenever(prefs).setAutoReconnectEnabled(false)
        val viewModel = tim3ViewModel(prefs)

        assertFalse(viewModel.setHideNotification(true))
        assertFalse(viewModel.setAutoReconnect(false))

        assertEquals(SettingsViewModel.Tim3ConnectionState(), viewModel.tim3Connection.value)
        verify(prefs, never()).notifyDaemon()
        verify(prefs).logFailure(eq("save hide-notification"), eq(failure))
        verify(prefs).logFailure(eq("save auto-reconnect"), eq(failure))
    }

    @Test
    fun tim3DaemonNotifyFailureStillKeepsSavedValue() = runBlocking(Dispatchers.IO) {
        val prefs = mock<Tim3ConnectionPrefs>()
        doThrow(IllegalStateException("no receiver")).whenever(prefs).notifyDaemon()
        val viewModel = tim3ViewModel(prefs)

        assertTrue(viewModel.setHideNotification(true))

        assertTrue(viewModel.tim3Connection.value.hideNotification)
        verify(prefs).logFailure(eq("notify daemon after save hide-notification"), any())
    }
}
