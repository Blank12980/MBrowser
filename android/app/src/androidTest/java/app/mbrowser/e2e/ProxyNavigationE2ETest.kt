package app.mbrowser.e2e

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.data.DefaultData
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.viewmodel.MBrowserViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@LargeTest
class ProxyNavigationE2ETest {
    @get:Rule(order = 0)
    val clearStateRule = ClearBrowserStateRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun linkMenuSavesTargetWithoutNavigating() {
        compose.waitForBrowserReady()
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[MBrowserViewModel::class.java] }
        val siteProxyLabel = e2eString(R.string.pt_site_proxy)
        val siteRouteLabel = e2eString(R.string.menu_site_route)
        val inheritLabel = e2eString(R.string.site_inherit)
        val northProfileName = DefaultData.defaultProxyProfiles.first { it.id == "socks-nl" }.name
        val northRowLabel = "1. $northProfileName"
        val applyLabel = e2eString(R.string.common_apply)
        val tab = LocalLoopbackTestServer().use { server ->
            compose.runOnIdle { vm.tabs.navigateToInput("${server.baseUrl}/proxy-link") }
            compose.waitUntil(20_000) { vm.uiState.value.activeTab.title == "Proxy link ready" }
            val source = vm.uiState.value.activeTab
            longPressPage()
            compose.waitForText(siteProxyLabel)
            source
        }
        compose.onNodeWithText(siteProxyLabel, useUnmergedTree = true).performClick()
        compose.waitForText(siteRouteLabel)
        compose.onNodeWithText(inheritLabel, useUnmergedTree = true).performClick()
        compose.waitForText(northRowLabel)
        compose.onNodeWithText(northRowLabel, useUnmergedTree = true).performClick()
        compose.onNodeWithText(applyLabel, useUnmergedTree = true).performClick()
        compose.runOnIdle {
            val state = vm.uiState.value
            val rule = state.siteProxyRules.single()
            assertEquals("target.invalid", rule.domainPattern)
            assertEquals("socks-nl", rule.proxyProfileId)
            assertTrue(rule.proxyAllSubresources)
            assertEquals(tab.id, state.activeTab.id)
            assertEquals(tab.url, state.activeTab.url)
        }
    }

    private fun longPressPage() {
        val (x, y) = compose.runOnIdle {
            val root = compose.activity.window.decorView
            root.width / 2f to root.height / 2f
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN)
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 350L)
        send(MotionEvent.ACTION_UP)
    }

    @Test
    fun refusedProxyShowsAnErrorAndRetryUsesTheRecoveredEndpoint() {
        compose.waitForBrowserReady()
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[MBrowserViewModel::class.java] }
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        compose.runOnIdle {
            val profile = vm.privacy.addProxyProfile("Recovery", ProxyProtocol.HTTP, "127.0.0.1", port, "", "", "")
            vm.privacy.addSiteProxyRule("site.invalid", profile.id, true)
            vm.tabs.navigateToInput("http://site.invalid/page-recovery")
        }
        compose.waitUntil(30_000) { vm.uiState.value.activeTab.lastLoadError != null }
        val failed = vm.uiState.value.activeTab
        assertTrue(failed.lastLoadError, failed.lastErrorIsProxy)
        TestProxy(ProxyProtocol.HTTP, port).use { proxy ->
            compose.runOnIdle { vm.tabs.reloadActivePage() }
            compose.waitUntil(20_000) { proxy.hosts.contains("cdn.invalid") }
            assertTrue(proxy.hosts.contains("site.invalid"))
            assertEquals(null, vm.uiState.value.activeTab.lastLoadError)
        }
    }

    @Test
    fun httpAndSocksCarryDocumentAndThirdPartyScriptAcrossRouteChanges() {
        compose.waitForBrowserReady()
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[MBrowserViewModel::class.java] }
        for (protocol in listOf(ProxyProtocol.HTTP, ProxyProtocol.SOCKS5)) {
            TestProxy(protocol).use { proxy ->
                compose.runOnIdle {
                    val profile = vm.privacy.addProxyProfile("Test", protocol, "127.0.0.1", proxy.port, "", "", "")
                    vm.privacy.addSiteProxyRule("site.invalid", profile.id, true)
                    vm.tabs.navigateToInput("http://site.invalid/page-${protocol.name}")
                }
                compose.waitUntil(30_000) {
                    proxy.hosts.contains("cdn.invalid") || vm.uiState.value.activeTab.lastLoadError != null ||
                        proxy.errors.isNotEmpty()
                }
                val diagnostic = "$protocol hosts=${proxy.hosts}, errors=${proxy.errors}, page=${vm.uiState.value.activeTab.lastLoadError}"
                assertTrue(diagnostic, proxy.hosts.contains("site.invalid"))
                assertTrue(diagnostic, proxy.hosts.contains("cdn.invalid"))
                assertTrue(diagnostic, proxy.errors.isEmpty())
            }
        }
    }
}

/** No upstream connections. A SOCKS request must carry the name, never a locally resolved address. */
private class TestProxy(private val protocol: ProxyProtocol, bindPort: Int = 0) : AutoCloseable {
    private val server = ServerSocket(bindPort, 8, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newFixedThreadPool(4)
    val hosts = ConcurrentLinkedQueue<String>()
    val errors = ConcurrentLinkedQueue<String>()
    val port: Int get() = server.localPort

    init {
        workers.execute {
            while (!server.isClosed) {
                try {
                    val socket = server.accept()
                    workers.execute {
                        try {
                            socket.use(::respond)
                        } catch (error: IOException) {
                            if (!server.isClosed) errors.add(error.toString())
                        }
                    }
                } catch (error: IOException) {
                    if (!server.isClosed) errors.add(error.toString())
                    break
                }
            }
        }
    }

    private fun respond(socket: Socket) {
        socket.soTimeout = 5_000
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        if (protocol == ProxyProtocol.SOCKS5) {
            if (input.readUnsignedByte() != 5) throw IOException("Expected SOCKS5 greeting")
            input.readFully(ByteArray(input.readUnsignedByte()))
            out.write(byteArrayOf(5, 0))
            val header = ByteArray(4).also(input::readFully)
            if (!header.contentEquals(byteArrayOf(5, 1, 0, 3))) throw IOException("Expected SOCKS5 domain CONNECT")
            hosts.add(ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString())
            input.readUnsignedShort()
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
        }
        val reader = input.bufferedReader()
        val request = reader.readLine() ?: return
        if (protocol == ProxyProtocol.HTTP) hosts.add(request.substringAfter("http://").substringBefore('/'))
        while (!reader.readLine().isNullOrEmpty()) { /* Consume the remaining HTTP headers. */ }
        val page = request.contains("/page-")
        val body = if (page) "<html><script src='http://cdn.invalid/code.js'></script></html>" else "void 0;"
        val mime = if (page) "text/html" else "application/javascript"
        val response = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nCache-Control: no-store\r\n" +
            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
        out.write(response.toByteArray())
    }

    override fun close() {
        server.close()
        workers.shutdown()
        if (!workers.awaitTermination(6, TimeUnit.SECONDS)) workers.shutdownNow()
    }
}
