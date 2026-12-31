package com.myownplayer.app.scan

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.data.Settings

/** Reglas puras que deciden qué entra en la biblioteca. */
class ScanFilter(private val settings: Settings) {
    private val names = settings.excludedFolders.filterNot { it.startsWith("/") }.map { it.lowercase() }.toSet()
    private val paths = settings.excludedFolders.filter { it.startsWith("/") }.map { it.trimEnd('/') }

    fun acceptsFolder(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (!settings.includeHidden && name.startsWith(".")) return false
        if (name.lowercase() in names) return false
        return paths.none { path == it || path.startsWith("$it/") }
    }

    fun acceptsFile(name: String): Boolean {
        if (!settings.includeHidden && name.startsWith(".")) return false
        return AudioFormat.ofName(name) in settings.formats
    }

    fun acceptsDuration(ms: Long) = ms >= settings.minDurationSec * 1000L

    /** Comprueba una ruta completa, carpeta por carpeta, a partir de [root]. */
    fun acceptsPath(path: String, root: String): Boolean {
        val parts = path.removePrefix(root).trim('/').split('/')
        var current = root.trimEnd('/')
        for (folder in parts.dropLast(1)) {
            current += "/$folder"
            if (!acceptsFolder(current)) return false
        }
        return acceptsFile(parts.last())
    }
}
