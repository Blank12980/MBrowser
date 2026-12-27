package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.mbrowser.core.data.R
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

private const val SOCKS5_VERSION = 0x05
private const val SOCKS5_AUTH_COUNT = 0x01
private const val SOCKS5_AUTH_NONE = 0x00
private const val SOCKS5_NO_ACCEPTABLE_METHOD = 0xFF
private const val DEFAULT_TOR_PROBE_TIMEOUT_MS = 2_500
private const val BYTE_MASK = 0xFF
private const val MAX_TCP_PORT = 65_535
private const val NANOS_PER_MS = 1_000_000L
private const val IPV4_LOOPBACK_OCTET = 127
private const val IPV6_BYTES = 16
private const val IPV6_LAST_BYTE_IDX = 15

data class TorProbeResult(
    val reachable: Boolean,
    val latencyMs: Long = 0L,
    val detail: String,
)

/**
 * Orbot / local Tor SOCKS5 (`127.0.0.1:9050`) probing and package integration helpers.
 * Uses local loopback handshake only so zero DNS queries leak before Orbot is confirmed.
 */
object TorTransportHelper {
    const val ORBOT_PACKAGE = "org.torproject.android"
    const val ORBOT_INSTALL_URL = "https://orbot.app/"
    const val DEFAULT_TOR_SOCKS_HOST = "127.0.0.1"
    const val DEFAULT_TOR_SOCKS_PORT = 9050

    private val loopbackHosts = setOf("127.0.0.1", "localhost", "::1")

    private fun resolveLoopbackAddressNoDns(cleanHost: String): InetAddress = when (cleanHost) {
        "::1" -> InetAddress.getByAddress(ByteArray(IPV6_BYTES).apply { this[IPV6_LAST_BYTE_IDX] = 1 })
        else -> InetAddress.getByAddress(byteArrayOf(IPV4_LOOPBACK_OCTET.toByte(), 0, 0, 1))
    }

    fun probeLocalSocks5(
        host: String = DEFAULT_TOR_SOCKS_HOST,
        port: Int = DEFAULT_TOR_SOCKS_PORT,
        timeoutMs: Int = DEFAULT_TOR_PROBE_TIMEOUT_MS,
    ): TorProbeResult {
        val cleanHost = host.trim().removeSurrounding("[", "]").lowercase(Locale.ROOT)
        if (cleanHost !in loopbackHosts || port !in 1..MAX_TCP_PORT) {
            return TorProbeResult(
                false,
                detail = dataStr(R.string.tor_bad_addr, "Invalid local Tor SOCKS5 address (%1\$s:%2\$d)", host, port),
            )
        }
        val startedNs = System.nanoTime()
        return try {
            Socket().use { socket ->
                val loopbackAddr = resolveLoopbackAddressNoDns(cleanHost)
                socket.connect(InetSocketAddress(loopbackAddr, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val out = socket.getOutputStream()
                out.write(
                    byteArrayOf(
                        SOCKS5_VERSION.toByte(),
                        SOCKS5_AUTH_COUNT.toByte(),
                        SOCKS5_AUTH_NONE.toByte(),
                    ),
                )
                out.flush()
                val input = socket.getInputStream()
                val ver = input.read()
                val method = input.read()
                val latencyMs = ((System.nanoTime() - startedNs) / NANOS_PER_MS).coerceAtLeast(1L)
                if (ver == SOCKS5_VERSION && method != -1 && (method and BYTE_MASK) != SOCKS5_NO_ACCEPTABLE_METHOD) {
                    val msg = dataStr(R.string.tor_active, "Tor SOCKS5 active (%1\$s:%2\$d · %3\$d ms)", cleanHost, port, latencyMs)
                    TorProbeResult(true, latencyMs, msg)
                } else {
                    val msg = dataStr(R.string.tor_no_reply, "Port %1\$s:%2\$d did not respond over SOCKS5", cleanHost, port)
                    TorProbeResult(false, latencyMs, msg)
                }
            }
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() }
                ?: dataStr(R.string.tor_conn_refused, "Connection refused")
            TorProbeResult(
                false,
                detail = dataStr(R.string.tor_not_detected, "Tor SOCKS5 not detected at %1\$s:%2\$d (%3\$s)", cleanHost, port, detail),
            )
        }
    }

    fun isOrbotInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getLaunchIntentForPackage(ORBOT_PACKAGE) != null
    }.getOrDefault(false)

    fun buildOrbotLaunchIntent(context: Context): Intent =
        context.packageManager.getLaunchIntentForPackage(ORBOT_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse(ORBOT_INSTALL_URL))
}
