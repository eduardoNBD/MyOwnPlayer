package com.myownplayer.app.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.ParcelFileDescriptor
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import com.myownplayer.app.data.AudioFormat
import java.io.File
import java.io.IOException

data class TagInfo(
    val title: String = "", val artist: String = "", val album: String = "",
    val genre: String = "", val year: String = "", val trackNumber: String = "", val durationMs: Long = 0,
)

/** Portada nueva; [data] nulo significa quitar la actual. */
class CoverChange(val data: ByteArray?, val mime: String = "image/jpeg")

class TagEditor(private val context: Context) {

    // TagLib se queda con el descriptor y lo cierra; por eso se entrega con detachFd().
    private fun fd(file: File, write: Boolean = false) = ParcelFileDescriptor.open(
        file, if (write) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY,
    ).detachFd()

    private fun properties(file: File): HashMap<String, Array<String>> =
        runCatching { TagLib.getMetadata(fd(file), false)?.propertyMap }.getOrNull() ?: HashMap()

    fun read(file: File): TagInfo {
        val p = properties(file)
        fun get(key: String) = p[key]?.firstOrNull().orEmpty().asField()
        val length = runCatching { TagLib.getAudioProperties(fd(file))?.length?.toLong() }.getOrNull() ?: 0
        return TagInfo(
            get("TITLE"), p["ARTIST"]?.take(20)?.joinToString(", ") { it.asField() }.orEmpty().asField(), get("ALBUM"), get("GENRE"), get("DATE"),
            get("TRACKNUMBER"), if (length > 0) length else retrieverDuration(file),
        )
    }

    private fun retrieverDuration(file: File): Long = runCatching {
        MediaMetadataRetriever().use {
            it.setDataSource(file.path)
            it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
        }
    }.getOrNull() ?: 0

    fun cover(file: File): ByteArray? = runCatching { TagLib.getFrontCover(fd(file))?.data }.getOrNull()

    fun lyrics(file: File): Lyrics? {
        val tagged = properties(file).entries.filter { isLyricsKey(it.key) }
            .flatMap { it.value.asList() }.filter { it.isNotBlank() }.map { it.take(MAX_LYRICS.toInt()) }
        val sidecar = sidecar(file).takeIf { it.isFile && it.length() < MAX_LYRICS }?.let { runCatching { it.readText() }.getOrNull() }
        val all = (tagged + listOfNotNull(sidecar)).filter { it.isNotBlank() }.map { Lyrics(it) }
        return all.firstOrNull { it.synced.isNotEmpty() } ?: all.firstOrNull()
    }

    /** Guarda la letra dentro de la canción; si el formato no admite metadatos usa un .lrc junto a ella. */
    fun saveLyrics(file: File, text: String) {
        val clean = text.replace("\r\n", "\n").trim()
        val side = sidecar(file)
        if (AudioFormat.ofName(file.name) == AudioFormat.AAC) {
            if (clean.isEmpty()) side.delete() else side.writeText(clean)
        } else {
            edit(file) { p ->
                p.keys.filter(::isLyricsKey).forEach(p::remove)
                if (clean.isNotEmpty()) p["LYRICS"] = arrayOf(clean)
            }
            // Un .lrc previo ganaría o reaparecería al leer; se actualiza para que ambos coincidan.
            if (side.exists()) { if (clean.isEmpty()) side.delete() else side.writeText(clean) }
        }
        notifySystem(file)
    }

    fun saveInfo(file: File, info: TagInfo, cover: CoverChange?) {
        if (AudioFormat.ofName(file.name) == AudioFormat.AAC) throw IOException("El formato AAC no admite metadatos")
        edit(file, cover) { p ->
            fun set(key: String, value: String) { if (value.isBlank()) p.remove(key) else p[key] = arrayOf(value.trim()) }
            set("TITLE", info.title); set("ARTIST", info.artist); set("ALBUM", info.album)
            set("GENRE", info.genre); set("DATE", info.year); set("TRACKNUMBER", info.trackNumber)
        }
        notifySystem(file)
    }

    /** Edita una copia y la intercambia al final: un fallo a medias nunca daña la canción original. */
    private fun edit(file: File, cover: CoverChange? = null, change: (HashMap<String, Array<String>>) -> Unit) {
        val temp = File(file.parentFile, ".${java.util.UUID.randomUUID()}.mop-tmp")
        try {
            file.copyTo(temp, overwrite = true)
            val p = TagLib.getMetadata(fd(temp), false)?.propertyMap ?: throw IOException("No se pudieron leer los metadatos")
            change(p)
            if (!TagLib.savePropertyMap(fd(temp, true), p)) throw IOException("No se pudieron guardar los metadatos")
            if (cover != null) {
                val pictures = cover.data?.let { arrayOf(Picture(it, "", "Front Cover", cover.mime)) } ?: emptyArray()
                if (!TagLib.savePictures(fd(temp, true), pictures)) throw IOException("No se pudo guardar la portada")
            }
            val before = TagLib.getAudioProperties(fd(file))?.length ?: 0
            val after = TagLib.getAudioProperties(fd(temp))?.length ?: 0
            if (kotlin.math.abs(before - after) > 1000) throw IOException("La comprobación del audio falló; no se cambió nada")
            if (!temp.renameTo(file)) throw IOException("No se pudo reemplazar el archivo")
        } finally {
            temp.delete()
        }
    }

    private fun notifySystem(file: File) = MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)

    companion object {
        /** Unas diez veces una canción larga con tiempos; más texto congela la pantalla. */
        const val MAX_LYRICS = 30_000L

        /** Un título de varios MB no cabe en una fila de la base de datos y cerraría la app en cada arranque. */
        const val MAX_FIELD = 300
        private fun String.asField() = take(MAX_FIELD).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        fun sidecar(file: File) = File(file.parentFile, "${file.nameWithoutExtension}.lrc")
        private fun isLyricsKey(key: String) = key.uppercase().let { it.startsWith("LYRICS") || it.startsWith("UNSYNCEDLYRICS") }
    }
}
