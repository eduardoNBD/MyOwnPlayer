package com.myownplayer.app.share

import com.myownplayer.app.data.AudioFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID

@Serializable data class FileInfo(val name: String, val size: Long)
/** Con [resume] se retoma un envío ya aceptado: es la prueba de que se trata del mismo dispositivo. */
@Serializable data class Offer(val sender: String, val files: List<FileInfo>, val resume: String? = null)
@Serializable data class Reply(
    val accepted: Boolean, val reason: String = "",
    val token: String = "", val proof: String = "",
    /** Canciones cuyo tamaño coincide con alguna que ya está aquí: conviene comparar su contenido. */
    val maybe: Set<Int> = emptySet(),
    val done: Map<Int, FileResult> = emptyMap(),
)
@Serializable data class FileStart(val index: Int, val sha256: String? = null, val missing: Boolean = false)
/** Si [result] no es nulo, la canción no hace falta enviarla. */
@Serializable data class Want(val result: FileResult? = null)
@Serializable data class FileEnd(val sha256: String, val lyrics: String? = null)
@Serializable data class FileResult(val name: String, val ok: Boolean, val message: String, val skipped: Boolean = false)

/** La letra se lee al enviar cada canción: con miles, cargarlas todas de golpe agotaría la memoria. */
class Outgoing(val file: File, val lyrics: (() -> String?)? = null)
class Received(val info: FileInfo, val lyrics: String?, val sha256: String)

object Limits {
    const val FILES = 5000
    const val FILE_SIZE = 1L shl 30
    const val JSON = 4 shl 20
    const val LYRICS = 30_000
    const val CHUNK = 64 * 1024
    /** Sin conexión, cuánto se sigue intentando antes de rendirse. */
    const val RETRY_MS = 150_000
    /** Menos si el otro lado cerró: lo normal es que ya no esté. */
    const val RETRY_CLOSED_MS = 30_000
    const val HANDSHAKE_MS = 15_000
    const val STALL_MS = 25_000
    /** El otro dispositivo puede tardar en analizar y copiar un archivo grande. */
    const val RESULT_MS = 120_000
    const val DECISION_MS = 120_000
}

private const val T_JSON = 0
private const val T_DATA = 1
private val json = Json { ignoreUnknownKeys = true }

private inline fun <reified T> SecureChannel.sendJson(value: T) = send(T_JSON, json.encodeToString(value).toByteArray())
private inline fun <reified T> SecureChannel.receiveJson(): T = json.decodeFromString(receive(T_JSON, Limits.JSON).decodeToString())
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Recorta sin partir caracteres; el sistema de archivos admite 255 bytes, no 255 letras. */
private fun String.limitBytes(max: Int): String {
    val out = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < length) {
        val c = codePointAt(i)
        i += Character.charCount(c)
        if (c in 0xD800..0xDFFF) continue
        bytes += when { c < 0x80 -> 1; c < 0x800 -> 2; c < 0x10000 -> 3; else -> 4 }
        if (bytes > max) break
        out.appendCodePoint(c)
    }
    return out.toString()
}

/** Texto que llega del otro dispositivo y se muestra en pantalla. */
internal fun String.forDisplay() = take(200).filter { !it.isISOControl() && it.category != CharCategory.FORMAT }

/**
 * Plazo total. El tiempo de espera del socket se reinicia con cada byte, así que por sí solo
 * permitiría ocupar la recepción indefinidamente enviando muy despacio.
 */
private fun <T> withDeadline(socket: Socket, ms: Int, block: () -> T): T {
    val timer = java.util.Timer(true)
    timer.schedule(object : java.util.TimerTask() { override fun run() { runCatching { socket.close() } } }, ms.toLong())
    try { return block() } finally { timer.cancel() }
}

/**
 * Cierra la conexión si la transferencia deja de avanzar. Hace falta porque escribir en un socket
 * no tiene límite de tiempo: si el otro dispositivo desaparece, podría quedar esperando varios minutos.
 * Exige avanzar de verdad (64 KB), para que tampoco se pueda alargar enviando byte a byte.
 */
private class StallGuard(private val socket: Socket, private val limitMs: Int) : AutoCloseable {
    @Volatile private var deadline = 0L
    @Volatile var fired = false
        private set
    private var bytes = 0
    private val timer = java.util.Timer("envio-vigilante", true)

    init {
        allow(limitMs)
        val step = (limitMs / 10L).coerceIn(20, 1000)
        timer.schedule(object : java.util.TimerTask() {
            override fun run() {
                if (System.nanoTime() - deadline > 0) { fired = true; cancel(); runCatching { socket.close() } }
            }
        }, step, step)
    }

