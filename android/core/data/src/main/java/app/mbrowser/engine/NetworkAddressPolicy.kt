package app.mbrowser.engine

import java.net.InetAddress
import java.util.Locale

/**
 * Shared SSRF and non-public IP/hostname checks used by HTTPS downloads and offline agent navigation.
 */
object NetworkAddressPolicy {
    private const val IPV4_BYTES = 4
    private const val IPV6_BYTES = 16
    private const val BYTE_MASK = 0xFF
    private const val V4_MAPPED_PREFIX_ZEROS = 10
    private const val V4_MAPPED_FF_IDX_1 = 10
    private const val V4_MAPPED_FF_IDX_2 = 11
    private const val V4_MAPPED_OFFSET = 12
    private const val OCTET_0 = 0
    private const val OCTET_10 = 10
    private const val OCTET_100 = 100
    private const val OCTET_127 = 127
    private const val OCTET_169 = 169
    private const val OCTET_172 = 172
    private const val OCTET_192 = 192
    private const val OCTET_198 = 198
    private const val OCTET_203 = 203
    private const val OCTET_224 = 224
    private const val CGNAT_MIN = 64
    private const val CGNAT_MAX = 127
    private const val LINK_LOCAL_B = 254
    private const val RFC1918_172_MIN = 16
    private const val RFC1918_172_MAX = 31
    private const val RFC1918_192_B = 168
    private const val SIXTOFOUR_192_B = 88
    private const val SIXTOFOUR_192_C = 99
    private const val BENCHMARK_B1 = 18
    private const val BENCHMARK_B2 = 19
    private const val TEST_NET_2_B = 51
    private const val TEST_NET_2_C = 100
    private const val TEST_NET_3_C = 113
    private const val ULA_MASK = 0xFE
    private const val ULA_PREFIX = 0xFC
    private const val LINK_LOCAL_V6_B0 = 0xFE
    private const val LINK_LOCAL_V6_MASK = 0xC0
    private const val LINK_LOCAL_V6_PREFIX = 0x80
    private const val NAT64_B1 = 0x64
    private const val NAT64_B2 = 0xFF
    private const val NAT64_B3 = 0x9B
    private const val V6_2001 = 0x20
    private const val V6_2001_B1 = 0x01
    private const val V6_2002_B1 = 0x02
    private const val V6_DB8_B2 = 0x0D
    private const val V6_DB8_B3 = 0xB8

    private val blockedSuffixes = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".home.arpa",
        ".corp",
        ".intranet",
        ".lan",
    )

    private val reflectionDomains = listOf(
        "nip.io",
        "sslip.io",
        "xip.io",
        "localtest.me",
        "lvh.me",
        "vcap.me",
        "localho.st",
    )

    fun normalizeHost(rawHost: String): String =
        rawHost.trim().removeSurrounding("[", "]").trimEnd('.').lowercase(Locale.ROOT)

    fun isDisallowedHostName(rawHost: String): Boolean {
        val host = normalizeHost(rawHost)
        val hasSeparator = '.' in host || ':' in host
        val isBlockedSuffix = host == "localhost" || blockedSuffixes.any { host.endsWith(it) }
        val isReflection = reflectionDomains.any { host == it || host.endsWith(".$it") }
        return host.isEmpty() || !hasSeparator || isBlockedSuffix || isReflection
    }

    fun parseIpLiteralOrNull(rawHost: String): InetAddress? {
        val host = normalizeHost(rawHost)
        val isIpLike = ':' in host || host.all { it.isDigit() || it == '.' }
        return if (isIpLike) runCatching { InetAddress.getByName(host) }.getOrNull() else null
    }

    fun isLexicallyPublicHost(rawHost: String): Boolean {
        val host = normalizeHost(rawHost)
        if (isDisallowedHostName(host)) return false
        val isIpLike = ':' in host || host.all { it.isDigit() || it == '.' }
        if (!isIpLike) return true
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        return !isNonPublicAddress(addr)
    }

    fun isNonPublicAddress(addr: InetAddress): Boolean {
        if (isJdkSpecialAddress(addr)) return true
        val raw = addr.address
        return when (raw.size) {
            IPV4_BYTES -> isNonPublicIpv4Bytes(raw, 0)
            IPV6_BYTES -> isNonPublicIpv6Bytes(raw)
            else -> true
        }
    }

    private fun isJdkSpecialAddress(addr: InetAddress): Boolean =
        addr.isLoopbackAddress ||
            addr.isAnyLocalAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress

    private fun isNonPublicIpv4Bytes(bytes: ByteArray, off: Int): Boolean {
        val a = bytes[off].toInt() and BYTE_MASK
        val b = bytes[off + 1].toInt() and BYTE_MASK
        val c = bytes[off + 2].toInt() and BYTE_MASK
        return when (a) {
            OCTET_0, OCTET_10, OCTET_127 -> true
            OCTET_100 -> b in CGNAT_MIN..CGNAT_MAX
            OCTET_169 -> b == LINK_LOCAL_B
            OCTET_172 -> b in RFC1918_172_MIN..RFC1918_172_MAX
            OCTET_192 -> b == RFC1918_192_B || b == OCTET_0 || (b == SIXTOFOUR_192_B && c == SIXTOFOUR_192_C)
            OCTET_198 -> b == BENCHMARK_B1 || b == BENCHMARK_B2 || (b == TEST_NET_2_B && c == TEST_NET_2_C)
            OCTET_203 -> b == OCTET_0 && c == TEST_NET_3_C
            else -> a >= OCTET_224
        }
    }

    private fun isNonPublicIpv6Bytes(bytes: ByteArray): Boolean {
        if (isIpv4MappedIpv6(bytes)) return isNonPublicIpv4Bytes(bytes, V4_MAPPED_OFFSET)
        val b0 = bytes[0].toInt() and BYTE_MASK
        val b1 = bytes[1].toInt() and BYTE_MASK
        val b2 = bytes[2].toInt() and BYTE_MASK
        val b3 = bytes[3].toInt() and BYTE_MASK
        val isUla = (b0 and ULA_MASK) == ULA_PREFIX
        val isLinkLocal = b0 == LINK_LOCAL_V6_B0 && (b1 and LINK_LOCAL_V6_MASK) == LINK_LOCAL_V6_PREFIX
        val isNat64 = b0 == OCTET_0 && b1 == NAT64_B1 && b2 == NAT64_B2 && b3 == NAT64_B3
        val isDoc = b0 == V6_2001 && b1 == V6_2001_B1 && b2 == V6_DB8_B2 && b3 == V6_DB8_B3
        val is6to4 = b0 == V6_2001 && b1 == V6_2002_B1
        return isUla || isLinkLocal || isNat64 || isDoc || is6to4
    }

    private fun isIpv4MappedIpv6(bytes: ByteArray): Boolean {
        val zerosOk = (0 until V4_MAPPED_PREFIX_ZEROS).all { bytes[it].toInt() == 0 }
        val ff1 = (bytes[V4_MAPPED_FF_IDX_1].toInt() and BYTE_MASK) == BYTE_MASK
        val ff2 = (bytes[V4_MAPPED_FF_IDX_2].toInt() and BYTE_MASK) == BYTE_MASK
        return zerosOk && ff1 && ff2
    }
}
