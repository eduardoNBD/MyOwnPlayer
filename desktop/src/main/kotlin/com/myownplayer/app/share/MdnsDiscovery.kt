package com.myownplayer.app.share

import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/** El mismo anuncio en la red local que usa Android. Solo escucha mientras hay una pantalla de envío o recepción abierta. JmDNS es lento al abrir y cerrar, así que trabaja en su propio hilo. */
class MdnsDiscovery(private val addresses: () -> List<InetAddress> = ::lanAddresses) : Discovery {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "deteccion").apply { isDaemon = true } }
    private val open = HashMap<InetAddress, JmDNS>()
    private var listener: ServiceListener? = null
    private var registered = false
    @Volatile private var finding: ((Peer) -> Unit)? = null

    private fun task(action: () -> Unit) { worker.execute { runCatching(action) } }

    /** Uno por cada red a la que está conectada la PC; cambian al pasar de cable a Wi-Fi. */
    private fun refresh() {
        val now = addresses().toSet()
        (open.keys - now).forEach { a -> open.remove(a)?.let { d -> Thread { runCatching { d.close() } }.apply { isDaemon = true }.start() } }
        for (a in now - open.keys) runCatching { open[a] = JmDNS.create(a, a.hostAddress) }
    }

    private fun closeIfUnused() {
        if (registered || finding != null) return
        // Al cerrar se despide de la red y eso tarda unos segundos: va aparte para no frenar lo siguiente.
        open.values.toList().forEach { d -> Thread { runCatching { d.close() } }.apply { isDaemon = true }.start() }
        open.clear()
    }

    override fun register(name: String, port: Int) = task {
        registered = true
        refresh()
        open.values.forEach { d -> runCatching { d.unregisterAllServices(); d.registerService(ServiceInfo.create(TYPE, name, port, "")) } }
    }

    override fun unregister() = task { if (registered) { registered = false; if (finding != null) open.values.forEach { it.unregisterAllServices() }; closeIfUnused() } }

    override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) {
        finding = onFound
        task {
            if (finding !== onFound) return@task
            refresh()
            val l = object : ServiceListener {
                override fun serviceAdded(e: ServiceEvent) = e.dns.requestServiceInfo(e.type, e.name, 1)
                override fun serviceRemoved(e: ServiceEvent) { if (finding === onFound) onLost(e.name) }
                override fun serviceResolved(e: ServiceEvent) {
                    val address = e.info.inet4Addresses.firstOrNull() ?: e.info.inetAddresses.firstOrNull() ?: return
                    if (finding === onFound && e.info.port > 0) onFound(Peer(e.name, address, e.info.port))
                }
            }
            listener = l
            open.values.forEach { it.addServiceListener(TYPE, l) }
        }
    }

    override fun stop() {
        finding = null
        task { listener?.let { l -> open.values.forEach { it.removeServiceListener(TYPE, l) } }; listener = null; closeIfUnused() }
    }

    private companion object { const val TYPE = Discovery.TYPE + ".local." }
}
