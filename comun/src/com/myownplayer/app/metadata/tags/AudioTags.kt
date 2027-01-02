package com.myownplayer.app.metadata.tags

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.share.AudioSignature
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Campos con los nombres de Vorbis: TITLE, ARTIST, ALBUM, GENRE, DATE, TRACKNUMBER y LYRICS. */
class TagData(val fields: Map<String, List<String>> = emptyMap(), val durationMs: Long = 0)

/** Portada nueva; [data] nulo significa quitar la actual. */
class CoverChange(val data: ByteArray?, val mime: String = "image/jpeg")

/** Solo se toca lo que aparece en [fields]; un valor nulo borra el campo. */
internal class Change(val fields: Map<String, String?>, val cover: CoverChange?) {
    /** LYRICS sustituye también a las variantes que usan otros programas. */
    fun replaces(key: String) = key.uppercase().let { it in fields || (LYRICS in fields && isLyrics(it)) }
}

internal const val LYRICS = "LYRICS"
internal fun isLyrics(key: String) = key.uppercase().let { it.startsWith(LYRICS) || it.startsWith("UNSYNCEDLYRICS") }

internal interface Container {
    fun read(f: RandomAccessFile): TagData
    fun cover(f: RandomAccessFile): ByteArray?
    fun write(f: RandomAccessFile, out: OutputStream, change: Change)
    /** Recorre solo los bytes de audio, para comprobar que una edición no los cambia. */
    fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit)
}

/**
 * Lee y escribe metadatos sin código nativo: un archivo manipulado acaba en una excepción, nunca en un
 * fallo de memoria. Todo tamaño leído se contrasta con el archivo y ninguna estructura se recorre con recursión.
 */
object AudioTags {
    private fun formatOf(f: RandomAccessFile, file: File): AudioFormat? =
        AudioSignature.detect(f) ?: AudioFormat.MP3.takeIf { AudioFormat.ofName(file.name) == it }

    private fun container(format: AudioFormat): Container = when (format) {
        AudioFormat.MP3, AudioFormat.AAC -> Mpeg
        AudioFormat.FLAC -> Flac
        AudioFormat.OGG, AudioFormat.OPUS -> Ogg
        AudioFormat.M4A -> Mp4
        AudioFormat.WAV -> Wav
    }

    private fun <T> open(file: File, use: (Container, RandomAccessFile) -> T): T? = RandomAccessFile(file, "r").use { f ->
        formatOf(f, file)?.let { use(container(it), f) }
    }

    /** El AAC suelto no tiene un lugar estándar para los metadatos. */
    fun canWrite(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { formatOf(it, file) }
    }.getOrNull().let { it != null && it != AudioFormat.AAC }

    fun read(file: File): TagData = runCatching { open(file) { c, f -> c.read(f) } }.getOrNull() ?: TagData()

    fun cover(file: File): ByteArray? = runCatching { open(file) { c, f -> c.cover(f) } }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Escribe en [target] una copia de [source] con los cambios y comprueba que el audio es idéntico. */
    fun write(source: File, target: File, fields: Map<String, String?>, cover: CoverChange? = null) {
        if (!canWrite(source)) throw IOException("Este formato no admite metadatos")
        try {
            open(source) { c, f ->
                FileOutputStream(target).use { raw ->
                    raw.buffered(1 shl 16).run { c.write(f, this, Change(fields, cover)); flush() }
                    raw.fd.sync()
                }
            }
            if (!audioHash(source).contentEquals(audioHash(target))) throw IOException("La comprobación del audio falló; no se cambió nada")
        } catch (e: RuntimeException) {
            throw IOException("Los metadatos del archivo están dañados", e)
        }
    }

    internal fun audioHash(file: File): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        open(file) { c, f -> c.audio(f) { b, n -> hash.update(b, 0, n) } } ?: throw IOException("Formato desconocido")
        return hash.digest()
    }
}
