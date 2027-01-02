package com.myownplayer.app

import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread

/** Dice qué música hay y dónde: solo para quien usa la PC. */
internal fun privateFolder(dir: File) {
    dir.mkdirs()
    runCatching { Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------")) }
}

/**
 * Una sola app abierta por persona: dos se pisarían la biblioteca y los ajustes. Quien llega segundo
 * pide a la primera que se muestre y se va. Se hablan por un archivo de la carpeta privada, no por la red.
 */
class SingleInstance private constructor(private val file: FileChannel?, private val lock: FileLock?, private val door: File) : AutoCloseable {
    /** Trae la ventana al frente. Mientras no exista no hace falta: está a punto de salir. */
    @Volatile var show: () -> Unit = {}
    /** Se está cerrando: quien llegue debe esperar y abrirse después. */
    @Volatile var closing = false

    private val server = runCatching {
        // Si la app se cerró a la fuerza, el archivo sigue ahí y nadie atiende.
        door.delete()
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply { bind(UnixDomainSocketAddress.of(door.path)) }
    }.getOrNull()

    init {
        if (server != null) thread(name = "una-sola", isDaemon = true) {
            while (server.isOpen) {
                val c = try { server.accept() } catch (e: IOException) { if (!server.isOpen) break; Thread.sleep(200); continue }
                runCatching { c.use { val shown = !closing; if (shown) show(); it.write(ByteBuffer.wrap(byteArrayOf(if (shown) SHOWN else CLOSING))) } }
            }
        }
    }

    override fun close() {
        runCatching { server?.close() }
        if (server != null) door.delete()
        runCatching { lock?.release() }
        runCatching { file?.close() }
    }

    sealed interface Result {
        class First(val instance: SingleInstance) : Result
        /** Ya había una y se ha mostrado. */
        data object Shown : Result
        /** Ya hay una, pero no contesta. */
        data object Silent : Result
    }

    companion object {
        private const val CLOSING: Byte = 0
        private const val SHOWN: Byte = 1

        fun claim(dir: File, silenceMs: Long = 4_000, closingMs: Long = 15_000): Result {
            privateFolder(dir)
            val door = File(dir, "abierta.sock")
            val start = elapsedMs()
            var limit = silenceMs
            while (true) {
                var file: FileChannel? = null
                var canLock = true
                val lock = try {
                    file = FileChannel.open(File(dir, "abierta").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                    file.tryLock()
                } catch (e: OverlappingFileLockException) { null } catch (e: IOException) { canLock = false; null }
                if (lock != null) return Result.First(SingleInstance(file, lock, door))
                runCatching { file?.close() }
                when (ask(door)) {
                    SHOWN -> return Result.Shown
                    CLOSING -> limit = closingMs
                    // Algunas carpetas de red no admiten bloqueos: ahí decide si alguien contesta.
                    else -> if (!canLock) return Result.First(SingleInstance(null, null, door))
                }
                if (elapsedMs() - start > limit) return Result.Silent
                Thread.sleep(100)
            }
        }

        /** Nulo si nadie contesta. */
        private fun ask(door: File): Byte? = runCatching {
            SocketChannel.open(StandardProtocolFamily.UNIX).use { c ->
                // Si la otra está colgada no se espera para siempre.
                val timer = java.util.Timer(true).apply { schedule(object : java.util.TimerTask() { override fun run() { runCatching { c.close() } } }, 3_000) }
                try {
                    c.connect(UnixDomainSocketAddress.of(door.path))
                    val b = ByteBuffer.allocate(1)
                    if (c.read(b) == 1) b[0] else null
                } finally { timer.cancel() }
            }
        }.getOrNull()
    }
}
