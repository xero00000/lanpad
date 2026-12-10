package pad.lan.bridge.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.webrtc.NetworkChangeDetector

/**
 * Reports the phone's real Wi-Fi addresses. The stock detector registers a
 * broadcast receiver without the Android 14 export flag and aborts the process.
 * An empty stand-in gathers no addresses, so the console never reaches the phone.
 */
internal class LanNetworks(private val context: Context) : NetworkChangeDetector {
    override fun getCurrentConnectionType(): NetworkChangeDetector.ConnectionType {
        return snapshot().firstOrNull()?.type ?: NetworkChangeDetector.ConnectionType.CONNECTION_NONE
    }

    override fun supportNetworkCallback() = false

    override fun getActiveNetworkList(): List<NetworkChangeDetector.NetworkInformation> = snapshot()

    override fun destroy() {}

    private fun snapshot(): List<NetworkChangeDetector.NetworkInformation> {
        val found = enumerate()
        val lan = found.filter {
            it.type == NetworkChangeDetector.ConnectionType.CONNECTION_WIFI ||
                it.type == NetworkChangeDetector.ConnectionType.CONNECTION_ETHERNET
        }
        return if (lan.isNotEmpty()) lan else found
    }

    private fun enumerate(): List<NetworkChangeDetector.NetworkInformation> {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            val link = manager.getLinkProperties(network) ?: return@mapNotNull null
            val addresses = link.linkAddresses.mapNotNull { linkAddress ->
                val bytes = linkAddress.address?.address ?: return@mapNotNull null
                if (!usableIpv4(bytes)) return@mapNotNull null
                NetworkChangeDetector.IPAddress(bytes)
            }
            if (addresses.isEmpty()) return@mapNotNull null
            val type = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    NetworkChangeDetector.ConnectionType.CONNECTION_WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    NetworkChangeDetector.ConnectionType.CONNECTION_ETHERNET
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    NetworkChangeDetector.ConnectionType.CONNECTION_4G
                else -> NetworkChangeDetector.ConnectionType.CONNECTION_UNKNOWN
            }
            NetworkChangeDetector.NetworkInformation(
                link.interfaceName ?: "lan",
                type,
                NetworkChangeDetector.ConnectionType.CONNECTION_NONE,
                network.networkHandle,
                addresses.toTypedArray(),
            )
        }
    }

    companion object {
        fun ipv4(context: Context): String {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return ""
            val networks = manager.allNetworks.sortedBy { network ->
                val capabilities = manager.getNetworkCapabilities(network)
                when {
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 0
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 1
                    else -> 2
                }
            }
            for (network in networks) {
                val capabilities = manager.getNetworkCapabilities(network) ?: continue
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                val link = manager.getLinkProperties(network) ?: continue
                for (linkAddress in link.linkAddresses) {
                    val bytes = linkAddress.address?.address ?: continue
                    if (!usableIpv4(bytes)) continue
                    return linkAddress.address.hostAddress.orEmpty()
                }
            }
            return ""
        }

        private fun usableIpv4(bytes: ByteArray): Boolean {
            if (bytes.size != 4) return false
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            if (first == 0 || first == 127) return false
            if (first == 169 && second == 254) return false
            return true
        }
    }
}
