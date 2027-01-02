package com.myownplayer.app.scan

import com.myownplayer.app.Dirs
import com.myownplayer.app.Os
import com.myownplayer.app.unixPath
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Busca en la carpeta personal: /home/alguien, C:/Users/alguien o /Users/alguien. */
class HomeSource(val root: File = Dirs.home) : MusicSource {
    /** Carpetas del sistema o de programas: enormes y sin música. */
    private val blocked = when (Os.current) {
        Os.WINDOWS -> listOf("AppData")
        Os.MAC -> listOf("Library")
        Os.LINUX -> listOf("snap")
    }.map { File(root, it) }.toSet()
    private val programs = setOf("node_modules", "site-packages", "__pycache__")

    override fun hasAccess() = true

    override fun files(filter: ScanFilter): Sequence<File> = root.walkTopDown()
        .onEnter { it == root || (it !in blocked && it.name !in programs && filter.acceptsFolder(it.unixPath) && !hidden(it) && !Files.isSymbolicLink(it.toPath())) }
        .filter { filter.acceptsFile(it.name) && it.isFile }
        .map { File(it.unixPath) }

    /** En Windows lo oculto no se distingue por el nombre. */
    private fun hidden(f: File) = Os.current == Os.WINDOWS && f.isHidden

    override fun createdDates(): Map<String, Long> = Dates

    /** Se consulta archivo por archivo, solo para los nuevos. */
    private object Dates : AbstractMap<String, Long>() {
        override val entries = emptySet<Map.Entry<String, Long>>()
        override fun get(key: String): Long? = runCatching {
            Files.readAttributes(File(key).toPath(), BasicFileAttributes::class.java).creationTime().toMillis()
        }.getOrNull()?.takeIf { it > 0 }
    }
}
