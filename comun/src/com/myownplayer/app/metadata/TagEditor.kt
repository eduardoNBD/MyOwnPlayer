package com.myownplayer.app.metadata

import com.myownplayer.app.metadata.tags.AudioTags
import com.myownplayer.app.metadata.tags.CoverChange
import java.io.File
import java.io.IOException

data class TagInfo(
    val title: String = "", val artist: String = "", val album: String = "",
    val genre: String = "", val year: String = "", val trackNumber: String = "", val durationMs: Long = 0,
)

class TagEditor(
    /** Avisa al sistema de que un archivo cambió. */
    private val notifySystem: (File) -> Unit = {},
    /** Duración según el sistema, para lo que nuestro lector no sabe calcular. */
    private val systemDuration: (File) -> Long = { 0 },
) {

    fun read(file: File): TagInfo {
        val tags = AudioTags.read(file)
        fun get(key: String) = tags.fields[key]?.firstOrNull().orEmpty().asField()
        return TagInfo(
            get("TITLE"), tags.fields["ARTIST"]?.take(20)?.joinToString(", ") { it.asField() }.orEmpty().asField(), get("ALBUM"), get("GENRE"), get("DATE"),
            get("TRACKNUMBER"), if (tags.durationMs > 0) tags.durationMs else systemDuration(file),
        )
    }

    fun cover(file: File): ByteArray? = AudioTags.cover(file)

    fun lyrics(file: File): Lyrics? {
        val tagged = AudioTags.read(file).fields.entries.filter { isLyricsKey(it.key) }
            .flatMap { it.value }.filter { it.isNotBlank() }.map { it.take(MAX_LYRICS.toInt()) }
        val sidecar = sidecar(file)?.takeIf { it.isFile && it.length() < MAX_LYRICS }?.let { runCatching { it.readText() }.getOrNull() }
        val all = (tagged + listOfNotNull(sidecar)).filter { it.isNotBlank() }.map { Lyrics(it) }
        return all.firstOrNull { it.synced.isNotEmpty() } ?: all.firstOrNull()
    }

    /** Guarda la letra dentro de la canción; si el formato no admite metadatos usa un .lrc junto a ella. */
    fun saveLyrics(file: File, text: String) {
        val clean = text.replace("\r\n", "\n").trim()
        val side = sidecar(file)
        if (!AudioTags.canWrite(file)) {
            if (side == null) throw IOException("La letra de esta canción es un enlace a otro tipo de archivo")
            if (clean.isEmpty()) side.delete() else side.writeText(clean)
        } else {
            edit(file, mapOf("LYRICS" to clean.ifEmpty { null }))
            // Un .lrc previo ganaría o reaparecería al leer; se actualiza para que ambos coincidan.
            if (side != null && side.exists()) { if (clean.isEmpty()) side.delete() else side.writeText(clean) }
        }
        notifySystem(file)
    }

    fun saveInfo(file: File, info: TagInfo, cover: CoverChange?) {
        if (!AudioTags.canWrite(file)) throw IOException("Este formato no admite metadatos")
        // Solo lo que cambió: así no se pierde, por ejemplo, una lista de artistas que se muestra en una línea.
        val old = read(file)
        val changes = listOf(
            Triple("TITLE", old.title, info.title), Triple("ARTIST", old.artist, info.artist), Triple("ALBUM", old.album, info.album),
            Triple("GENRE", old.genre, info.genre), Triple("DATE", old.year, info.year), Triple("TRACKNUMBER", old.trackNumber, info.trackNumber),
        ).filter { (_, before, after) -> before != after.trim() }.associate { (key, _, after) -> key to after.trim().ifEmpty { null } }
        if (changes.isEmpty() && cover == null) return
        edit(file, changes, cover)
        notifySystem(file)
    }

    /** Edita una copia y la intercambia al final: un fallo a medias nunca daña la canción original. */
    private fun edit(link: File, fields: Map<String, String?>, cover: CoverChange? = null) {
        // Si es un enlace se edita la canción a la que apunta; si no, el enlace se convertiría en una copia suelta.
        val file = if (java.nio.file.Files.isSymbolicLink(link.toPath())) link.canonicalFile else link
        val temp = File(file.parentFile, ".${java.util.UUID.randomUUID()}.mop-tmp")
        try {
            AudioTags.write(file, temp, fields, cover)
            runCatching { java.nio.file.Files.setPosixFilePermissions(temp.toPath(), java.nio.file.Files.getPosixFilePermissions(file.toPath())) }
            // renameTo no reemplaza un archivo que ya existe en Windows.
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    companion object {
        /** Unas diez veces una canción larga con tiempos; más texto congela la pantalla. */
        const val MAX_LYRICS = 30_000L

        /** Un título de varios MB no cabe en una fila de la base de datos y cerraría la app en cada arranque. */
        const val MAX_FIELD = 300
        private fun String.asField() = take(MAX_FIELD).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        /**
         * El .lrc que acompaña a la canción. Nulo si es un enlace a otro tipo de archivo: en una carpeta descargada
         * podría apuntar a una clave privada, que se enviaría como letra o se borraría al editarla.
         */
        fun sidecar(file: File): File? = File(file.parentFile, "${file.nameWithoutExtension}.lrc")
            .takeIf { f -> !java.nio.file.Files.isSymbolicLink(f.toPath()) || runCatching { f.canonicalFile.extension.equals("lrc", true) }.getOrDefault(false) }
        private fun isLyricsKey(key: String) = key.uppercase().let { it.startsWith("LYRICS") || it.startsWith("UNSYNCEDLYRICS") }
    }
}
