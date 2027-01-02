package com.myownplayer.app.playback

import java.io.File
import java.io.InputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread

/** Salida de sonido; aparte para poder probar el motor sin altavoces. */
interface AudioOut {
    fun write(data: ByteArray, count: Int)
    /** Muestras que ya se han oído desde que se abrió. */
    val played: Long
    fun pause()
    fun resume()
    /** Espera a que suene lo pendiente. */
    fun drain()
    fun close()
}

class SpeakerOut : AudioOut {
    private val line: SourceDataLine = AudioFormat(Ffmpeg.RATE.toFloat(), 16, 2, true, false).let { f ->
        AudioSystem.getSourceDataLine(f).apply { open(f, Ffmpeg.RATE * Ffmpeg.FRAME / 4); start() }
    }
    override fun write(data: ByteArray, count: Int) { line.write(data, 0, count) }
    override val played get() = line.longFramePosition
    override fun pause() = line.stop()
    override fun resume() = line.start()
    override fun drain() = line.drain()
    override fun close() { runCatching { line.stop(); line.flush() }; runCatching { line.close() } }
}

/**
 * Hace sonar un archivo y, al terminar, el que indique [next] sin cortar la salida.
 * Cada [play] o [stop] deja sin efecto lo anterior.
 */
class Engine(
    private val effects: Equalizer, private val openOut: () -> AudioOut = ::SpeakerOut,
    /** Pasó sola a la siguiente. */
    private val onAdvance: (session: Int) -> Unit,
    /** Terminó y no había siguiente. */
    private val onEnd: (session: Int) -> Unit,
    /** No se pudo reproducir; el texto dice por qué. */
    private val onError: (session: Int, message: String, deviceFault: Boolean) -> Unit,
) {
    private inner class Run(val id: Int, file: File, startMs: Long, paused: Boolean) {
        val lock = Object()
        var paused = paused
        var dead = false
        var out: AudioOut? = null
        var process: Process? = null
        /** Momento de la canción y muestra de la salida en que empezó lo que suena ahora. */
        @Volatile var baseMs = startMs
        @Volatile var baseFrame = 0L
        private val worker = thread(name = "musica-$id", isDaemon = true) { play(file, startMs) }

        private fun play(first: File, startMs: Long) {
            var file = first
            var from = startMs
            var written = 0L
            val buffer = ByteArray(Ffmpeg.FRAME * 2048)
            try {
                // En pausa ni se abre el altavoz ni se descodifica nada.
                synchronized(lock) { while (this.paused && !dead) lock.wait(); if (dead) return }
                val out = try { openOut() } catch (e: Exception) { onError(id, "No se encontró una salida de sonido", true); return }
                synchronized(lock) { if (dead) { out.close(); return }; this.out = out }
                while (true) {
                    val p = Ffmpeg.decode(file, from)
                    synchronized(lock) { process = p; if (dead) { p.destroyForcibly(); return } }
                    val startFrame = written
                    var heard = from
                    if (written == 0L) { baseMs = from; baseFrame = 0 }
                    p.inputStream.use { input ->
                        while (true) {
                            val n = fill(input, buffer)
                            if (n <= 0) break
                            synchronized(lock) { while (this.paused && !dead) lock.wait(); if (dead) return }
                            effects.process(buffer, n)
                            out.write(buffer, n)
                            written += n / Ffmpeg.FRAME
                            // La posición cambia de canción cuando de verdad empieza a oírse la nueva.
                            if (startFrame > 0 && baseFrame != startFrame && out.played >= startFrame) { baseMs = heard; baseFrame = startFrame; if (!dead) onAdvance(id) }
                        }
                    }
                    if (synchronized(lock) { dead }) return
                    if (written == startFrame) { onError(id, "No se pudo reproducir «${file.nameWithoutExtension}»", false); return }
                    if (startFrame > 0 && baseFrame != startFrame) { waitFor(out, startFrame); baseMs = heard; baseFrame = startFrame; onAdvance(id) }
                    val following = next
                    if (following == null) {
                        out.drain()
                        if (!synchronized(lock) { dead }) onEnd(id)
                        return
                    }
                    file = following; from = 0
                }
            } catch (e: java.io.IOException) {
                if (!synchronized(lock) { dead }) onError(id, "No se pudo reproducir «${file.nameWithoutExtension}»", false)
            } catch (_: InterruptedException) {
            } finally {
                process?.destroyForcibly()
                out?.close()
            }
        }

        private fun waitFor(out: AudioOut, frame: Long) { while (out.played < frame && !synchronized(lock) { dead }) Thread.sleep(5) }

        /** Siempre múltiplos de una muestra, salvo que el archivo termine. */
        private fun fill(input: InputStream, b: ByteArray): Int {
            val n = input.readNBytes(b, 0, b.size)
            return n - n % Ffmpeg.FRAME
        }

        fun pause(on: Boolean) = synchronized(lock) {
            if (paused == on) return@synchronized
            paused = on
            out?.let { if (on) it.pause() else it.resume() }
            lock.notifyAll()
        }

        fun kill() {
            synchronized(lock) { dead = true; lock.notifyAll() }
            process?.destroyForcibly()
            // Cerrar la salida desbloquea una escritura pendiente y calla al instante.
            out?.close()
        }

        val positionMs get() = baseMs + (((out?.played ?: 0) - baseFrame).coerceAtLeast(0)) * 1000 / Ffmpeg.RATE
    }

    @Volatile var next: File? = null
    @Volatile private var run: Run? = null
    private var count = 0
    val session get() = run?.id ?: 0
    val positionMs get() = run?.positionMs ?: 0

    fun play(file: File, startMs: Long, paused: Boolean) { run?.kill(); next = null; run = Run(++count, file, startMs, paused) }
    fun pause(on: Boolean) { run?.pause(on) }
    fun stop() { run?.kill(); run = null; next = null }
}
