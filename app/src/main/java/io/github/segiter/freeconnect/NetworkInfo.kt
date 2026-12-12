package io.github.segiter.freeconnect

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.security.MessageDigest

data class NetworkChoice(val connection: Network?, val kind: NetworkKind, val profileIdentity: String? = null)

fun readNetwork(context: Context, previous: Network? = null): NetworkChoice {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    fun usable(network: Network): NetworkCapabilities? = manager.getNetworkCapabilities(network)
        ?.takeIf { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }

    val primary = manager.activeNetwork
    @Suppress("DEPRECATION")
    val network = primary?.takeIf { usable(it) != null }
        // While Android switches the default to the VPN, the physical network can still be usable.
        ?: previous?.takeIf { usable(it) != null }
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
    val identity = when (kind) {
        NetworkKind.CELLULAR -> runCatching {
            context.getSystemService(TelephonyManager::class.java)
                .createForSubscriptionId(SubscriptionManager.getDefaultDataSubscriptionId())
                .networkOperator.takeIf { it.matches(Regex("[0-9]{5,6}")) }
        }.getOrNull()
        NetworkKind.WIFI -> {
            val links = manager.getLinkProperties(network)
            val gateways = links?.routes.orEmpty().filter { it.isDefaultRoute }
                .mapNotNull { it.gateway?.takeUnless { gateway -> gateway.isAnyLocalAddress }?.hostAddress }
            if (gateways.isEmpty()) null else {
                val networkDetails = (gateways + links?.dnsServers.orEmpty().map { it.hostAddress })
                    .distinct().sorted().joinToString("|")
                MessageDigest.getInstance("SHA-256").digest(networkDetails.toByteArray())
                    .take(12).joinToString("") { "%02x".format(it) }
            }
        }
        else -> null
    }
    return NetworkChoice(network, kind, identity)
}
