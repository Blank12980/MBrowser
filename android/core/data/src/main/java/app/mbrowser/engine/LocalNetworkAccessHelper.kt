package app.mbrowser.engine

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.mbrowser.core.data.R
import java.util.Locale

private const val RFC1918_172_MIN = 16
private const val RFC1918_172_MAX = 31
private const val IPV4_OCTET_COUNT = 4
private const val MAX_IPV4_OCTET = 255
private const val OCTET_10 = 10
private const val OCTET_169 = 169
private const val OCTET_172 = 172
private const val OCTET_192 = 192
private const val OCTET_168 = 168
private const val OCTET_254 = 254

/**
 * Android 17 (`ACCESS_LOCAL_NETWORK`) runtime permission checks and private-LAN host classification
 * for local OPDS servers, LAN proxies, and local AI/OCR bridges.
 */
object LocalNetworkAccessHelper {
    const val ANDROID_17_SDK_INT = 37
    const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    private val loopbackHosts = setOf("localhost", "::1", "127.0.0.1")

    fun requiresRuntimePermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= ANDROID_17_SDK_INT

    fun isGranted(context: Context): Boolean {
        if (!requiresRuntimePermission()) return true
        return ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun statusSummary(context: Context): String = when {
        !requiresRuntimePermission() -> dataStr(
            R.string.lan_android_no_perm,
            "Android %1\$s (permission not required)",
            Build.VERSION.RELEASE,
        )
        isGranted(context) -> dataStr(R.string.lan_allowed, "Local network (LAN) access granted")
        else -> dataStr(
            R.string.lan_required,
            "ACCESS_LOCAL_NETWORK permission required for LAN proxies and OPDS",
        )
    }

    fun isPrivateLanHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").lowercase(Locale.ROOT)
        if (host.isEmpty() || host in loopbackHosts) return false
        if (host.endsWith(".local")) return true
        if (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) return true
        val parts = host.split('.')
        if (parts.size != IPV4_OCTET_COUNT) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..MAX_IPV4_OCTET }) return false
        return isPrivateIpv4(octets[0], octets[1])
    }

    private fun isPrivateIpv4(a: Int, b: Int): Boolean = when (a) {
        OCTET_10 -> true
        OCTET_172 -> b in RFC1918_172_MIN..RFC1918_172_MAX
        OCTET_192 -> b == OCTET_168
        OCTET_169 -> b == OCTET_254
        else -> false
    }
}
