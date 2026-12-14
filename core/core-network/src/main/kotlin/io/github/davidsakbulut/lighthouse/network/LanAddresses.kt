package io.github.davidsakbulut.lighthouse.network

import java.net.Inet4Address
import java.net.NetworkInterface

data class LanAddress(val interfaceName: String, val ip: String) {
    fun url(port: Int) = "http://$ip:$port"
}

object LanAddresses {

    /**
     * IPv4 addresses other devices on the same network can reach, best candidate first:
     * Wi-Fi (wlan*) and the phone's own hotspot (ap*, swlan*) before anything else.
     */
    fun find(): List<LanAddress> {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        return interfaces
            .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            .filterNot { nif -> VIRTUAL_ADAPTERS.any { nif.displayName.orEmpty().contains(it, ignoreCase = true) } }
            .flatMap { nif ->
                nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress }
                    .map { LanAddress(nif.name, it.hostAddress) }
            }
            .sortedBy { priority(it.interfaceName) }
    }

    // Host-only adapters (desktop dev machines) that other devices on the Wi-Fi cannot reach.
    private val VIRTUAL_ADAPTERS = listOf("Virtual", "VMware", "Hyper-V", "WSL", "vEthernet")

    private fun priority(name: String): Int = when {
        name.startsWith("wlan") || name.startsWith("wireless") -> 0
        name.startsWith("ap") || name.startsWith("swlan") -> 1
        name.startsWith("eth") -> 2
        name.startsWith("rmnet") || name.startsWith("tun") -> 9
        else -> 5
    }
}
