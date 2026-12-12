package app.mbrowser.engine

import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.Base64

class HttpProxyCredentials(val username: String, val password: String) {
    fun basicHeader(): String =
        "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
}

object HttpProxyAuthentication : Authenticator() {
    private data class Request(val address: InetSocketAddress, val credentials: HttpProxyCredentials)
    private val current = ThreadLocal<Request>()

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
        val request = current.get() ?: return null
        val isProxyRequest = requestorType == RequestorType.PROXY ||
            requestingProtocol.equals("SOCKS5", ignoreCase = true) ||
            requestingProtocol.equals("SOCKS", ignoreCase = true)
        if (!isProxyRequest || requestingPort != request.address.port) return null
        val expectedHost = request.address.hostString.removeSurrounding("[", "]")
        val hostMatches = requestingHost.isNullOrBlank() ||
            requestingHost.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true) ||
            requestingSite?.hostAddress?.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true) ||
            requestingSite?.hostName?.removeSurrounding("[", "]").equals(expectedHost, ignoreCase = true) ||
            (request.address.address != null && request.address.address == requestingSite)
        if (!hostMatches) return null
        return PasswordAuthentication(request.credentials.username, request.credentials.password.toCharArray())
    }
}
