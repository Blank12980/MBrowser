package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException

class ProxyHttpFramingAndTransportTest {
    private fun streamOf(text: String): ByteArrayInputStream =
        ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1))

    @Test
    fun parseResponseFramingHandlesContentLengthChunkedAndRejectsAmbiguousHeaders() {
        val none = parseResponseFraming(emptyMap())
        assertEquals(false, none.isChunked)
        assertNull(none.contentLength)

        val cl = parseResponseFraming(mapOf("content-length" to "42"))
        assertEquals(42L, cl.contentLength)

        val dupCl = parseResponseFraming(mapOf("content-length" to "42, 42"))
        assertEquals(42L, dupCl.contentLength)

        val chunked = parseResponseFraming(mapOf("transfer-encoding" to "gzip, chunked"))
        assertTrue(chunked.isChunked)
        assertNull(chunked.contentLength)

        assertTrue(runCatching { parseResponseFraming(mapOf("transfer-encoding" to "chunked", "content-length" to "5")) }.isFailure)
        assertTrue(runCatching { parseResponseFraming(mapOf("transfer-encoding" to "chunked, gzip")) }.isFailure)
        assertTrue(runCatching { parseResponseFraming(mapOf("content-length" to "1, 2")) }.isFailure)
        assertTrue(runCatching { parseResponseFraming(mapOf("content-length" to "abc")) }.isFailure)
        assertTrue(runCatching { parseResponseFraming(mapOf("content-length" to "9999999999999999999999")) }.isFailure)
    }

    @Test
    fun statusLineAndHeadersParsingCoverInformationalResponsesAndErrors() {
        val crlf = "${'\r'}${'\n'}"
        assertEquals(200, readFinalStatusCode(streamOf("HTTP/1.1 100 Continue${crlf}X-Info: 1${crlf}${crlf}HTTP/1.1 200 OK${crlf}")))
        assertTrue(runCatching { readFinalStatusCode(streamOf("HTTP/1.1 101 Switching${crlf}${crlf}")) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { readFinalStatusCode(streamOf("")) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { parseHttpStatusCode("GARBAGE") }.exceptionOrNull() is IOException)
        assertTrue(runCatching { parseHttpStatusCode("HTTP/1.1 NaN OK") }.exceptionOrNull() is IOException)

        val hdrRaw = "Content-Type: text/plain${crlf}Set-Cookie: a=1${crlf}Set-Cookie: b=2${crlf}${crlf}"
        val headers = readResponseHeaders(streamOf(hdrRaw))
        assertEquals("text/plain", headers["content-type"])
        assertEquals("a=1, b=2", headers["set-cookie"])
    }

    @Test
    fun chunkedAndFixedLengthStreamsDecodeBytesAndFailOnTruncationOrOverflow() {
        assertEquals(10, parseChunkSizeHex("a;ext=1"))
        assertTrue(runCatching { parseChunkSizeHex("zzz") }.isFailure)

        val exact = readExactBytes(streamOf("hello"), 5L)
        assertEquals("hello", exact.toString(Charsets.UTF_8))
        assertEquals(0, readExactBytes(streamOf(""), 0L).size)
        assertTrue(runCatching { readExactBytes(streamOf("hi"), 5L) }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { readExactBytes(streamOf("hello"), 5L, maxBytes = 2) }.exceptionOrNull() is IOException)

        val bounded = readStreamBounded(streamOf("abcdef"), maxBytes = 10)
        assertEquals("abcdef", bounded.toString(Charsets.UTF_8))
        assertTrue(runCatching { readStreamBounded(streamOf("abcdef"), maxBytes = 3) }.exceptionOrNull() is IOException)

        val crlf = "${'\r'}${'\n'}"
        val chunkedRaw = "5${crlf}hello${crlf}6;ext=val${crlf} world${crlf}0${crlf}Trailer: x${crlf}${crlf}"
        assertEquals("hello world", readChunkedBody(streamOf(chunkedRaw)).toString(Charsets.UTF_8))
        assertTrue(runCatching { readChunkedBody(streamOf("5${crlf}hi")) }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { readChunkedBody(streamOf("5${crlf}hello${crlf}bad${crlf}")) }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { readChunkedBody(streamOf("5${crlf}hello${crlf}0${crlf}${crlf}"), maxBytes = 3) }.exceptionOrNull() is IOException)

        FixedLengthInputStream(streamOf("abcd"), 3L).use { stream ->
            assertEquals('a'.code, stream.read())
            val buf = ByteArray(4)
            assertEquals(2, stream.read(buf, 0, 4))
            assertEquals("bc", String(buf, 0, 2, Charsets.UTF_8))
            assertEquals(-1, stream.read())
            assertEquals(0, stream.read(buf, 0, 0))
        }
        assertTrue(
            runCatching {
                FixedLengthInputStream(streamOf("a"), 5L).use { s ->
                    s.read()
                    s.read()
                }
            }.exceptionOrNull() is EOFException,
        )

        ChunkedBodyInputStream(streamOf(chunkedRaw)).use { stream ->
            val first = stream.read()
            assertEquals('h'.code, first)
            val rest = stream.readBytes().toString(Charsets.UTF_8)
            assertEquals("ello world", rest)
            assertEquals(-1, stream.read())
        }
        assertTrue(runCatching { ChunkedBodyInputStream(streamOf("3${crlf}ab")).readBytes() }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { ChunkedBodyInputStream(streamOf("2${crlf}abNOPE")).readBytes() }.exceptionOrNull() is EOFException)
    }
}
