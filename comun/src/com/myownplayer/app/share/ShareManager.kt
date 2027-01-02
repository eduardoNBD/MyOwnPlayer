package com.myownplayer.app.share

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

data class Peer(
    val name: String, val address: InetAddress, val port: Int,
    /** Hay otro dispositivo con el mismo nombre: uno de los dos podría estar suplantando al otro. */
    val repeated: Boolean = false,
)

sealed interface ShareState {
    data object Idle : ShareState
    data class Waiting(val address: String) : ShareState
    data class Connecting(val name: String) : ShareState
    /** Con [accepted] ya se dijo que sí y falta que empiece a enviar. */
    data class Confirm(val offer: Offer, val code: String, val accepted: Boolean = false) : ShareState
    /** Con [check] las canciones no salen hasta que quien envía confirme que el otro dispositivo muestra [code]. */
    data class AwaitingReply(val code: String, val check: Boolean = false) : ShareState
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

/** Anuncia este dispositivo y encuentra a los demás en la red local (mDNS). */
interface Discovery {
    fun register(name: String, port: Int)
    fun unregister()
    /** [onFound] puede repetirse para un mismo nombre si cambia su dirección. */
    fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit)
    fun stop()

    companion object { const val TYPE = "_myownplayer._tcp" }
}

/** Cómo dice este sistema que ahí no escucha nadie: el texto depende de su idioma. Se averigua con un puerto propio ya cerrado. */
private val refusalText: String? by lazy {
    runCatching {
        val here = InetAddress.getLoopbackAddress()
        val closed = ServerSocket(0, 1, here).use { it.localPort }
        Socket().use { it.connect(InetSocketAddress(here, closed), 1000) }
    }.exceptionOrNull()?.message
}

/** Contestó que ahí no hay nadie. No es lo mismo que una red caída un momento, que da el mismo tipo de error. */
private fun Throwable.isRefusal() = this is java.net.ConnectException && message.orEmpty().let { "ECONNREFUSED" in it || it == refusalText }

/** Redes internas de Docker y máquinas virtuales: nadie puede conectarse a ellas desde fuera. */
private val VIRTUAL = listOf("docker", "br-", "veth", "virbr", "vmnet", "vboxnet", "vEthernet")

/** Direcciones de esta red local, primero las de Wi-Fi. */
fun lanAddresses(): List<InetAddress> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && VIRTUAL.none { v -> it.name.startsWith(v) || it.displayName.orEmpty().contains(v, true) && v == "vEthernet" } }
        .sortedByDescending { n -> listOf("wlan", "ap", "swlan", "wl").any { n.name.startsWith(it) } }
        .flatMap { it.inetAddresses.asSequence() }
        .filter { it is Inet4Address && it.isSiteLocalAddress }.toList()
}.getOrDefault(emptyList())

