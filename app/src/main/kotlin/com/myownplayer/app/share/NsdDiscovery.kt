package com.myownplayer.app.share

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address

class NsdDiscovery(context: Context, private val scope: CoroutineScope) : Discovery {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var listener: NsdManager.DiscoveryListener? = null

    override fun register(name: String, port: Int) {
        val info = NsdServiceInfo().apply { serviceName = name; serviceType = Discovery.TYPE; setPort(port) }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(i: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) = Unit
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) = Unit
        }
        registration = l
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    override fun unregister() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
    }

    override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) {
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(this, info, 0, onFound)
            override fun onServiceLost(info: NsdServiceInfo) = onLost(info.serviceName)
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        listener = l
        nsd.discoverServices(Discovery.TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    @Suppress("DEPRECATION") // La alternativa exige Android 14.
    private fun resolve(owner: NsdManager.DiscoveryListener, info: NsdServiceInfo, attempt: Int, onFound: (Peer) -> Unit) {
        if (listener !== owner) return
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                // Android 13 solo resuelve un servicio a la vez.
                if (attempt < 5) scope.launch { delay(400L * (attempt + 1)); resolve(owner, info, attempt + 1, onFound) }
            }
            override fun onServiceResolved(i: NsdServiceInfo) {
                val all = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                val address = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() ?: return
                if (listener === owner) onFound(Peer(i.serviceName, address, i.port))
            }
        })
    }

    override fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
    }
}
