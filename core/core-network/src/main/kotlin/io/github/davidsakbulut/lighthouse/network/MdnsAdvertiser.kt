package io.github.davidsakbulut.lighthouse.network

import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Publishes `<hostName>.local` (an mDNS A record) plus an `_http._tcp` service, so computers,
 * Macs and iPhones on the same network can open `http://lighthouse.local:8080` instead of an IP.
 * Android's own browsers generally do not resolve `.local`, so callers should still show the IP.
 *
 * On Android the caller must hold a WifiManager.MulticastLock, or queries never reach us.
 */
class MdnsAdvertiser(
    /** A DNS label: lowercase letters, digits and hyphens, e.g. "lighthouse". */
    private val hostName: String,
    private val port: Int,
    private val serviceName: String,
) {
    @Volatile private var jmdns: JmDNS? = null

    /** Blocks while the name is probed on the network (about a second). */
    fun start(address: InetAddress) {
        stop()
        val dns = JmDNS.create(address, hostName)
        dns.registerService(ServiceInfo.create("_http._tcp.local.", serviceName, port, "path=/"))
        jmdns = dns
    }

    fun stop() {
        val dns = jmdns ?: return
        jmdns = null
        runCatching {
            dns.unregisterAllServices()
            dns.close()
        }
    }

    /** "lighthouse.local", or "lighthouse-2.local" when another device already owns the name. */
    fun currentHostName(): String? = jmdns?.hostName?.removeSuffix(".")
}
