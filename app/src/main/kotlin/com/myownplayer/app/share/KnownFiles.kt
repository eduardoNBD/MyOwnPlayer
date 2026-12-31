package com.myownplayer.app.share

import java.io.File

/**
 * Reconoce canciones por contenido. Además de la biblioteca guarda una lista de lo recibido,
 * porque una canción cuya letra o datos se editaron ya no es idéntica a la original.
 */
class KnownFiles(private val ledger: File, private val library: () -> List<File>) : Known {
    private class Entry(val size: Long, val sha256: String, val path: String)

    private val hashes = HashMap<String, String>()
    private var received = emptyList<Entry>()
    private var bySize = emptyMap<Long, List<File>>()

    @Synchronized override fun sizes(): Set<Long> {
        received = runCatching { ledger.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            val size = p[0].toLongOrNull()
            if (p.size == 3 && size != null && File(p[2]).isFile) Entry(size, p[1], p[2]) else null
        }
        bySize = library().filter { it.isFile }.groupBy { it.length() }
        return bySize.keys + received.map { it.size }
    }

    @Synchronized override fun has(size: Long, sha256: String): Boolean =
        received.any { it.size == size && it.sha256 == sha256 && File(it.path).isFile } ||
            bySize[size].orEmpty().any { f -> f.length() == size && runCatching { hashes.getOrPut("${f.path}:${f.lastModified()}") { sha256(f) } }.getOrNull() == sha256 }

    @Synchronized fun add(size: Long, sha256: String, file: File) {
        runCatching { ledger.appendText("$size\t$sha256\t${file.path}\n") }
        received = received + Entry(size, sha256, file.path)
    }
}
