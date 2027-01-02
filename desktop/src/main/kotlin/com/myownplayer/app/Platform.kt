package com.myownplayer.app

import com.myownplayer.app.data.Tab
import java.io.File

/** Lo que el código común necesita de cada sistema. La app del teléfono define estas mismas funciones. */
fun systemDeviceName(): String = listOf({ System.getenv("COMPUTERNAME") }, { File("/etc/hostname").readText() }, { java.net.InetAddress.getLocalHost().hostName })
    .firstNotNullOfOrNull { runCatching(it).getOrNull()?.trim()?.removeSuffix(".local")?.takeIf(String::isNotEmpty) }?.let { "PC $it" } ?: "PC"

fun elapsedMs(): Long = System.nanoTime() / 1_000_000
val MISSING_TABS = setOf(Tab.YOUTUBE)

enum class Os { LINUX, WINDOWS, MAC;
    companion object {
        val current = System.getProperty("os.name").lowercase().let { if ("win" in it) WINDOWS else if ("mac" in it) MAC else LINUX }
    }
}

/** Rutas con «/» en todos los sistemas, que es como las guarda la biblioteca. */
val File.unixPath: String get() = absoluteFile.invariantSeparatorsPath

object Dirs {
    val home = File(System.getProperty("user.home")).absoluteFile

    /** Ajustes y biblioteca. */
    val data: File = when (Os.current) {
        Os.WINDOWS -> File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "MyOwnPlayer")
        Os.MAC -> File(home, "Library/Application Support/MyOwnPlayer")
        Os.LINUX -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") } ?: "$home/.local/share", "MyOwnPlayer")
    }
    val cache = File(data, "temporal")

    /** La carpeta de música del sistema, que en Linux depende del idioma. */
    val music: File = (if (Os.current != Os.LINUX) null else runCatching {
        File(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "user-dirs.dirs").readLines()
            .firstNotNullOfOrNull { Regex("""XDG_MUSIC_DIR="(.+)"""").matchEntire(it.trim())?.groupValues?.get(1) }
            ?.replace("\$HOME", home.path)?.let(::File)?.takeIf { it.isDirectory && it != home }
    }.getOrNull()) ?: File(home, "Music")
}
