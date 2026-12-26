package com.example.powerwatch

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

internal enum class SensorNetworkTransport(val label: String) {
    WIFI("Wi-Fi"),
    CELLULAR("Мобільна мережа"),
    ETHERNET("Ethernet"),
    VPN("VPN"),
    OTHER("Інша мережа"),
    NONE("Немає мережі"),
    UNKNOWN("Мережу не визначено")
}

internal data class SensorNetworkSnapshot(
    val transport: SensorNetworkTransport,
    val hasRoute: Boolean,
    val internet: Boolean = false,
    val validated: Boolean = false,
    val captivePortal: Boolean = false
) {
    // Android's validation tests a public endpoint. A reachable private server can work without it.
    val canTryDelivery: Boolean get() = hasRoute || transport == SensorNetworkTransport.UNKNOWN
}

internal class SensorNetwork(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun snapshot(): SensorNetworkSnapshot {
        val manager = connectivity ?: return unknownNetwork
        return try {
            val active = manager.activeNetwork ?: return SensorNetworkSnapshot(SensorNetworkTransport.NONE, false)
            manager.getNetworkCapabilities(active)?.sensorSnapshot()
                ?: SensorNetworkSnapshot(SensorNetworkTransport.UNKNOWN, true)
        } catch (_: SecurityException) {
            unknownNetwork
        }
    }

    /**
     * Signal an initial route, a different route or recovery of an existing one.
     * Android controls which network a request uses, including VPN and mobile fallback.
     */
    fun watch(onRouteChange: () -> Unit): AutoCloseable {
        val manager = connectivity ?: return AutoCloseable {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            private var capabilities: SensorNetworkSnapshot? = null
            private var blocked = false

            override fun onAvailable(network: Network) {
                current = network
                capabilities = null
                blocked = false
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (current != network) return
                val next = networkCapabilities.sensorSnapshot()
                val previous = capabilities
                capabilities = next
                if (!blocked && (previous == null || next.transport != previous.transport ||
                        next.internet && !previous.internet || next.validated && !previous.validated ||
                        previous.captivePortal && !next.captivePortal)
                ) onRouteChange()
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (current != network) return
                val regained = this.blocked && !blocked
                this.blocked = blocked
                if (regained && capabilities != null) onRouteChange()
            }

            override fun onLost(network: Network) {
                if (current == network) {
                    current = null
                    capabilities = null
                    blocked = false
                }
            }
        }
        return try {
            manager.registerDefaultNetworkCallback(callback)
            AutoCloseable { manager.unregisterNetworkCallback(callback) }
        } catch (_: RuntimeException) {
            // Periodic and manual delivery still work if callback registration is unavailable.
            AutoCloseable {}
        }
    }
}

private val unknownNetwork = SensorNetworkSnapshot(SensorNetworkTransport.UNKNOWN, false)

private fun NetworkCapabilities.sensorSnapshot(): SensorNetworkSnapshot {
    val transport = when {
        hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> SensorNetworkTransport.VPN
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> SensorNetworkTransport.WIFI
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> SensorNetworkTransport.CELLULAR
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> SensorNetworkTransport.ETHERNET
        else -> SensorNetworkTransport.OTHER
    }
    return SensorNetworkSnapshot(
        transport,
        hasRoute = true,
        internet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        validated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        captivePortal = hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
    )
}
