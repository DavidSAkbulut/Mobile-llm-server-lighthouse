package io.github.davidsakbulut.lighthouse.server.mesh

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/** The mesh connects only to its TLS door on private addresses of the local network. */
object MeshAddresses {

    /** True for "https://<private IPv4 or loopback>:<port>" with nothing after the port. */
    fun isAllowed(baseUrl: String): Boolean {
        val uri = runCatching { URI(baseUrl) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.port !in 1..65535) return false
        if (!uri.path.isNullOrEmpty() && uri.path != "/") return false
        val host = uri.host ?: return false
        if (!IPV4.matches(host)) return false // a name would need DNS, which a peer could steer
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() as? Inet4Address ?: return false
        return address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
}
