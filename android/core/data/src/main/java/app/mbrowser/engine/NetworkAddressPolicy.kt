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
    private const val BITS_PER_BYTE = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val MAX_IPV4_PART_DEC = 255L
    private const val MAX_IPV4_32 = 0xFFFF_FFFFL
    private const val MAX_IPV4_24 = 0x00FF_FFFFL
    private const val MAX_IPV4_16 = 0x0000_FFFFL
    private const val HEX_RADIX = 16
    private const val OCTAL_RADIX = 8
    private const val V4_PARTS_1 = 1
    private const val V4_PARTS_2 = 2
    private const val V4_PARTS_3 = 3
    private const val V4_PARTS_4 = 4
    private const val V4_COMPAT_PREFIX_ZEROS = 12
    private const val V4_MAPPED_PREFIX_ZEROS = 10
    private const val V4_MAPPED_FF_IDX_1 = 10
    private const val V4_MAPPED_FF_IDX_2 = 11
    private const val V4_TRANSLATED_ZERO_PREFIX = 8
    private const val V4_TRANSLATED_FF_1 = 8
    private const val V4_TRANSLATED_FF_2 = 9
    private const val V4_TRANSLATED_ZERO_10 = 10
    private const val V4_TRANSLATED_ZERO_11 = 11
    private const val V4_MAPPED_OFFSET = 12
    private const val OCTET_0 = 0
    private const val OCTET_1 = 1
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
    private const val NAT64_LOCAL_B5 = 0x01
    private const val DISCARD_B0 = 0x01
    private const val DISCARD_ZERO_END = 8
    private const val V6_2001 = 0x20
    private const val V6_2001_B1 = 0x01
    private const val V6_2002_B1 = 0x02
    private const val V6_DB8_B2 = 0x0D
    private const val V6_DB8_B3 = 0xB8

    private val IPV4_LIKE_PART_REGEX = Regex("""^(?:0[xX][0-9a-fA-F]+|[0-9]+)$""")
    private val HEX_PART_REGEX = Regex("""^0[xX][0-9a-fA-F]+$""")
    private val OCTAL_PART_REGEX = Regex("""^0[0-7]+$""")
    private val DECIMAL_PART_REGEX = Regex("""^(?:0|[1-9][0-9]*)$""")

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
        val isSingleIntIp = isIpv4LikeHost(host)
        val hasSeparator = '.' in host || ':' in host
        val isBlockedSuffix = host == "localhost" || blockedSuffixes.any { host.endsWith(it) }
        val isReflection = reflectionDomains.any { host == it || host.endsWith(".$it") }
        return host.isEmpty() || (!hasSeparator && !isSingleIntIp) || isBlockedSuffix || isReflection
    }

    fun isIpv4LikeHost(rawHost: String): Boolean {
        val host = normalizeHost(rawHost)
        if (host.isEmpty() || ':' in host) return false
        val parts = host.split('.')
        return parts.size in V4_PARTS_1..V4_PARTS_4 && parts.all { IPV4_LIKE_PART_REGEX.matches(it) }
    }

    internal fun parseIpv4LiteralBytesOrNull(rawHost: String): ByteArray? {
        val host = normalizeHost(rawHost)
        if (!isIpv4LikeHost(host)) return null
        val nums = host.split('.').map { parseIpv4Part(it) ?: return null }
        val value = when (nums.size) {
            V4_PARTS_1 -> nums[0].takeIf { it in 0L..MAX_IPV4_32 }
            V4_PARTS_2 -> if (nums[0] in 0L..MAX_IPV4_PART_DEC && nums[1] in 0L..MAX_IPV4_24) {
                (nums[0] shl SHIFT_24) or nums[1]
            } else {
                null
            }
            V4_PARTS_3 -> if (nums[0] in 0L..MAX_IPV4_PART_DEC && nums[1] in 0L..MAX_IPV4_PART_DEC && nums[2] in 0L..MAX_IPV4_16) {
                (nums[0] shl SHIFT_24) or (nums[1] shl SHIFT_16) or nums[2]
            } else {
                null
            }
            V4_PARTS_4 -> if (nums.all { it in 0L..MAX_IPV4_PART_DEC }) {
                (nums[0] shl SHIFT_24) or (nums[1] shl SHIFT_16) or (nums[2] shl BITS_PER_BYTE) or nums[3]
            } else {
                null
            }
            else -> null
        } ?: return null
        return byteArrayOf(
            ((value shr SHIFT_24) and BYTE_MASK.toLong()).toByte(),
            ((value shr SHIFT_16) and BYTE_MASK.toLong()).toByte(),
            ((value shr BITS_PER_BYTE) and BYTE_MASK.toLong()).toByte(),
            (value and BYTE_MASK.toLong()).toByte(),
        )
    }

    private fun parseIpv4Part(part: String): Long? = when {
        HEX_PART_REGEX.matches(part) -> part.substring(2).toLongOrNull(HEX_RADIX)
        OCTAL_PART_REGEX.matches(part) -> part.substring(1).toLongOrNull(OCTAL_RADIX)
        DECIMAL_PART_REGEX.matches(part) -> part.toLongOrNull()
        else -> null
    }

    fun parseIpLiteralOrNull(rawHost: String): InetAddress? {
        val host = normalizeHost(rawHost)
        if (isIpv4LikeHost(host)) {
            val bytes = parseIpv4LiteralBytesOrNull(host) ?: return null
            return runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
        }
        return if (':' in host) runCatching { InetAddress.getByName(host) }.getOrNull() else null
    }

    fun isLexicallyPublicHost(rawHost: String): Boolean {
        val host = normalizeHost(rawHost)
        if (isDisallowedHostName(host)) return false
        if (isIpv4LikeHost(host)) {
            val bytes = parseIpv4LiteralBytesOrNull(host) ?: return false
            return !isNonPublicIpv4Bytes(bytes, 0)
        }
        if (':' !in host) return true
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
        return isIpv4CompatibleIpv6(bytes) ||
            isIpv4TranslatedIpv6(bytes) ||
            isScopedOrSpecialIpv6(bytes) ||
            isNat64DiscardOrTunnelIpv6(bytes)
    }

    private fun isScopedOrSpecialIpv6(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and BYTE_MASK
        val b1 = bytes[1].toInt() and BYTE_MASK
        val isUla = (b0 and ULA_MASK) == ULA_PREFIX
        val isLinkLocal = b0 == LINK_LOCAL_V6_B0 && (b1 and LINK_LOCAL_V6_MASK) == LINK_LOCAL_V6_PREFIX
        return isUla || isLinkLocal
    }

    private fun isNat64DiscardOrTunnelIpv6(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and BYTE_MASK
        val b1 = bytes[1].toInt() and BYTE_MASK
        val b2 = bytes[2].toInt() and BYTE_MASK
        val b3 = bytes[3].toInt() and BYTE_MASK
        val isNat64 = b0 == OCTET_0 && b1 == NAT64_B1 && b2 == NAT64_B2 && b3 == NAT64_B3
        val isDiscardOnly = b0 == DISCARD_B0 && (OCTET_1 until DISCARD_ZERO_END).all { bytes[it].toInt() == 0 }
        val is2001 = b0 == V6_2001 && b1 == V6_2001_B1
        val isTeredoOrDoc = is2001 && ((b2 == OCTET_0 && b3 == OCTET_0) || (b2 == V6_DB8_B2 && b3 == V6_DB8_B3))
        val is6to4 = b0 == V6_2001 && b1 == V6_2002_B1
        return isNat64 || isDiscardOnly || isTeredoOrDoc || is6to4
    }

    private fun isIpv4MappedIpv6(bytes: ByteArray): Boolean {
        val zerosOk = (0 until V4_MAPPED_PREFIX_ZEROS).all { bytes[it].toInt() == 0 }
        val ff1 = (bytes[V4_MAPPED_FF_IDX_1].toInt() and BYTE_MASK) == BYTE_MASK
        val ff2 = (bytes[V4_MAPPED_FF_IDX_2].toInt() and BYTE_MASK) == BYTE_MASK
        return zerosOk && ff1 && ff2
    }

    private fun isIpv4CompatibleIpv6(bytes: ByteArray): Boolean =
        (0 until V4_COMPAT_PREFIX_ZEROS).all { bytes[it].toInt() == 0 }

    private fun isIpv4TranslatedIpv6(bytes: ByteArray): Boolean {
        val zerosPrefix = (0 until V4_TRANSLATED_ZERO_PREFIX).all { bytes[it].toInt() == 0 }
        val ffOk = (bytes[V4_TRANSLATED_FF_1].toInt() and BYTE_MASK) == BYTE_MASK &&
            (bytes[V4_TRANSLATED_FF_2].toInt() and BYTE_MASK) == BYTE_MASK
        val zerosTail = bytes[V4_TRANSLATED_ZERO_10].toInt() == 0 && bytes[V4_TRANSLATED_ZERO_11].toInt() == 0
        return zerosPrefix && ffOk && zerosTail
    }
}
