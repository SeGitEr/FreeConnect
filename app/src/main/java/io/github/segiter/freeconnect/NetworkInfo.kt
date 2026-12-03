package io.github.segiter.freeconnect

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

data class NetworkChoice(val connection: Network?, val kind: NetworkKind)

fun readNetwork(context: Context): NetworkChoice {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    fun usable(network: Network): NetworkCapabilities? = manager.getNetworkCapabilities(network)
        ?.takeIf { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }

    val primary = manager.activeNetwork
    @Suppress("DEPRECATION")
    val network = primary?.takeIf { usable(it) != null }
        ?: manager.allNetworks.firstOrNull {
            usable(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    val capabilities = network?.let { usable(it) }
        ?: return NetworkChoice(null, NetworkKind.OFFLINE)
    val kind = when {
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WIFI
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkKind.CELLULAR
        else -> NetworkKind.OTHER
    }
    return NetworkChoice(network, kind)
}