    fun allow(ms: Int = limitMs) { bytes = 0; deadline = System.nanoTime() + ms * 1_000_000L }
    fun advanced(count: Int) { bytes += count; if (bytes >= Limits.CHUNK) allow() }
    override fun close() = timer.cancel()
}

private fun <T> guarded(socket: Socket, stallMs: Int, block: (StallGuard) -> T): T = StallGuard(socket, stallMs).use { guard ->
    try { block(guard) } catch (e: IOException) {
        if (guard.fired) throw IOException("La transferencia dejó de avanzar y se canceló") else throw e
    }
}

/** Deja un nombre inofensivo: sin rutas, caracteres de control ni extensión engañosa. */
fun safeName(name: String, format: AudioFormat?): String {
    val last = name.substringAfterLast('/').substringAfterLast('\\')
    val clean = last.filter { !it.isISOControl() && it.category != CharCategory.FORMAT && it !in "<>:\"|?*" }.trim().trimStart('.').trim()
    val extension = clean.substringAfterLast('.', "").lowercase()
    val base = clean.substringBeforeLast('.').limitBytes(150).trim().trimStart('.').ifBlank { "Canción" }
    return when {
        format == null -> clean.limitBytes(150).ifBlank { "Archivo sin nombre" }
        extension in format.extensions -> "$base.$extension"
        else -> "$base.${format.extensions.first()}"
    }
}

fun interface Progress { fun update(index: Int, total: Int, name: String, doneBytes: Long, totalBytes: Long) }

/** El otro dispositivo dijo que no: no tiene sentido reintentar. */
class Rejected(message: String) : IOException(message)

private fun proof(token: String, side: String, channel: SecureChannel) =
    SecureChannel.mac(token.toByteArray(), side.toByteArray() + channel.binding).hex()

private fun sameText(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

fun sha256(file: File): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    file.inputStream().use { while (true) { val n = it.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) } }
    return hash.digest().hex()
}

/** Un envío completo. Si la conexión se corta, [run] con un socket nuevo sigue por donde iba. */
class SendSession(
    private val deviceName: String, private val files: List<Outgoing>, private val stallMs: Int = Limits.STALL_MS,
    /** Falso mientras quien envía no haya comprobado el código: hasta entonces no sale ninguna canción. */
    private val codeChecked: () -> Boolean = { true },
) {
    private val infos = files.map { FileInfo(it.file.name, it.file.length()) }
    private val totalBytes = infos.sumOf { it.size }
    private val results = arrayOfNulls<FileResult>(files.size)
    private var token = ""
    private var maybe = emptySet<Int>()
    @Volatile var channel: SecureChannel? = null
        private set

    /** Quien recibe ya aceptó, así que un corte se puede reanudar sin volver a preguntar. */
    val resumable get() = token.isNotEmpty()
    val completed get() = results.count { it?.ok == true }
    val total get() = files.size

    fun run(socket: Socket, onCode: (String) -> Unit, progress: Progress): List<FileResult> {
        socket.soTimeout = Limits.HANDSHAKE_MS
        val channel = withDeadline(socket, Limits.HANDSHAKE_MS) { SecureChannel.open(socket, sender = true) }
        this.channel = channel
        if (resumable) resume(channel) else offer(socket, channel, onCode)
        socket.soTimeout = Limits.RESULT_MS
        guarded(socket, stallMs) { guard -> sendFiles(channel, guard, progress) }
        return results.map { it!! }
    }

    private fun offer(socket: Socket, channel: SecureChannel, onCode: (String) -> Unit) {
        onCode(channel.code)
        channel.sendJson(Offer(deviceName, infos))
        socket.soTimeout = Limits.DECISION_MS + 15_000
        val reply = channel.receiveJson<Reply>()
        if (!reply.accepted) throw Rejected(reply.reason.forDisplay().ifBlank { "El otro dispositivo rechazó el envío" })
        // El otro dispositivo espera un tiempo a que empiece; rendirse un poco antes permite explicar por qué.
        val limit = System.nanoTime() + (Limits.RESULT_MS - 10_000) * 1_000_000L
        while (!codeChecked()) {
            if (System.nanoTime() - limit > 0) throw Rejected("Pasó demasiado tiempo sin comprobar el código. No se envió ninguna canción")
            if (channel.peerGone(socket, 200)) throw PeerCancelled()
        }
        token = reply.token
        maybe = reply.maybe
    }

    private fun resume(channel: SecureChannel) {
        // No se revela ningún nombre de canción hasta comprobar que es el mismo dispositivo.
        channel.sendJson(Offer("", emptyList(), proof(token, "envia", channel)))
        val reply = channel.receiveJson<Reply>()
        if (!reply.accepted) throw Rejected(reply.reason.forDisplay().ifBlank { "El otro dispositivo ya no espera este envío" })
        if (!sameText(reply.proof, proof(token, "recibe", channel))) throw IOException("No es el mismo dispositivo")
        reply.done.forEach { (i, r) -> if (i in results.indices) results[i] = r.clean() }
    }

    private fun FileResult.clean() = copy(name = name.forDisplay(), message = message.forDisplay())

    private fun sendFiles(channel: SecureChannel, guard: StallGuard, progress: Progress) {
        val buffer = ByteArray(Limits.CHUNK)
        var before = 0L
        for (i in files.indices) {
            val size = infos[i].size
            if (results[i] == null) results[i] = sendFile(channel, guard, i, buffer) { progress.update(i, files.size, infos[i].name, before + it, totalBytes) }
            before += size
            progress.update(i, files.size, infos[i].name, before, totalBytes)
        }
    }

    private fun sendFile(channel: SecureChannel, guard: StallGuard, i: Int, buffer: ByteArray, onBytes: (Long) -> Unit): FileResult {
        val item = files[i]
        val size = infos[i].size
        guard.allow(Limits.RESULT_MS)
        // Una canción borrada o editada mientras tanto se omite sin detener las demás.
        val readable = item.file.isFile && item.file.length() == size && item.file.canRead()
        val known = if (readable && i in maybe) runCatching { sha256(item.file) }.getOrNull() else null
        channel.sendJson(FileStart(i, known, !readable))
        channel.receiveJson<Want>().result?.let { return it.clean() }
        guard.allow()
        val hash = MessageDigest.getInstance("SHA-256")
        var left = size
        item.file.inputStream().use { input ->
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) throw IOException("${item.file.name} cambió durante el envío")
                hash.update(buffer, 0, n)
                channel.checkCancelled()
                channel.send(T_DATA, buffer, n)
                guard.advanced(n)
                left -= n
                onBytes(size - left)
            }
        }
        channel.sendJson(FileEnd(hash.digest().hex(), item.lyrics?.invoke()?.take(Limits.LYRICS)))
        guard.allow(Limits.RESULT_MS)
        return channel.receiveJson<FileResult>().clean()
    }
}

