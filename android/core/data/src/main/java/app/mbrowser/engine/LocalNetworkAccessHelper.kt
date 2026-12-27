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
        val normalized = rawHost.trim().removeSurrounding("[", "]").trimEnd('.').lowercase(Locale.ROOT)
        val host = normalized.substringBefore('%')
        if (host.isEmpty() || host in loopbackHosts) return false
        if (host.endsWith(".local")) return true
        if (':' in host) return isPrivateIpv6Literal(host)
        val v4 = NetworkAddressPolicy.parseIpv4LiteralBytesOrNull(host) ?: return false
        return isPrivateIpv4(v4[0].toInt() and BYTE_MASK, v4[1].toInt() and BYTE_MASK)
    }

    private fun isPrivateIpv6Literal(host: String): Boolean {
        val mapped = extractIpv4EmbeddedOctets(host)
        if (mapped != null) return isPrivateIpv4(mapped.first, mapped.second)
        val firstPart = host.substringBefore(':')
        if (firstPart.isEmpty()) return false
        val firstHextet = firstPart.toIntOrNull(HEX_RADIX) ?: return false
        val isNat64Local = host.startsWith("64:ff9b:1:")
        return isNat64Local ||
            (firstHextet and IPV6_LINK_LOCAL_MASK) == IPV6_LINK_LOCAL_PREFIX ||
            (firstHextet and IPV6_ULA_MASK) == IPV6_ULA_PREFIX
    }

    private fun extractIpv4EmbeddedOctets(host: String): Pair<Int, Int>? {
        val mappedTail = extractTailAfterMarker(host, "::ffff:0:")
            ?: extractTailAfterMarker(host, "::ffff:")
            ?: extractTailAfterMarker(host, "::0:ffff:")
            ?: extractExpandedMappedOrTranslatedTail(host)
        if (mappedTail != null) return parseMappedIpv4Tail(mappedTail)
        val addr = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return null
        val bytes = addr.address
        if (bytes.size == IPV6_BYTES && (0 until V4_COMPAT_ZERO_BYTES).all { bytes[it].toInt() == 0 }) {
            val a = bytes[V4_COMPAT_ZERO_BYTES].toInt() and BYTE_MASK
            val b = bytes[V4_COMPAT_ZERO_BYTES + 1].toInt() and BYTE_MASK
            return if (a != OCTET_127 && a != 0) a to b else null
        }
        return null
    }

    private fun extractTailAfterMarker(host: String, marker: String): String? {
        val idx = host.indexOf(marker)
        if (idx < 0) return null
        val prefix = host.substring(0, idx)
        val zerosOnly = prefix.isEmpty() ||
            prefix.split(':').all { it.isEmpty() || it.toIntOrNull(HEX_RADIX) == 0 }
        return if (zerosOnly) host.substring(idx + marker.length) else null
    }

    private fun extractExpandedMappedOrTranslatedTail(host: String): String? {
        val groups = host.split(':')
        val isExpandedMapped = groups.size >= MIN_EXPANDED_IPV6_MAPPED_GROUPS &&
            groups.take(IPV6_ZERO_GROUPS_BEFORE_FFFF).all { it.toIntOrNull(HEX_RADIX) == 0 } &&
            groups[IPV6_ZERO_GROUPS_BEFORE_FFFF].toIntOrNull(HEX_RADIX) == IPV6_FFFF_HEXTET
        if (isExpandedMapped) return groups.drop(IPV6_ZERO_GROUPS_BEFORE_FFFF + 1).joinToString(":")
        val isExpandedTranslated = groups.size >= MIN_EXPANDED_IPV6_TRANSLATED_GROUPS &&
            groups.take(IPV6_ZERO_GROUPS_BEFORE_TRANSLATED).all { it.toIntOrNull(HEX_RADIX) == 0 } &&
            groups[IPV6_ZERO_GROUPS_BEFORE_TRANSLATED].toIntOrNull(HEX_RADIX) == IPV6_FFFF_HEXTET &&
            groups[IPV6_ZERO_GROUPS_BEFORE_TRANSLATED + 1].toIntOrNull(HEX_RADIX) == 0
        return if (isExpandedTranslated) groups.drop(IPV6_ZERO_GROUPS_BEFORE_TRANSLATED + 2).joinToString(":") else null
    }

    private fun parseMappedIpv4Tail(tail: String): Pair<Int, Int>? =
        if ('.' in tail) parseMappedDottedIpv4(tail) else parseMappedHexIpv4(tail)

    private fun parseMappedDottedIpv4(tail: String): Pair<Int, Int>? {
        val bytes = NetworkAddressPolicy.parseIpv4LiteralBytesOrNull(tail) ?: return null
        return (bytes[0].toInt() and BYTE_MASK) to (bytes[1].toInt() and BYTE_MASK)
    }

    private fun parseMappedHexIpv4(tail: String): Pair<Int, Int>? {
        val hexParts = tail.split(':')
        val hi = if (hexParts.size == 2) hexParts[0].toIntOrNull(HEX_RADIX) else null
        val lo = if (hexParts.size == 2) hexParts[1].toIntOrNull(HEX_RADIX) else null
        val valid = hi != null && lo != null && hi in 0..MAX_HEXTET && lo in 0..MAX_HEXTET
        return if (valid) ((hi shr BITS_PER_BYTE) and MAX_IPV4_OCTET) to (hi and MAX_IPV4_OCTET) else null
    }

    private const val HEX_RADIX = 16
    private const val BYTE_MASK = 0xFF
    private const val BITS_PER_BYTE = 8
    private const val MAX_HEXTET = 0xFFFF
    private const val IPV6_BYTES = 16
    private const val V4_COMPAT_ZERO_BYTES = 12
    private const val IPV6_LINK_LOCAL_MASK = 0xFFC0
    private const val IPV6_LINK_LOCAL_PREFIX = 0xFE80
    private const val IPV6_ULA_MASK = 0xFE00
    private const val IPV6_ULA_PREFIX = 0xFC00
    private const val IPV6_ZERO_GROUPS_BEFORE_FFFF = 5
    private const val IPV6_ZERO_GROUPS_BEFORE_TRANSLATED = 4
    private const val IPV6_FFFF_HEXTET = 0xFFFF
    private const val MIN_EXPANDED_IPV6_MAPPED_GROUPS = 7
    private const val MIN_EXPANDED_IPV6_TRANSLATED_GROUPS = 8
    private const val OCTET_100 = 100
    private const val OCTET_127 = 127
    private const val CGNAT_MIN = 64
    private const val CGNAT_MAX = 127

    private fun isPrivateIpv4(a: Int, b: Int): Boolean = when (a) {
        OCTET_10 -> true
        OCTET_100 -> b in CGNAT_MIN..CGNAT_MAX
        OCTET_172 -> b in RFC1918_172_MIN..RFC1918_172_MAX
        OCTET_192 -> b == OCTET_168
        OCTET_169 -> b == OCTET_254
        else -> false
    }
}
