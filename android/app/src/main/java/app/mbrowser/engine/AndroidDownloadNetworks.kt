package app.mbrowser.engine

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.Proxy

/** A second route is offered only while the default connection is a validated Wi-Fi network. */
@Suppress("DEPRECATION")
internal fun ConnectivityManager.secondaryDownloadNetwork(): HttpFileTransfer.SecondaryNetwork? {
    val wifi = activeNetwork ?: return null
    fun isDirectWifi(): Boolean {
        val capabilities = getNetworkCapabilities(wifi) ?: return false
        return activeNetwork == wifi && defaultProxy == null &&
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }
    if (!isDirectWifi()) return null
    val mobile = allNetworks.firstOrNull { network ->
        val capabilities = getNetworkCapabilities(network) ?: return@firstOrNull false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            getLinkProperties(network)?.httpProxy == null
    } ?: return null

    fun isAvailable(): Boolean =
        isDirectWifi() && getNetworkCapabilities(mobile)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    var lastCheck = 0L
    var available = true
    return HttpFileTransfer.SecondaryNetwork(
        open = { url ->
            if (!isAvailable()) throw java.io.IOException("Дополнительная сеть недоступна")
            mobile.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
        },
        available = {
            synchronized(mobile) {
                val now = System.nanoTime()
                if (lastCheck == 0L || now - lastCheck >= 250_000_000L) {
                    available = isAvailable()
                    lastCheck = now
                }
                available
            }
        },
    )
}
