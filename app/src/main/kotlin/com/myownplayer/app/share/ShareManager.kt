package com.myownplayer.app.share

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

data class Peer(val name: String, val address: InetAddress, val port: Int)

sealed interface ShareState {
    data object Idle : ShareState
    data class Waiting(val address: String) : ShareState
    data class Connecting(val name: String) : ShareState
    data class Confirm(val offer: Offer, val code: String) : ShareState
    data class AwaitingReply(val code: String) : ShareState
    data class Progressing(val index: Int, val total: Int, val name: String, val doneBytes: Long, val totalBytes: Long) : ShareState {
        val fraction get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }
    /** Se cortó la conexión y se está reintentando. */
    data class Reconnecting(val completed: Int, val total: Int) : ShareState
    data class Done(val results: List<FileResult>, val received: Boolean, val from: String = "") : ShareState
    data class Failed(val message: String) : ShareState
}

/** Hay una transferencia en marcha que debe seguir aunque se cambie de pantalla o de app. */
val ShareState.transferring get() = this is ShareState.Connecting || this is ShareState.AwaitingReply || this is ShareState.Progressing || this is ShareState.Reconnecting

class ShareManager(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Registra en la biblioteca una canción aprobada, con su letra. Devuelve un mensaje para mostrar. */
    private val onReceived: suspend (File, String?) -> String,
    private val known: KnownFiles,
    /** Mantiene viva la app y muestra la notificación mientras dure la transferencia. */
    private val onTransferStarted: () -> Unit = {},
) {
    val state = MutableStateFlow<ShareState>(ShareState.Idle)
    val peers = MutableStateFlow<List<Peer>>(emptyList())

    private val nsd = context.getSystemService(NsdManager::class.java)
    private var job: Job? = null
    /** Cambia en cada inicio o cancelación: lo que quede de una transferencia anterior ya no puede tocar el estado. */
    @Volatile private var session = Any()

    @Synchronized private fun publish(owner: Any, value: ShareState) { if (session === owner) state.value = value }
    @Synchronized private fun adopt(owner: Any, s: Socket): Boolean {
        if (session !== owner) { runCatching { s.close() }; return false }
        socket = s
        return true
    }
    /** Despedida cifrada de la conexión actual, si ya está abierta. */
    @Volatile private var channel: () -> SecureChannel? = { null }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var decision: CompletableDeferred<Boolean>? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    // ---- Recibir ----

    fun startReceiving(deviceName: String) {
        stop()
        val mine = session
        val s = ServerSocket(0, 4)
        server = s
        register(deviceName, s.localPort)
        val waiting = ShareState.Waiting("${localAddress() ?: "sin Wi-Fi"}:${s.localPort}")
        state.value = waiting
        job = scope.launch(Dispatchers.IO) {
            /** Quien insiste tras tres rechazos deja de poder preguntar hasta reabrir la pantalla. */
            val refused = HashMap<InetAddress, Int>()
            var from = ""
            var asked = false
            var waitUntil = 0L // Plazo para que vuelva quien enviaba, tras un corte.
            val receiver = Receiver(
                quarantine = File(context.cacheDir, "cuarentena"),
                inspect = AndroidAudioCheck::inspect,
                freeSpace = { minOf(context.cacheDir.usableSpace, Environment.getExternalStorageDirectory().usableSpace) },
                confirm = { offer, code, gone -> from = offer.sender; asked = true; ask(mine, offer, code, gone) },
                deliver = ::deliver,
                progress = { i, n, name, done, all -> publish(mine, ShareState.Progressing(i, n, name, done, all)) },
                known = known,
            )
            channel = { receiver.channel }
            fun gaveUp(reason: String) = publish(mine, ShareState.Failed(interrupted(reason, receiver.completed, receiver.total)))
            while (isActive && !s.isClosed) {
                val client = try {
                    s.soTimeout = if (receiver.resumable) (waitUntil - now()).coerceAtLeast(1).toInt() else 0
                    s.accept()
                } catch (e: java.net.SocketTimeoutException) {
                    gaveUp("Se perdió la conexión"); break
                } catch (e: java.io.IOException) { break }
                // Solo se atiende a la red local, y no a otros clientes del operador de datos móviles.
                if (!client.inetAddress.run { isSiteLocalAddress || isLinkLocalAddress || isLoopbackAddress || isUniqueLocal() } || viaMobileData(client) || (refused[client.inetAddress] ?: 0) >= 3) { client.close(); continue }
                if (!adopt(mine, client)) break
                asked = false
                val outcome = runCatching { client.use { receiver.run(it) } }
                if (session !== mine || s.isClosed) break
                socket = null
                val error = outcome.exceptionOrNull()
                if (error is SenderLeft) { publish(mine, waiting); continue }
                if (error != null && receiver.resumable) {
                    if (error is PeerCancelled) { gaveUp("El otro teléfono canceló"); break }
                    // Un intruso no alarga ni acorta el plazo de quien enviaba.
                    if (error !is Unrelated && state.value !is ShareState.Reconnecting) waitUntil = now() + retryWindow(error)
                    publish(mine, ShareState.Reconnecting(receiver.completed, receiver.total))
                    continue
                }
                val results = outcome.getOrNull()
                when {
                    results != null && results.isNotEmpty() -> { publish(mine, ShareState.Done(results, true, from)); break }
                    // Una conexión ajena o rechazada no debe interrumpir la espera.
                    else -> {
                        if (asked && error == null) refused.merge(client.inetAddress, 1, Int::plus)
                        publish(mine, waiting)
                    }
                }
            }
            if (session === mine) closeServer()
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun retryWindow(e: Throwable) = if (e is java.io.EOFException) Limits.RETRY_CLOSED_MS else Limits.RETRY_MS

    private fun interrupted(reason: String, completed: Int, total: Int) =
        "$reason. Canciones completas: $completed de $total." + if (completed < total) " Al repetir el envío solo viajarán las que falten." else ""

    private class SenderLeft : java.io.IOException("Quien enviaba canceló")

    private fun viaMobileData(s: Socket): Boolean {
        val name = runCatching { NetworkInterface.getByInetAddress(s.localAddress)?.name }.getOrNull() ?: return false
        return listOf("rmnet", "ccmni", "pdp", "wwan").any { name.startsWith(it) }
    }

    private fun InetAddress.isUniqueLocal() = address.size == 16 && address[0].toInt() and 0xFE == 0xFC

    private fun ask(owner: Any, offer: Offer, code: String, gone: () -> Boolean): Boolean {
        val d = CompletableDeferred<Boolean>()
        decision = d
        publish(owner, ShareState.Confirm(offer, code))
        val limit = System.nanoTime() + Limits.DECISION_MS * 1_000_000L
        // Si quien envía cancela, la pregunta desaparece en vez de quedarse esperando.
        while (session === owner && System.nanoTime() - limit < 0) {
            if (d.isCompleted) return runBlocking { d.await() }
            if (gone()) throw SenderLeft()
        }
        return false
    }

    fun answer(accept: Boolean) {
        if (accept) onTransferStarted()
        decision?.complete(accept)
    }

    private fun deliver(temp: File, name: String, received: Received): String {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyOwnPlayer").apply { mkdirs() }
        var target = File(folder, name)
        var n = 2
        while (target.exists()) target = File(folder, "${name.substringBeforeLast('.')} (${n++}).${name.substringAfterLast('.')}")
        // Con nombre provisional hasta estar completa: un corte nunca deja media canción en la biblioteca.
        val partial = File(folder, ".${java.util.UUID.randomUUID()}$PARTIAL")
        try {
            temp.copyTo(partial)
            if (!partial.renameTo(target)) throw java.io.IOException("No se pudo guardar")
        } finally {
            partial.delete()
        }
        known.add(received.info.size, received.sha256, target)
        return runBlocking { onReceived(target, received.lyrics) }
    }

    // ---- Enviar ----

    fun startDiscovery() {
        stopDiscovery()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(this, info, 0)
            override fun onServiceLost(info: NsdServiceInfo) = peers.update { l -> l.filterNot { it.name == info.serviceName } }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        discovery = listener
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    @Suppress("DEPRECATION") // La alternativa exige Android 14.
    private fun resolve(owner: NsdManager.DiscoveryListener, info: NsdServiceInfo, attempt: Int) {
        if (discovery !== owner) return
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                // Android 13 solo resuelve un servicio a la vez.
                if (attempt < 5) scope.launch { kotlinx.coroutines.delay(400L * (attempt + 1)); resolve(owner, info, attempt + 1) }
            }
            override fun onServiceResolved(i: NsdServiceInfo) {
                val all = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                val address = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() ?: return
                if (discovery === owner) peers.update { l -> l.filterNot { it.name == i.serviceName } + Peer(i.serviceName, address, i.port) }
            }
        })
    }

    fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        peers.value = emptyList()
    }

    /** Acepta "192.168.1.20:41234" para redes donde la detección automática está bloqueada. */
    fun parseAddress(text: String): Peer? {
        val m = Regex("""\s*(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})\s*""").matchEntire(text) ?: return null
        val port = m.groupValues[2].toInt().takeIf { it in 1..65535 } ?: return null
        if (m.groupValues[1].split('.').any { it.toInt() > 255 }) return null
        return Peer(m.groupValues[1], InetAddress.getByName(m.groupValues[1]), port)
    }

    fun send(peer: Peer, deviceName: String, load: suspend () -> List<Outgoing>) {
        stop()
        val mine = session
        // El estado cambia ya, antes de leer nada, para que siempre haya algo visible que cancelar.
        publish(mine, ShareState.Connecting(peer.name))
        onTransferStarted()
        job = scope.launch(Dispatchers.IO) {
            val files = load()
            if (files.size !in 1..Limits.FILES) {
                publish(mine, ShareState.Failed(if (files.isEmpty()) "Esas canciones ya no están en el teléfono" else "Se pueden enviar hasta ${Limits.FILES} canciones a la vez"))
                return@launch
            }
            val sending = SendSession(deviceName, files)
            channel = { sending.channel }
            var giveUpAt = 0L
            var attempt = 0
            var refused = 0
            while (session === mine) {
                val s = Socket()
                if (!adopt(mine, s)) return@launch
                val result = runCatching {
                    s.use {
                        it.connect(InetSocketAddress(peer.address, peer.port), if (sending.resumable) 5_000 else 10_000)
                        sending.run(it, { code -> publish(mine, ShareState.AwaitingReply(code)) }) { i, n, name, done, all ->
                            attempt = 0; refused = 0; giveUpAt = 0
                            publish(mine, ShareState.Progressing(i, n, name, done, all))
                        }
                    }
                }
                val error = result.exceptionOrNull() ?: run { publish(mine, ShareState.Done(result.getOrThrow(), false)); return@launch }
                if (!sending.resumable) {
                    val network = error is java.net.SocketException || error is java.io.EOFException || error is java.net.SocketTimeoutException
                    publish(mine, ShareState.Failed(if (network) "No se pudo completar la conexión con ${peer.name}" else error.message ?: "Error al enviar"))
                    return@launch
                }
                if (giveUpAt == 0L) giveUpAt = now() + retryWindow(error)
                if (error is java.net.ConnectException && error.message.orEmpty().contains("ECONNREFUSED")) refused++
                val final = when {
                    error is PeerCancelled -> error.message
                    error is Rejected -> error.message
                    // Contesta que ahí ya no hay nadie escuchando.
                    refused >= 3 -> "El otro teléfono cerró la recepción"
                    now() > giveUpAt -> "Se perdió la conexión"
                    else -> null
                }
                if (final != null) { publish(mine, ShareState.Failed(interrupted(final, sending.completed, sending.total))); return@launch }
                publish(mine, ShareState.Reconnecting(sending.completed, sending.total))
                kotlinx.coroutines.delay(minOf(500L shl minOf(attempt++, 4), 5_000))
            }
        }
    }

    // ---- Común ----

    private fun register(name: String, port: Int) {
        val info = NsdServiceInfo().apply { serviceName = name.take(40); serviceType = TYPE; setPort(port) }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(i: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) = Unit
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) = Unit
        }
        registration = listener
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun closeServer() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        runCatching { server?.close() }
        server = null
    }

    /** Cancela lo que esté en marcha. Cerrar el socket desbloquea al instante cualquier lectura o escritura. */
    fun stop() {
        synchronized(this) {
            session = Any()
            socket?.let { hangUp(it, channel()) }
            socket = null
            channel = { null }
            state.value = ShareState.Idle
        }
        job?.cancel()
        job = null
        decision?.complete(false)
        closeServer()
        stopDiscovery()
    }

    /** Se despide si puede, en un hilo aparte, y cierra en menos de un segundo pase lo que pase. */
    private fun hangUp(s: Socket, c: SecureChannel?) {
        if (c == null || s.isClosed || !s.isConnected) {
            kotlin.concurrent.thread(name = "envio-cierre", isDaemon = true) { runCatching { s.close() } }
            return
        }
        val bye = kotlin.concurrent.thread(name = "envio-despedida", isDaemon = true) {
            runCatching { c.bye() }
            // Cerrar de golpe con datos en camino haría que el aviso se perdiera: se espera a que cierre el otro.
            val limit = now() + 600
            while (!s.isClosed && now() < limit) Thread.sleep(10)
            runCatching { s.close() }
        }
        kotlin.concurrent.thread(name = "envio-cierre", isDaemon = true) { bye.join(900); runCatching { s.close() } }
    }

    /** Borra lo que dejó a medias un cierre forzado. */
    fun cleanLeftovers() {
        if (state.value != ShareState.Idle) return
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyOwnPlayer")
            .listFiles { f -> f.name.startsWith(".") && f.name.endsWith(PARTIAL) }?.forEach { it.delete() }
    }

    private fun localAddress(): String? = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan") }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress

    private companion object {
        const val TYPE = "_myownplayer._tcp"
        const val PARTIAL = ".mop-part"
    }
}
