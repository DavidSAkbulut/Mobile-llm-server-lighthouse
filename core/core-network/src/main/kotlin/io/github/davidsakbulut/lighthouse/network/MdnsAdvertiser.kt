package io.github.davidsakbulut.lighthouse.network

import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/**
 * Announces this phone to a Lighthouse mesh and reports the other phones of the same mesh.
 * Phones of another mesh publish another [tag] and are ignored.
 */
data class MeshService(
    val nodeId: String,
    /** Derived from the mesh key; equal tags mean the same mesh. */
    val tag: String,
    /** The encrypted mesh port this phone announces; peers connect there with TLS. */
    val port: Int,
    /** A peer of this mesh appeared: its node id and base URL, e.g. "https://192.168.1.7:8081". */
    val onFound: (nodeId: String, baseUrl: String) -> Unit,
    val onLost: (nodeId: String) -> Unit,
    /** Diagnostics: what discovery saw and why it skipped a service. */
    val log: (String) -> Unit = {},
)

/**
 * Publishes `<hostName>.local` (an mDNS A record) plus an `_http._tcp` service, so computers,
 * Macs and iPhones on the same network can open `http://lighthouse.local:8080` instead of an IP.
 * Android's own browsers generally do not resolve `.local`, so callers should still show the IP.
 * With a [mesh], it also publishes and browses `_lighthouse._tcp` to find the mesh's other phones.
 *
 * On Android the caller must hold a WifiManager.MulticastLock, or queries never reach us.
 */
class MdnsAdvertiser(
    /** A DNS label: lowercase letters, digits and hyphens, e.g. "lighthouse". */
    private val hostName: String,
    private val port: Int,
    private val serviceName: String,
    private val mesh: MeshService? = null,
) {
    @Volatile private var jmdns: JmDNS? = null
    @Volatile private var listener: ServiceListener? = null
    /** Service name → node id, learned when resolving: JmDNS may rename a clashing service. */
    private val ids = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Blocks while the name is probed on the network (about a second). */
    fun start(address: InetAddress) {
        stop()
        val dns = JmDNS.create(address, hostName)
        dns.registerService(ServiceInfo.create("_http._tcp.local.", serviceName, port, "path=/"))
        mesh?.let { startMesh(dns, it) }
        jmdns = dns
    }

    fun stop() {
        val dns = jmdns ?: return
        jmdns = null
        runCatching {
            listener?.let { dns.removeServiceListener(MESH_TYPE, it) }
            dns.unregisterAllServices()
            dns.close()
        }
        listener = null
    }

    /** "lighthouse.local", or "lighthouse-2.local" when another device already owns the name. */
    fun currentHostName(): String? = jmdns?.hostName?.removeSuffix(".")

    private fun startMesh(dns: JmDNS, mesh: MeshService) {
        val props = mapOf("id" to mesh.nodeId, "mesh" to mesh.tag)
        dns.registerService(ServiceInfo.create(MESH_TYPE, "lighthouse-${mesh.nodeId}", mesh.port, 0, 0, props))
        val l = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) {
                mesh.log("mDNS saw ${event.name}")
                // Resolving can block, and JmDNS delivers events on one thread: resolve elsewhere.
                resolver.execute { dns.requestServiceInfo(event.type, event.name, RESOLVE_MILLIS) }
            }

            override fun serviceRemoved(event: ServiceEvent) {
                ids.remove(event.name)?.takeIf { it != mesh.nodeId }?.let(mesh.onLost)
            }

            override fun serviceResolved(event: ServiceEvent) {
                val info = event.info ?: return
                val id = info.getPropertyString("id") ?: return mesh.log("mDNS ${event.name}: no id")
                if (id == mesh.nodeId) return
                if (info.getPropertyString("mesh") != mesh.tag) return mesh.log("mDNS ${event.name}: another mesh")
                val ip = info.inet4Addresses.firstOrNull()?.hostAddress ?: return mesh.log("mDNS ${event.name}: no IPv4 address")
                mesh.log("mDNS found $id at $ip:${info.port}")
                ids[event.name] = id
                mesh.onFound(id, "https://$ip:${info.port}")
            }
        }
        dns.addServiceListener(MESH_TYPE, l)
        listener = l
    }

    private val resolver = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "lighthouse-mdns-resolve").apply { isDaemon = true } }

    private companion object {
        const val MESH_TYPE = "_lighthouse._tcp.local."
        const val RESOLVE_MILLIS = 3_000L
    }
}