/** Canciones que ya están en este dispositivo, reconocidas por su contenido. */
interface Known {
    fun sizes(): Set<Long>
    fun has(size: Long, sha256: String): Boolean

    object None : Known {
        override fun sizes() = emptySet<Long>()
        override fun has(size: Long, sha256: String) = false
    }
}

/** Una conexión que no pertenece al envío en curso. */
class Unrelated(message: String) : IOException(message)

/** Recibe un envío, que puede llegar en varias conexiones si la red se corta. */
class Receiver(
    /** Carpeta privada donde cada archivo espera hasta superar el análisis. */
    private val quarantine: File,
    private val inspect: (File, String) -> Inspection,
    private val freeSpace: () -> Long,
    /** Pregunta a quien recibe; bloquea hasta que responda. La última función indica si quien envía ya se fue. */
    private val confirm: (Offer, String, () -> Boolean) -> Boolean,
    /** Pasa el archivo aprobado a la biblioteca y devuelve un mensaje. */
    private val deliver: (File, String, Received) -> String,
    private val progress: Progress,
    private val stallMs: Int = Limits.STALL_MS,
    private val known: Known = Known.None,
) {
    private class Approved(val offer: Offer, val token: String, val maybe: Set<Int>) {
        val results = arrayOfNulls<FileResult>(offer.files.size)
    }

    private var approved: Approved? = null
    @Volatile var channel: SecureChannel? = null
        private set
    val resumable get() = approved != null
    val completed get() = approved?.results?.count { it?.ok == true } ?: 0
    val total get() = approved?.results?.size ?: 0

    /** Vacío si se rechazó. Si falla y [resumable] es cierto, basta otra llamada con la conexión nueva. */
    fun run(socket: Socket): List<FileResult> {
        socket.soTimeout = Limits.HANDSHAKE_MS
        val (channel, raw) = withDeadline(socket, Limits.HANDSHAKE_MS) {
            val c = SecureChannel.open(socket, sender = false)
            c to c.receiveJson<Offer>()
        }
        val current = approved
        val a = when {
            raw.resume != null -> {
                if (current == null || !sameText(raw.resume, proof(current.token, "envia", channel))) refuse(channel, "Ese envío ya no está activo")
                channel.sendJson(Reply(true, proof = proof(current.token, "recibe", channel), done = current.results.withIndex().filter { it.value != null }.associate { it.index to it.value!! }))
                current
            }
            current != null -> refuse(channel, "El otro dispositivo está ocupado con otro envío")
            else -> approve(socket, channel, raw) ?: return emptyList()
        }
        this.channel = channel
        socket.soTimeout = 0 // De la espera se encarga el vigilante.
        quarantine.mkdirs()
        guarded(socket, stallMs) { guard -> receiveFiles(channel, guard, a) }
        return a.results.map { it!! }
    }

    private fun refuse(channel: SecureChannel, reason: String): Nothing {
        channel.sendJson(Reply(false, reason))
        throw Unrelated(reason)
    }

    private fun approve(socket: Socket, channel: SecureChannel, raw: Offer): Approved? {
        val sizes = known.sizes()
        val problem = when {
            raw.files.isEmpty() || raw.files.size > Limits.FILES -> "Se admiten entre 1 y ${Limits.FILES} canciones por envío"
            raw.files.any { it.size !in 1..Limits.FILE_SIZE } -> "Hay un archivo vacío o de más de 1 GB"
            // Lo que probablemente ya está aquí no cuenta: así se puede completar un envío grande a medias.
            raw.files.sumOf { if (it.size in sizes) 0 else it.size } > freeSpace() - MARGIN -> "No hay espacio suficiente en el otro dispositivo"
            else -> null
        }
        if (problem != null) refuse(channel, problem)
        val offer = Offer(safeName(raw.sender, null).take(40), raw.files.map { it.copy(name = safeName(it.name, null)) })
        if (!confirm(offer, channel.code, { channel.peerGone(socket, 500) })) {
            channel.sendJson(Reply(false))
            return null
        }
        val token = ByteArray(32).also(java.security.SecureRandom()::nextBytes).hex()
        val a = Approved(offer, token, offer.files.indices.filter { offer.files[it].size in sizes }.toSet())
        channel.sendJson(Reply(true, token = token, maybe = a.maybe))
        return a
    }

    private fun receiveFiles(channel: SecureChannel, guard: StallGuard, a: Approved) {
        val files = a.offer.files
        val totalBytes = files.sumOf { it.size }
        var before = 0L
        for ((i, info) in files.withIndex()) {
            if (a.results[i] == null) {
                val temp = File(quarantine, "${UUID.randomUUID()}.part")
                try {
                    receiveFile(channel, guard, temp, a, i) { progress.update(i, files.size, info.name, before + it, totalBytes) }
                } finally {
                    temp.delete()
                }
            }
            before += info.size
            progress.update(i, files.size, info.name, before, totalBytes)
        }
    }

    private fun receiveFile(channel: SecureChannel, guard: StallGuard, temp: File, a: Approved, i: Int, onBytes: (Long) -> Unit) {
        val info = a.offer.files[i]
        guard.allow(Limits.RESULT_MS)
        val start = channel.receiveJson<FileStart>()
        if (start.index != i) throw IOException("Llegó una canción fuera de orden")
        // Solo ahora consta que quien envía recibió la clave para reanudar. Antes, un corte
        // dejaría a este dispositivo esperando a alguien que ya no puede volver.
        approved = a
        guard.allow(Limits.RESULT_MS)
        val early = when {
            start.missing -> FileResult(info.name, false, "Ya no estaba disponible en el dispositivo que envía")
            start.sha256 != null && known.has(info.size, start.sha256) -> FileResult(info.name, true, "Ya la tenías", skipped = true)
            freeSpace() < info.size * 2 + MARGIN / 4 -> FileResult(info.name, false, "No quedaba espacio")
            else -> null
        }
        // El resultado se anota antes de avisar: si la conexión cae justo aquí, no se repite el trabajo.
        if (early != null) a.results[i] = early
        channel.sendJson(Want(early))
        if (early != null) return

        guard.allow()
        val hash = MessageDigest.getInstance("SHA-256")
        var left = info.size
        temp.outputStream().use { out ->
            while (left > 0) {
                val data = channel.receive(T_DATA, Limits.CHUNK)
                if (data.isEmpty() || data.size > left) throw IOException("El envío no coincide con lo anunciado")
                out.write(data)
                hash.update(data)
                left -= data.size
                guard.advanced(data.size)
                onBytes(info.size - left)
            }
        }
        val end = channel.receiveJson<FileEnd>()
        val sha = hash.digest().hex()
        guard.allow(Limits.RESULT_MS)
        val result = if (end.sha256 != sha) FileResult(info.name, false, "Llegó dañado")
        else when (val check = inspect(temp, info.name)) {
            is Inspection.Blocked -> FileResult(info.name, false, check.reason)
            is Inspection.Safe -> {
                val name = safeName(info.name, check.format)
                try {
                    FileResult(name, true, deliver(temp, name, Received(info, end.lyrics?.take(Limits.LYRICS), sha)))
                } catch (e: IOException) {
                    FileResult(name, false, "No se pudo guardar")
                }
            }
        }
        a.results[i] = result
        channel.sendJson(result)
    }

    private companion object { const val MARGIN = 200L shl 20 }
}
