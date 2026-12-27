package app.mbrowser.engine

import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.util.Base64

class HttpProxyCredentials(val username: String, val password: String) {
    init {
        require(':' !in username) { "HTTP Basic auth username must not contain ':'" }
        require(username.none { it == '\r' || it == '\n' || it == '\u0000' }) {
            "HTTP Basic auth username contains invalid control characters"
        }
        require(password.none { it == '\r' || it == '\n' || it == '\u0000' }) {
            "HTTP Basic auth password contains invalid control characters"
        }
    }

    fun basicHeader(): String =
        "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
}

object HttpProxyAuthentication : Authenticator() {
    private data class Request(val address: InetSocketAddress, val credentials: HttpProxyCredentials)
    private val current = ThreadLocal<Request>()
    private val previousAuthenticator: Authenticator? = runCatching {
        Authenticator::class.java.getMethod("getDefault").invoke(null) as? Authenticator
    }.getOrNull()?.takeUnless { it === this }
    private val chainedRequestMethod = runCatching {
        Authenticator::class.java.getMethod(
            "requestPasswordAuthentication",
            Authenticator::class.java,
            String::class.java,
            InetAddress::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            String::class.java,
            URL::class.java,
            RequestorType::class.java,
        )
    }.getOrNull()

    init {
        setDefault(this)
    }

    fun use(proxy: Proxy, credentials: HttpProxyCredentials?): AutoCloseable {
        val previous = current.get()
        val address = proxy.address() as? InetSocketAddress
        if (address != null && credentials != null) current.set(Request(address, credentials))
        else current.remove()
        return AutoCloseable { if (previous == null) current.remove() else current.set(previous) }
    }

    override fun getPasswordAuthentication(): PasswordAuthentication? {
        val request = current.get() ?: return delegateToPrevious()
        val isProxyRequest = requestorType == RequestorType.PROXY ||
            requestingProtocol.equals("SOCKS5", ignoreCase = true) ||
            requestingProtocol.equals("SOCKS", ignoreCase = true)
        if (!isProxyRequest || requestingPort != request.address.port) return delegateToPrevious()
        val expectedHost = request.address.hostString.removeSurrounding("[", "]")
        val hasCandidateHost = !requestingHost.isNullOrBlank() || requestingSite != null
        val hostMatches = hasCandidateHost && (
            (!requestingHost.isNullOrBlank() &&
                requestingHost.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true)) ||
                requestingSite?.hostAddress?.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true) ||
                requestingSite?.hostName?.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true) ||
                (request.address.address != null && request.address.address == requestingSite)
            )
        if (!hostMatches) return delegateToPrevious()
        return PasswordAuthentication(request.credentials.username, request.credentials.password.toCharArray())
    }

    private fun delegateToPrevious(): PasswordAuthentication? {
        val prev = previousAuthenticator ?: return null
        val method = chainedRequestMethod ?: return null
        return runCatching {
            method.invoke(
                null,
                prev,
                requestingHost,
                requestingSite,
                requestingPort,
                requestingProtocol,
                requestingPrompt,
                requestingScheme,
                requestingURL,
                requestorType,
            ) as? PasswordAuthentication
        }.getOrNull()
    }
}
