package com.v2ray.ang.ui

import android.app.Application
import android.util.Base64
import android.util.Log
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.handler.HotspotShareServer.LanAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Base64 as JavaBase64

class HotspotViewModelTest {

    private lateinit var mockBase64: MockedStatic<Base64>
    private lateinit var mockLog: MockedStatic<Log>

    @BeforeEach
    fun setUp() {
        mockLog = mockStatic(Log::class.java, Mockito.RETURNS_DEFAULTS)
        mockBase64 = mockStatic(Base64::class.java)
        mockBase64.`when`<ByteArray> { Base64.decode(Mockito.anyString(), Mockito.anyInt()) }.thenAnswer {
            val flags = it.arguments[1] as Int
            val decoder = if (flags and Base64.URL_SAFE != 0) JavaBase64.getUrlDecoder() else JavaBase64.getDecoder()
            decoder.decode(it.arguments[0] as String)
        }
        mockBase64.`when`<String> { Base64.encodeToString(Mockito.any(ByteArray::class.java), Mockito.anyInt()) }.thenAnswer {
            JavaBase64.getEncoder().encodeToString(it.arguments[0] as ByteArray)
        }
    }

    @AfterEach
    fun tearDown() {
        mockLog.close()
        mockBase64.close()
    }

    private fun prefs(
        sharing: Boolean = true,
        addresses: List<LanAddress> = listOf(LanAddress("ap0", "192.168.43.1")),
        username: String? = "tim3",
        password: String? = "rahsia+/123",
    ): HotspotPrefs = mock {
        on { isSharing() } doReturn sharing
        on { proxyPort() } doReturn 10808
        on { infoPort() } doReturn 10809
        on { username() } doReturn username
        on { password() } doReturn password
        on { linkName() } doReturn "TIM3 Hotspot"
        on { localAddresses() } doReturn addresses
    }

    private val encoded = mutableListOf<String>()

    private fun viewModel(prefs: HotspotPrefs) =
        // Unconfined keeps the work on the test thread, where the static Base64 mock applies.
        HotspotViewModel(
            mock<Application>(),
            prefs,
            { text -> encoded.add(text); null },
            Dispatchers.Unconfined,
            Dispatchers.Unconfined,
        )

    @Test
    fun initialStateIsLoadingAndEmpty() {
        val state = viewModel(prefs()).state.value
        assertTrue(state.loading)
        assertFalse(state.loadFailed)
        assertFalse(state.sharing)
        assertTrue(state.entries.isEmpty())
        assertFalse(state.passwordSet)
    }

    @Test
    fun refreshBuildsOneEntryPerAddressWithBothCodes() = runBlocking {
        val prefs = prefs(
            addresses = listOf(
                LanAddress("ap0", "192.168.43.1"),
                LanAddress("wlan0", "10.0.0.5"),
                LanAddress("swlan0", "192.168.43.1"),
            )
        )
        val viewModel = viewModel(prefs)
        viewModel.refresh()

        val state = viewModel.state.value
        assertFalse(state.loading)
        assertFalse(state.loadFailed)
        assertTrue(state.sharing)
        assertEquals(10808, state.proxyPort)
        assertTrue(state.passwordSet)
        assertEquals(listOf("192.168.43.1", "10.0.0.5"), state.entries.map { it.ip })

        val first = state.entries.first()
        assertEquals("ap0", first.interfaceName)
        assertEquals("http://192.168.43.1:10809/", first.pageUrl)
        assertEquals(listOf(first.pageUrl, first.socksLink, first.iosLink), encoded.take(3))
        assertEquals(6, encoded.size)
    }

    @Test
    fun socksLinkWithLoginImportsBackAsTheSameServer() {
        val link = HotspotViewModel.socksLink("192.168.43.1", 10808, "tim3", "rahsia+/123", "TIM3 Hotspot")
        assertTrue(link.startsWith("socks://"))

        val parsed = SocksFmt.parse(link)
        assertNotNull(parsed)
        parsed!!
        assertEquals("192.168.43.1", parsed.server)
        assertEquals("10808", parsed.serverPort)
        assertEquals("tim3", parsed.username)
        assertEquals("rahsia+/123", parsed.password)
        assertEquals("TIM3 Hotspot", parsed.remarks)
    }

    @Test
    fun socksLinkWithoutLoginImportsWithNoUsername() {
        val link = HotspotViewModel.socksLink("192.168.43.1", 10808, null, null, "TIM3 Hotspot")
        val parsed = SocksFmt.parse(link)!!
        assertEquals("192.168.43.1", parsed.server)
        assertEquals("10808", parsed.serverPort)
        // An empty username makes the SOCKS outbound connect without a login.
        assertTrue(parsed.username.isNullOrEmpty())
    }

    @Test
    fun loginIsLeftOutWhenOnlyHalfIsSet() {
        val parsed = SocksFmt.parse(HotspotViewModel.socksLink("192.168.43.1", 10808, "tim3", null, "x"))!!
        assertTrue(parsed.username.isNullOrEmpty())
        assertNull(parsed.password?.takeIf { it.isNotEmpty() })
    }

