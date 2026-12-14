package app.mbrowser.engine

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.mbrowser.core.data.R
import java.net.HttpURLConnection
import java.net.Proxy

private const val ROUTE_RECHECK_INTERVAL_NS = 250_000_000L

/** A second route is offered only while the default connection is a validated Wi-Fi network. */
@Suppress("DEPRECATION")
fun ConnectivityManager.secondaryDownloadNetwork(): HttpFileTransfer.SecondaryNetwork? {
    val wifi = activeNetwork?.takeIf { isDirectWifiNetwork(it) } ?: return null
    val mobile = allNetworks.firstOrNull { isDirectCellularNetwork(it) } ?: return null

    fun isAvailable(): Boolean =
        isDirectWifiNetwork(wifi) &&
            getNetworkCapabilities(mobile)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    var lastCheck = 0L
    var available = true
    return HttpFileTransfer.SecondaryNetwork(
        open = { url ->
            if (!isAvailable()) {
                throw java.io.IOException(dataStr(R.string.net_secondary_unavailable, "Secondary network is unavailable"))
            }
            mobile.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
        },
        available = {
            synchronized(mobile) {
                val now = System.nanoTime()
                if (lastCheck == 0L || now - lastCheck >= ROUTE_RECHECK_INTERVAL_NS) {
                    available = isAvailable()
                    lastCheck = now
                }
                available
            }
        },
    )
}

@Suppress("DEPRECATION")
private fun ConnectivityManager.isDirectWifiNetwork(network: Network): Boolean {
    val capabilities = getNetworkCapabilities(network) ?: return false
    return activeNetwork == network &&
        defaultProxy == null &&
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
}

@Suppress("DEPRECATION")
private fun ConnectivityManager.isDirectCellularNetwork(network: Network): Boolean {
    val capabilities = getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        getLinkProperties(network)?.httpProxy == null
}
