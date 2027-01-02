package com.myownplayer.app.playback

import com.myownplayer.app.Dirs
import com.myownplayer.app.Os
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * FFmpeg incluido con la app, siempre en un proceso aparte: si un archivo manipulado lo hace fallar,
 * solo se pierde esa canción. Está compilado sin red y sin más formatos que los de la app.
 */
object Ffmpeg {
    const val RATE = 48_000
    /** Muestras de 16 bits en estéreo. */
    const val FRAME = 4

    private val program: File by lazy {
        val name = if (Os.current == Os.WINDOWS) "ffmpeg.exe" else "ffmpeg"
        val arm = System.getProperty("os.arch") in listOf("aarch64", "arm64")
        val system = when (Os.current) { Os.LINUX -> "linux"; Os.WINDOWS -> "windows"; Os.MAC -> "macos" } + if (arm) "-arm64" else "-x64"
        val packaged = System.getProperty("compose.application.resources.dir")?.let { File(it, name) }
        val development = File(System.getProperty("myownplayer.recursos") ?: "recursos", "$system/$name")
        listOfNotNull(packaged, development).firstOrNull { it.isFile }?.let(::runnable) ?: error("Falta FFmpeg en la instalación")
    }

    /** Algunos instaladores pierden el permiso de ejecución; si no se puede devolver, se usa una copia propia. */
    internal fun runnable(f: File, folder: File = Dirs.data): File = if (f.canExecute() || f.setExecutable(true)) f else
        File(folder, f.name).also { folder.mkdirs(); f.copyTo(it, overwrite = true); check(it.setExecutable(true)) }

    private fun start(vararg args: String, showErrors: Boolean = false): Process = ProcessBuilder(program.path, "-nostdin", "-hide_banner", "-max_alloc", "134217728", *args).apply {
        // No hereda nada de quien usa la PC, salvo lo que Windows necesita para arrancar un programa.
        environment().keys.retainAll { it.equals("SystemRoot", true) || it.equals("TEMP", true) }
        directory(program.parentFile)
        if (!showErrors) redirectError(ProcessBuilder.Redirect.DISCARD)
    }.start()

    /** «file:» evita que un nombre como «http:algo.mp3» se interprete como otra cosa. */
    private fun input(file: File) = arrayOf("-protocol_whitelist", "file", "-i", "file:${file.absolutePath}")

    /** Audio sin comprimir a partir de [startMs]. */
    fun decode(file: File, startMs: Long): Process = start(
        "-v", "quiet", "-threads", "1", *(if (startMs > 0) arrayOf("-ss", "%d.%03d".format(java.util.Locale.ROOT, startMs / 1000, startMs % 1000)) else emptyArray()),
        *input(file), "-map", "0:a:0", "-ac", "2", "-ar", "$RATE", "-f", "s16le", "pipe:1",
    )

    class Probe(val video: Boolean, val playable: Boolean)

    /** Abre el archivo y descodifica un instante. Nulo si no se pudo ni abrir. */
    fun probe(file: File): Probe? {
        val p = start("-v", "info", *input(file), "-map", "0:a:0", "-t", "1", "-ac", "2", "-ar", "$RATE", "-f", "s16le", "pipe:1", showErrors = true)
        val log = StringBuilder()
        val errors = Thread { runCatching { p.errorStream.bufferedReader().useLines { l -> l.forEach { if (log.length < 100_000) log.append(it.take(500)).append('\n') } } } }.apply { isDaemon = true; start() }
        // Una cabecera falsa puede tenerlo mucho rato calculando; a un archivo sano le sobra con décimas de segundo.
        val timer = java.util.Timer(true).apply { schedule(object : java.util.TimerTask() { override fun run() { p.destroyForcibly() } }, 6_000) }
        return try {
            val bytes = p.inputStream.use { it.readNBytes(FRAME * RATE) }
            if (!p.waitFor(5, TimeUnit.SECONDS)) return null
            errors.join(2000)
            val video = log.lines().any { "Stream #" in it && "Video:" in it && "(attached pic)" !in it }
            Probe(video, bytes.isNotEmpty())
        } catch (e: java.io.IOException) { null } finally { timer.cancel(); p.destroyForcibly() }
    }
}
