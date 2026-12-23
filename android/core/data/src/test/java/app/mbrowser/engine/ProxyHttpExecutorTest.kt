package app.mbrowser.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.Principal
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSessionContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

class ProxyHttpExecutorTest {

    @Test
    fun httpsPostThroughAuthenticatedHttpProxySendsPreemptiveConnectAndDecodesChunkedAudio() {
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x11, 0x22, 0x33, 0x44, 0x55)
        val capturedConnectHeaders = AtomicReference<String>("")
        val capturedInnerRequest = AtomicReference<String>("")
        val capturedInnerBody = AtomicReference<String>("")
        val serverDone = CountDownLatch(1)

        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val proxyThread = thread(isDaemon = true) {
            try {
                serverSocket.accept().use { client ->
                    val input = client.getInputStream()
                    val output = client.getOutputStream()

                    val connectHead = readHttpHeaderBlock(input)
                    capturedConnectHeaders.set(connectHead)
                    val firstLine = connectHead.lineSequence().firstOrNull().orEmpty()
                    val hasPreemptiveAuth = connectHead.lineSequence()
                        .any { it.equals("Proxy-Authorization: Basic dXNlcjpwYXNz", ignoreCase = true) }

                    if (!firstLine.startsWith("CONNECT api.fish.audio:443 ") || !hasPreemptiveAuth) {
                        val html = "<html><head><title>407 Proxy Authentication Required</title></head></html>"
                        val err = buildString {
                            append("HTTP/1.1 407 Proxy Authentication Required\r\n")
                            append("Content-Type: text/html\r\n")
                            append("Content-Length: ").append(html.length).append("\r\n")
                            append("Connection: close\r\n\r\n")
                            append(html)
                        }
                        output.write(err.toByteArray(Charsets.ISO_8859_1))
                        output.flush()
                        return@thread
                    }

                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.flush()

                    val innerHead = readHttpHeaderBlock(input)
                    capturedInnerRequest.set(innerHead)
                    val contentLength = innerHead.lineSequence()
                        .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                    val bodyBuf = ByteArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val n = input.read(bodyBuf, readTotal, contentLength - readTotal)
                        if (n < 0) break
                        readTotal += n
                    }
                    capturedInnerBody.set(bodyBuf.toString(Charsets.UTF_8))

                    // Respond using HTTP/1.1 Transfer-Encoding: chunked in two chunks
                    val chunk1 = fakeMp3.copyOfRange(0, 4)
                    val chunk2 = fakeMp3.copyOfRange(4, fakeMp3.size)
                    val respOut = ByteArrayOutputStream()
                    val respHeaders = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: audio/mpeg\r\n")
                        append("Transfer-Encoding: chunked\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    respOut.write(respHeaders.toByteArray(Charsets.ISO_8859_1))
                    respOut.write("${chunk1.size.toString(16)}\r\n".toByteArray(Charsets.ISO_8859_1))
                    respOut.write(chunk1)
                    respOut.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                    respOut.write("${chunk2.size.toString(16)}\r\n".toByteArray(Charsets.ISO_8859_1))
                    respOut.write(chunk2)
                    respOut.write(listOf("", "0", "", "").joinToString("\r\n").toByteArray(Charsets.ISO_8859_1))
                    output.write(respOut.toByteArray())
                    output.flush()
                }
            } finally {
                serverDone.countDown()
            }
        }

        try {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", serverSocket.localPort),
            )
            val response = ProxyHttpExecutor.post(
                url = "https://api.fish.audio/v1/tts",
                headers = mapOf(
                    "Authorization" to "Bearer fish-key-123",
                    "Content-Type" to "application/json",
                    "model" to "s1",
                ),
                bodyBytes = """{"text":"Привет"}""".toByteArray(Charsets.UTF_8),
                proxy = proxy,
                proxyCredentials = HttpProxyCredentials("user", "pass"),
                sslSocketFactory = PassthroughSslSocketFactory(),
                hostnameVerifier = HostnameVerifier { _, _ -> true },
            )

            assertTrue(serverDone.await(5, TimeUnit.SECONDS))
            assertEquals(200, response.statusCode)
            assertEquals("audio/mpeg", response.headers["content-type"])
            assertArrayEquals(fakeMp3, response.bodyBytes)

            val connect = capturedConnectHeaders.get()
            assertTrue(connect.startsWith("CONNECT api.fish.audio:443 HTTP/1.1"))
            assertTrue(connect.contains("Proxy-Authorization: Basic dXNlcjpwYXNz"))