    @Test
    fun refreshWhileNotSharingSkipsTheAddressWalk() = runBlocking {
        val prefs = prefs(sharing = false)
        val viewModel = viewModel(prefs)
        viewModel.refresh()

        val state = viewModel.state.value
        assertFalse(state.loading)
        assertFalse(state.sharing)
        assertTrue(state.entries.isEmpty())
        verify(prefs, never()).localAddresses()
        assertTrue(encoded.isEmpty())
    }

    @Test
    fun refreshWithNoAddressShowsEmptyNotLoading() = runBlocking {
        val viewModel = viewModel(prefs(addresses = emptyList(), username = null, password = null))
        viewModel.refresh()

        val state = viewModel.state.value
        assertFalse(state.loading)
        assertTrue(state.sharing)
        assertTrue(state.entries.isEmpty())
        assertFalse(state.passwordSet)
    }

    @Test
    fun refreshFailureIsLoggedAndShown() = runBlocking {
        val prefs = prefs()
        val error = IllegalStateException("mmkv")
        whenever(prefs.proxyPort()).thenThrow(error)
        val viewModel = viewModel(prefs)
        viewModel.refresh()

        val state = viewModel.state.value
        assertFalse(state.loading)
        assertTrue(state.loadFailed)
        verify(prefs).logFailure("read hotspot settings", error)
    }

    @Test
    fun setSharingSavesRestartsThenRefreshes() = runBlocking {
        val prefs = prefs()
        val viewModel = viewModel(prefs)

        assertTrue(viewModel.setSharing(true))

        inOrder(prefs) {
            verify(prefs).setSharing(true)
            verify(prefs).refreshWidgets()
            verify(prefs).restartService()
            verify(prefs).localAddresses()
        }
        assertTrue(viewModel.state.value.sharing)
        assertEquals(1, viewModel.state.value.entries.size)
    }

    @Test
    fun setSharingThatIsNotSavedKeepsStateAndDoesNotRestart() = runBlocking {
        val prefs = prefs(sharing = false)
        val error = IllegalStateException("disk")
        doThrow(error).whenever(prefs).setSharing(true)
        val viewModel = viewModel(prefs)
        viewModel.refresh()

        assertFalse(viewModel.setSharing(true))

        assertFalse(viewModel.state.value.sharing)
        verify(prefs, never()).restartService()
        verify(prefs, never()).refreshWidgets()
        verify(prefs).logFailure("save hotspot sharing", error)
    }

    @Test
    fun restartFailureStillCountsAsSaved() = runBlocking {
        val prefs = prefs()
        val error = IllegalStateException("no service")
        doThrow(error).whenever(prefs).restartService()
        val viewModel = viewModel(prefs)

        assertTrue(viewModel.setSharing(true))

        verify(prefs).logFailure(eq("restart VPN after hotspot sharing change"), eq(error))
        verify(prefs, never()).logFailure(eq("save hotspot sharing"), any())
        assertTrue(viewModel.state.value.sharing)
    }

    @Test
    fun shadowrocketLinkPutsLoginAndAddressInsideTheBase64() {
        val link = HotspotViewModel.shadowrocketSocksLink("192.168.43.1", 10808, "tim3", "rahsia+/123", "TIM3 Hotspot")
        assertTrue(link.startsWith("socks://"))
        val base64 = link.removePrefix("socks://").substringBefore('?')
        assertEquals("tim3:rahsia+/123@192.168.43.1:10808", String(JavaBase64.getDecoder().decode(base64)))
        assertEquals("method=auto", link.substringAfter('?').substringBefore('#'))
        assertEquals("TIM3%20Hotspot", link.substringAfter('#'))
    }

    @Test
    fun shadowrocketLinkWithoutLoginHoldsOnlyTheAddress() {
        val link = HotspotViewModel.shadowrocketSocksLink("192.168.43.1", 10808, null, null, "x")
        val base64 = link.removePrefix("socks://").substringBefore('?')
        assertEquals("192.168.43.1:10808", String(JavaBase64.getDecoder().decode(base64)))
    }

    @Test
    fun shadowrocketLinkLeavesOutAHalfLogin() {
        val link = HotspotViewModel.shadowrocketSocksLink("10.0.0.5", 1080, "tim3", null, "x")
        val base64 = link.removePrefix("socks://").substringBefore('?')
        assertEquals("10.0.0.5:1080", String(JavaBase64.getDecoder().decode(base64)))
    }

    @Test
    fun widgetRefreshFailureStillRestartsAndCountsAsSaved() = runBlocking {
        val prefs = prefs()
        val error = IllegalStateException("no widget host")
        doThrow(error).whenever(prefs).refreshWidgets()
        val viewModel = viewModel(prefs)

        assertTrue(viewModel.setSharing(true))

        verify(prefs).logFailure("refresh hotspot widget", error)
        verify(prefs).restartService()
        assertTrue(viewModel.state.value.sharing)
    }
}