class ShareManager(
    private val scope: CoroutineScope,
    private val discovery: Discovery,
    private val cacheDir: File,
    /** Donde se guarda lo recibido. */
    private val folder: File,
    /** Segunda barrera: el decodificador de cada sistema debe poder abrir el archivo. */
    private val inspect: (File, String) -> Inspection,
    /** Registra en la biblioteca una canción aprobada, con su letra. Devuelve un mensaje para mostrar. */
    private val onReceived: suspend (File, String?) -> String,
    private val known: KnownFiles,
    /** Mantiene viva la app y muestra la notificación mientras dure la transferencia. */
    private val onTransferStarted: () -> Unit = {},
) {
    val state = MutableStateFlow<ShareState>(ShareState.Idle)
    val peers = MutableStateFlow<List<Peer>>(emptyList())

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
    /** Se completa cuando quien envía comprueba el código. */
    @Volatile private var checked: CompletableDeferred<Unit>? = null

    // ---- Recibir ----

    fun startReceiving(deviceName: String) {
        stop()
        val mine = session
        val s = ServerSocket(0, 16)
        server = s
        discovery.register(deviceName.take(40), s.localPort)
        val waiting = ShareState.Waiting("${localAddress() ?: "sin Wi-Fi"}:${s.localPort}")
        state.value = waiting
        job = scope.launch(Dispatchers.IO) {
            val door = Doorman(s)
            var sender: InetAddress? = null
            /**
             * Quien insiste deja de poder preguntar hasta reabrir la pantalla: tres rechazos o saludos que no llevan
             * a nada, o seis preguntas retiradas antes de contestar, que cuentan la mitad porque también las hace quien se equivoca.
             */
            val refused = HashMap<InetAddress, Int>()
            var from = ""
            var asked = false
            var waitUntil = 0L // Plazo para que vuelva quien enviaba, tras un corte.
            val receiver = Receiver(
                quarantine = File(cacheDir, "cuarentena"),
                inspect = inspect,
                freeSpace = { folder.mkdirs(); cacheDir.mkdirs(); minOf(cacheDir.usableSpace, folder.usableSpace) },
                confirm = { offer, code, gone -> from = offer.sender; asked = true; ask(mine, offer, code, gone) },
                deliver = ::deliver,
                progress = { i, n, name, done, all -> publish(mine, ShareState.Progressing(i, n, name, done, all)) },
                known = known,
            )
            channel = { receiver.channel }
            fun gaveUp(reason: String) = publish(mine, ShareState.Failed(interrupted(reason, receiver.completed, receiver.total)))
            while (isActive && !s.isClosed) {
                val client = try {
                    door.next(if (receiver.resumable) (waitUntil - now()).coerceAtLeast(1).toInt() else 0) { from, c ->
                        // Solo se atiende a la red local, y no a otros clientes del operador de datos móviles.
                        from.run { isSiteLocalAddress || isLinkLocalAddress || isLoopbackAddress || isUniqueLocal() } && !viaMobileData(c) && (refused[from] ?: 0) < STRIKES
                    }
                } catch (e: java.net.SocketTimeoutException) {
                    gaveUp("Se perdió la conexión"); break
                } catch (e: java.io.IOException) { break }
                if (!adopt(mine, client)) break
                asked = false
                val outcome = runCatching { client.use { receiver.run(it) } }
                if (session !== mine || s.isClosed) break
                socket = null
                val error = outcome.exceptionOrNull()
                // Solo queda exento quien tiene un envío aceptado: preguntar e irse no basta.
                if (asked && receiver.resumable) sender = client.inetAddress
                else if (error != null && client.inetAddress != sender) refused.merge(client.inetAddress, if (asked) 1 else 2, Int::plus)
                if (error is SenderLeft) { publish(mine, waiting); continue }
                if (error != null && receiver.resumable) {
                    if (error is PeerCancelled) { gaveUp("El otro dispositivo canceló"); break }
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
                        if (asked && error == null) refused.merge(client.inetAddress, 2, Int::plus)
                        publish(mine, waiting)
                    }
                }
            }
            door.close()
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
        if (accept) synchronized(this) { (state.value as? ShareState.Confirm)?.let { state.value = it.copy(accepted = true) } }
        decision?.complete(accept)
    }

    private fun deliver(temp: File, name: String, received: Received): String {
        folder.mkdirs()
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
        synchronized(seen) { seen.clear(); seenCount = 0 }
        discovery.start(
            // Cualquiera en la red puede anunciarse: ni nombres enormes ni listas sin fin.
            { p ->
                val name = p.name.forDisplay().take(NAME)
                remember(name, p.address)
                peers.update { l ->
                    val others = l.filterNot { it.name == name && it.address == p.address }
                    (if (others.size < PEERS) others + p.copy(name = name) else others).map { it.copy(repeated = isRepeated(it.name)) }
                }
            },
            { lost -> val name = lost.forDisplay().take(NAME); peers.update { l -> l.filterNot { it.name == name } } },
        )
    }

    /** Direcciones vistas con cada nombre. No se olvida al desaparecer una: quien suplanta puede hacer que la otra deje de verse. */
    private val seen = HashMap<String, MutableSet<InetAddress>>()
    private var seenCount = 0

    /** Si dos dispositivos se llaman igual, el sistema le añade « (2)» a uno. */
    private fun sameName(name: String) = name.replace(Regex("""(\s*\(\d+\))+\s*$"""), "").trim().lowercase()

    private fun remember(name: String, address: InetAddress) = synchronized(seen) {
        if (seenCount < SEEN && seen.getOrPut(sameName(name)) { HashSet() }.add(address)) seenCount++
    }

    /** Con la lista llena ya no se sabe: se trata como repetido, que es lo prudente. */
    private fun isRepeated(name: String) = synchronized(seen) { seenCount >= SEEN || (seen[sameName(name)]?.size ?: 0) > 1 }

    fun stopDiscovery() {
        discovery.stop()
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
        // Pudo aparecer otro con el mismo nombre mientras se pulsaba.
        val check = peer.repeated || isRepeated(peer.name)
        stop()
        val mine = session
        val answer = if (check) CompletableDeferred<Unit>() else null
        checked = answer
        // El estado cambia ya, antes de leer nada, para que siempre haya algo visible que cancelar.
        publish(mine, ShareState.Connecting(peer.name))
        onTransferStarted()
        job = scope.launch(Dispatchers.IO) {
            val files = load()
            if (files.size !in 1..Limits.FILES) {
                publish(mine, ShareState.Failed(if (files.isEmpty()) "Esas canciones ya no están en este dispositivo" else "Se pueden enviar hasta ${Limits.FILES} canciones a la vez"))
                return@launch
            }
            val sending = SendSession(deviceName, files, codeChecked = { answer == null || answer.isCompleted })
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
                        sending.run(it, { code -> publish(mine, ShareState.AwaitingReply(code, check)) }) { i, n, name, done, all ->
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
                if (error.isRefusal()) refused++
                val final = when {
                    error is PeerCancelled -> error.message
                    error is Rejected -> error.message
                    // Contesta que ahí ya no hay nadie escuchando.
                    refused >= 3 -> "El otro dispositivo cerró la recepción"
                    now() > giveUpAt -> "Se perdió la conexión"
                    else -> null
                }
                if (final != null) { publish(mine, ShareState.Failed(interrupted(final, sending.completed, sending.total))); return@launch }
                publish(mine, ShareState.Reconnecting(sending.completed, sending.total))
                kotlinx.coroutines.delay(minOf(500L shl minOf(attempt++, 4), 5_000))
            }
        }
    }

    /** Quien envía dice si el otro dispositivo muestra el mismo código. */
    fun codeMatches(same: Boolean) {
        if (same) {
            synchronized(this) { (state.value as? ShareState.AwaitingReply)?.let { state.value = it.copy(check = false) } }
            checked?.complete(Unit)
        } else {
            stop()
            state.value = ShareState.Failed("El código no coincide: ese no es el dispositivo que buscas. No se envió ninguna canción.")
        }
    }

    // ---- Común ----

    private fun closeServer() {
        discovery.unregister()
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
        folder.listFiles { f -> f.name.startsWith(".") && f.name.endsWith(PARTIAL) }?.forEach { it.delete() }
    }

    private fun localAddress(): String? = lanAddresses().firstOrNull()?.hostAddress

    private companion object {
        const val PARTIAL = ".mop-part"
        const val PEERS = 50
        const val STRIKES = 6
        const val SEEN = 500
        const val NAME = 60
    }
}