            val innerReq = capturedInnerRequest.get()
            assertTrue(innerReq.startsWith("POST /v1/tts HTTP/1.1"))
            assertTrue(innerReq.contains("Host: api.fish.audio"))
            assertTrue(innerReq.contains("Authorization: Bearer fish-key-123"))
            assertTrue(innerReq.contains("model: s1"))
            assertEquals("""{"text":"Привет"}""", capturedInnerBody.get())
        } finally {
            serverSocket.close()
            proxyThread.join(2000)
        }
    }

    @Test
    fun httpsPostThroughHttpProxySurfacesCleanErrorOn407WithHtmlBody() {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val proxyThread = thread(isDaemon = true) {
            serverSocket.accept().use { client ->
                readHttpHeaderBlock(client.getInputStream())
                val html = "<html><head><title>407 Proxy Authentication Required</title></head></html>"
                val resp = buildString {
                    append("HTTP/1.1 407 Proxy Authentication Required\r\n")
                    append("Content-Type: text/html\r\n")
                    append("Content-Length: ").append(html.length).append("\r\n")
                    append("Connection: close\r\n\r\n")
                    append(html)
                }
                client.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                client.getOutputStream().flush()
            }
        }

        try {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", serverSocket.localPort),
            )
            var thrown: IOException? = null
            try {
                ProxyHttpExecutor.post(
                    url = "https://api.fish.audio/v1/tts",
                    headers = mapOf("Content-Type" to "application/json"),
                    bodyBytes = "{}".toByteArray(Charsets.UTF_8),
                    proxy = proxy,
                    proxyCredentials = HttpProxyCredentials("wrong", "creds"),
                    sslSocketFactory = PassthroughSslSocketFactory(),
                    hostnameVerifier = HostnameVerifier { _, _ -> true },
                )
            } catch (e: IOException) {
                thrown = e
            }
            assertNotNull(thrown)
            val msg = thrown!!.message.orEmpty()
            assertTrue("Expected 407 in message, got: $msg", "407" in msg)
            assertTrue("Should not fail with <html> status line, got: $msg", !msg.contains("<html>"))
        } finally {
            serverSocket.close()
            proxyThread.join(2000)
        }
    }

    @Test
    fun httpsPostDecodesGzipAndInterim100ContinueResponses() {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val jsonPayload = """{"choices":[{"message":{"content":"ok"}}]}"""
        val gzippedPayload = ByteArrayOutputStream().use { baos ->
            GZIPOutputStream(baos).use { it.write(jsonPayload.toByteArray(Charsets.UTF_8)) }
            baos.toByteArray()
        }

        val proxyThread = thread(isDaemon = true) {
            serverSocket.accept().use { client ->
                val input = client.getInputStream()
                val output = client.getOutputStream()
                readHttpHeaderBlock(input)
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()

                val innerHead = readHttpHeaderBlock(input)
                val len = innerHead.lineSequence()
                    .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                val sink = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = input.read(sink, read, len - read)
                    if (n < 0) break
                    read += n
                }

                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                val respHead = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Encoding: gzip\r\n")
                    append("Content-Length: ").append(gzippedPayload.size).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(respHead.toByteArray(Charsets.ISO_8859_1))
                output.write(gzippedPayload)
                output.flush()
            }
        }

        try {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", serverSocket.localPort),
            )
            val response = ProxyHttpExecutor.post(
                url = "https://openrouter.ai/api/v1/chat/completions",
                headers = mapOf("Content-Type" to "application/json"),
                bodyBytes = """{"model":"gpt-4o"}""".toByteArray(Charsets.UTF_8),
                proxy = proxy,
                proxyCredentials = null,
                sslSocketFactory = PassthroughSslSocketFactory(),
                hostnameVerifier = HostnameVerifier { _, _ -> true },
            )
            assertEquals(200, response.statusCode)
            assertEquals(jsonPayload, response.bodyBytes.toString(Charsets.UTF_8))
        } finally {
            serverSocket.close()
            proxyThread.join(2000)
        }
    }

    @Test
    fun httpProxyAuthenticationSupportsUnresolvedAddressAndSocks5() {
        val unresolved = InetSocketAddress.createUnresolved("proxy.example.local", 1080)
        val proxy = Proxy(Proxy.Type.SOCKS, unresolved)
        HttpProxyAuthentication.use(proxy, HttpProxyCredentials("alice", "s3cr3t")).use {
            val socksAuth = Authenticator.requestPasswordAuthentication(
                "proxy.example.local",
                null,
                1080,
                "SOCKS5",
                "SOCKS authentication",
                null,
                URL("https://api.fish.audio/v1/tts"),
                Authenticator.RequestorType.SERVER,
            )
            assertNotNull(socksAuth)
            assertEquals("alice", socksAuth!!.userName)
            assertEquals("s3cr3t", String(socksAuth.password))

            val httpProxyAuth = Authenticator.requestPasswordAuthentication(
                "proxy.example.local",
                null,
                1080,
                "http",
                "",
                "Basic",
                URL("https://api.fish.audio/v1/tts"),
                Authenticator.RequestorType.PROXY,
            )
            assertNotNull(httpProxyAuth)
            assertEquals("alice", httpProxyAuth!!.userName)
        }
    }

    private fun readHttpHeaderBlock(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (state < 4) {
            val b = input.read()
            if (b < 0) break
            buf.write(b)
            state = when (b) {
                '\r'.code -> if (state == 0 || state == 2) state + 1 else 1
                '\n'.code -> if (state == 1 || state == 3) state + 1 else 0
                else -> 0
            }
        }
        return buf.toString(Charsets.ISO_8859_1.name())
    }

    private class PassthroughSslSocketFactory(
        private val onSocketCreated: (PassthroughSslSocket) -> Unit = {},
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = emptyArray()
        override fun getSupportedCipherSuites(): Array<String> = emptyArray()
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            PassthroughSslSocket(s, host, port).also(onSocketCreated)
        override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
    }

    private class PassthroughSslSocket(
        private val delegate: Socket,
        private val targetHost: String,
        private val targetPort: Int,
    ) : SSLSocket() {
        var closed: Boolean = false
            private set
        private var params = SSLParameters()
        override fun getInputStream(): InputStream = delegate.getInputStream()
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun setSoTimeout(timeout: Int) {
            delegate.soTimeout = timeout
        }
        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun close() {
            closed = true
            delegate.close()
        }
        override fun getSSLParameters(): SSLParameters = params
        override fun setSSLParameters(params: SSLParameters) {
            this.params = params
        }
        override fun getSupportedCipherSuites(): Array<String> = emptyArray()
        override fun getEnabledCipherSuites(): Array<String> = emptyArray()
        override fun setEnabledCipherSuites(suites: Array<String>) {}
        override fun getSupportedProtocols(): Array<String> = arrayOf("TLSv1.3")
        override fun getEnabledProtocols(): Array<String> = arrayOf("TLSv1.3")
        override fun setEnabledProtocols(protocols: Array<String>) {}
        override fun getSession(): SSLSession = object : SSLSession {
            override fun getId(): ByteArray = ByteArray(0)
            override fun getSessionContext(): SSLSessionContext? = null
            override fun getCreationTime(): Long = 0L
            override fun getLastAccessedTime(): Long = 0L
            override fun invalidate() {}
            override fun isValid(): Boolean = true
            override fun putValue(name: String, value: Any) {}
            override fun getValue(name: String): Any? = null
            override fun removeValue(name: String) {}
            override fun getValueNames(): Array<String> = emptyArray()
            override fun getPeerCertificates(): Array<Certificate> = emptyArray()
            override fun getLocalCertificates(): Array<Certificate>? = null
            @Deprecated("Deprecated in Java")
            override fun getPeerCertificateChain(): Array<javax.security.cert.X509Certificate> = emptyArray()
            override fun getPeerPrincipal(): Principal? = null
            override fun getLocalPrincipal(): Principal? = null
            override fun getCipherSuite(): String = "TLS_AES_128_GCM_SHA256"
            override fun getProtocol(): String = "TLSv1.3"
            override fun getPeerHost(): String = targetHost
            override fun getPeerPort(): Int = targetPort
            override fun getPacketBufferSize(): Int = 16384
            override fun getApplicationBufferSize(): Int = 16384
        }
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener) {}
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener) {}
        override fun startHandshake() {}
        override fun setUseClientMode(mode: Boolean) {}
        override fun getUseClientMode(): Boolean = true
        override fun setNeedClientAuth(need: Boolean) {}
        override fun getNeedClientAuth(): Boolean = false
        override fun setWantClientAuth(want: Boolean) {}
        override fun getWantClientAuth(): Boolean = false
        override fun setEnableSessionCreation(flag: Boolean) {}
        override fun getEnableSessionCreation(): Boolean = true
    }

    @Test
    fun postRejectsCrLfInjectedOutboundHeadersBeforeSending() {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", serverSocket.localPort))
        try {
            val badKey = runCatching {
                ProxyHttpExecutor.post(
                    url = "https://example.com/v1/chat",
                    headers = mapOf("X-Test\r\nEvil: 1" to "ok"),
                    bodyBytes = "{}".toByteArray(),
                    proxy = proxy,
                )
            }
            val errKey = badKey.exceptionOrNull()
            assertTrue(errKey is IOException && errKey !is java.net.SocketTimeoutException)
            val badVal = runCatching {
                ProxyHttpExecutor.post(
                    url = "https://example.com/v1/chat",
                    headers = mapOf("Authorization" to "Bearer abc\r\nX-Injected: yes"),
                    bodyBytes = "{}".toByteArray(),
                    proxy = proxy,
                )
            }
            val errVal = badVal.exceptionOrNull()
            assertTrue(errVal is IOException && errVal !is java.net.SocketTimeoutException)
            assertFalse(errKey?.message.isNullOrBlank())
        } finally {
            serverSocket.close()
        }
    }

    @Test
    fun httpGetClientHandlesGzipHeadersRedirectsAndLimits() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val receivedAuth = AtomicReference<String>("")
        val worker = thread(isDaemon = true) {
            repeat(3) {
                runCatching {
                    server.accept().use { client ->
                        val head = readHttpHeaderBlock(client.getInputStream())
                        val firstLine = head.lineSequence().firstOrNull().orEmpty()
                        val authLine = head.lineSequence().firstOrNull { it.startsWith("Authorization:", true) }
                        if (authLine != null) receivedAuth.set(authLine.substringAfter(':').trim())
                        when {
                            "/redir" in firstLine -> {
                                val resp = listOf(
                                    "HTTP/1.1 302 Found",
                                    "Location: /feed.xml",
                                    "Content-Length: 0",
                                    "Connection: close",
                                    "",
                                    "",
                                ).joinToString("\r\n")
                                client.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                            }
                            "/feed.xml" in firstLine -> {
                                val gzOut = ByteArrayOutputStream()
                                GZIPOutputStream(gzOut).use { it.write("<feed><title>OPDS</title></feed>".toByteArray(Charsets.UTF_8)) }
                                val payload = gzOut.toByteArray()
                                val hdr = buildString {
                                    append("HTTP/1.1 200 OK\r\n")
                                    append("Content-Type: application/atom+xml\r\n")
                                    append("Content-Encoding: gzip\r\n")
                                    append("Content-Length: ").append(payload.size).append("\r\n")
                                    append("Connection: close\r\n\r\n")
                                }
                                client.getOutputStream().write(hdr.toByteArray(Charsets.ISO_8859_1))
                                client.getOutputStream().write(payload)
                            }
                            else -> {
                                val body = ByteArray(1024) { 0x41 }
                                val hdr = listOf(
                                    "HTTP/1.1 200 OK",
                                    "Content-Length: ${body.size}",
                                    "Connection: close",
                                    "",
                                    "",
                                ).joinToString("\r\n")
                                client.getOutputStream().write(hdr.toByteArray(Charsets.ISO_8859_1))
                                client.getOutputStream().write(body)
                            }
                        }
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val res = ProxyHttpGetClient.executeGet(
                url = "$base/redir",
                headers = mapOf("Authorization" to "Basic dGVzdDp0ZXN0"),
            )
            assertEquals(200, res.statusCode)
            assertEquals("$base/feed.xml", res.finalUrl)
            assertEquals("Basic dGVzdDp0ZXN0", receivedAuth.get())
            assertTrue(res.bodyBytes.decodeToString().contains("<feed><title>OPDS</title></feed>"))

            val overLimit = runCatching { ProxyHttpGetClient.executeGet("$base/big", maxBytes = 128) }
            assertTrue(overLimit.exceptionOrNull() is IOException)

            val crlf = runCatching { ProxyHttpGetClient.executeGet("$base/feed.xml", headers = mapOf("X-Bad\r\n" to "1")) }
            assertTrue(crlf.exceptionOrNull() is IllegalArgumentException)
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test
    fun crossOriginRedirectStripsAuthorizationAndCookieHeaders() {
        val originServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val targetServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val targetHeaders = AtomicReference("")
        val targetReady = CountDownLatch(1)
        val tTarget = thread(isDaemon = true) {
            targetServer.accept().use { sock ->
                val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                val lines = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                targetHeaders.set(lines.joinToString("\n"))
                val crlf = "${'\r'}${'\n'}"
                val body = "target-ok"
                val resp = listOf("HTTP/1.1 200 OK", "Content-Length: ${body.length}", "Connection: close", "", body)
                    .joinToString(crlf)
                sock.getOutputStream().write(resp.toByteArray())
                sock.getOutputStream().flush()
            }
            targetReady.countDown()
        }
        val tOrigin = thread(isDaemon = true) {
            originServer.accept().use { sock ->
                val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.count()
                val crlf = "${'\r'}${'\n'}"
                val location = "http://127.0.0.1:${targetServer.localPort}/landing"
                val resp = listOf("HTTP/1.1 302 Found", "Location: $location", "Content-Length: 0", "Connection: close", "", "")
                    .joinToString(crlf)
                sock.getOutputStream().write(resp.toByteArray())
                sock.getOutputStream().flush()
            }
        }
        try {
            val res = ProxyHttpGetClient.executeGet(
                url = "http://127.0.0.1:${originServer.localPort}/start",
                headers = mapOf(
                    "Authorization" to "Bearer secret-token",
                    "Proxy-Authorization" to "Basic c2VjcmV0",
                    "Cookie" to "session=secret",
                    "X-Safe" to "kept",
                ),
            )
            assertTrue(targetReady.await(2, TimeUnit.SECONDS))
            assertEquals(200, res.statusCode)
            assertEquals("target-ok", res.bodyBytes.decodeToString())
            val captured = targetHeaders.get().lowercase()
            assertFalse(captured.contains("authorization:"))
            assertFalse(captured.contains("proxy-authorization:"))
            assertFalse(captured.contains("cookie:"))
            assertTrue(captured.contains("x-safe: kept"))
        } finally {
            originServer.close()
            targetServer.close()
            tOrigin.join(2000)
            tTarget.join(2000)
        }
    }

    @Test
    fun httpsTunnelNormalizesQueryOnlyPathAndClosesSslSocketOnVerifierFailure() {
        val capturedInnerRequest = AtomicReference<String>("")
        val queryServer = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val queryThread = thread(isDaemon = true) {
            queryServer.accept().use { client ->
                val input = client.getInputStream()
                val output = client.getOutputStream()
                readHttpHeaderBlock(input)
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
                val innerHead = readHttpHeaderBlock(input)
                capturedInnerRequest.set(innerHead)
                val body = "ok"
                val resp = listOf(
                    "HTTP/1.1 200 OK",
                    "Content-Length: ${body.length}",
                    "Connection: close",
                    "",
                    body,
                ).joinToString("\r\n")
                output.write(resp.toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }
        }
        try {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", queryServer.localPort),
            )
            val resp = ProxyHttpExecutor.post(
                url = "https://api.fish.audio?foo=bar",
                headers = mapOf("Content-Type" to "application/json"),
                bodyBytes = "{}".toByteArray(Charsets.UTF_8),
                proxy = proxy,
                sslSocketFactory = PassthroughSslSocketFactory(),
                hostnameVerifier = HostnameVerifier { _, _ -> true },
            )
            assertEquals(200, resp.statusCode)
            assertTrue(
                "Expected normalized query-only path, got: ${capturedInnerRequest.get()}",
                capturedInnerRequest.get().startsWith("POST /?foo=bar HTTP/1.1"),
            )
        } finally {
            queryServer.close()
            queryThread.join(2000)
        }

        val createdSocket = AtomicReference<PassthroughSslSocket?>(null)
        val failServer = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val failThread = thread(isDaemon = true) {
            runCatching {
                failServer.accept().use { client ->
                    val input = client.getInputStream()
                    val output = client.getOutputStream()
                    readHttpHeaderBlock(input)
                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                }
            }
        }
        try {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", failServer.localPort),
            )
            val result = runCatching {
                ProxyHttpExecutor.post(
                    url = "https://api.fish.audio/v1/tts",
                    headers = mapOf("Content-Type" to "application/json"),
                    bodyBytes = "{}".toByteArray(Charsets.UTF_8),
                    proxy = proxy,
                    sslSocketFactory = PassthroughSslSocketFactory { createdSocket.set(it) },
                    hostnameVerifier = HostnameVerifier { _, _ -> false },
                )
            }
            assertTrue(result.exceptionOrNull() is javax.net.ssl.SSLPeerUnverifiedException)
            val sock = createdSocket.get()
            assertNotNull(sock)
            assertTrue(sock!!.closed)
        } finally {
            failServer.close()
            failThread.join(2000)
        }
    }
}
