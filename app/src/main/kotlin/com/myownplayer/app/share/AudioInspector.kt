package com.myownplayer.app.share

import android.media.MediaExtractor
import android.media.MediaFormat
import com.myownplayer.app.data.AudioFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

sealed interface Inspection {
    data class Safe(val format: AudioFormat) : Inspection
    data class Blocked(val reason: String) : Inspection
}

/** Primera barrera: identifica el tipo por su contenido, sin confiar en el nombre. */
object AudioSignature {
    fun inspect(file: File, name: String): Inspection {
        AudioFormat.ofName(name) ?: return Inspection.Blocked("La extensión no es de un formato de música admitido")
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < 64) return Inspection.Blocked("El archivo está vacío o incompleto")
            val real = detect(f) ?: return Inspection.Blocked("El contenido no es música, aunque el nombre termine en .${name.substringAfterLast('.')}")
            // Da igual que la extensión sea de otro formato: es música, y se guarda con la que le toca.
            if (hasZipTail(f)) return Inspection.Blocked("Lleva oculto un archivo comprimido o una aplicación")
            return Inspection.Safe(real)
        }
    }

    private fun RandomAccessFile.bytesAt(offset: Long, count: Int): ByteArray {
        if (offset < 0 || offset >= length()) return ByteArray(0)
        seek(offset)
        val out = ByteArray(minOf(count.toLong(), length() - offset).toInt())
        readFully(out)
        return out
    }

    private fun ByteArray.has(text: String, at: Int = 0) =
        size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }

    fun detect(f: RandomAccessFile): AudioFormat? {
        val head = f.bytesAt(0, 256)
        if (head.has("fLaC")) return AudioFormat.FLAC
        if (head.has("RIFF") && head.has("WAVE", 8)) return AudioFormat.WAV
        if (head.has("ftyp", 4)) return AudioFormat.M4A
        if (head.has("OggS") && head.size > 27) {
            val body = 27 + (head[26].toInt() and 0xFF)
            return when {
                head.has("OpusHead", body) -> AudioFormat.OPUS
                head.has("\u0001vorbis", body) || head.has("\u007FFLAC", body) -> AudioFormat.OGG
                else -> null
            }
        }
        var start = 0L
        var tags = 0
        // Muchos programas añaden una etiqueta ID3 nueva delante de la anterior en vez de sustituirla.
        while (tags < 8) {
            val tag = f.bytesAt(start, 10)
            if (tag.size < 10 || !tag.has("ID3")) break
            start += 10L + (6..9).fold(0L) { acc, i -> (acc shl 7) or (tag[i].toLong() and 0x7F) }
            if (tag[5].toInt() and 0x10 != 0) start += 10
            tags++
        }
        if (tags > 0 && f.bytesAt(start, 4).has("fLaC")) return AudioFormat.FLAC
        // Algunos editores dejan relleno de ceros después de la etiqueta.
        val window = f.bytesAt(start, 8192)
        val first = window.indexOfFirst { it != 0.toByte() }
        if (first < 0) return null
        frames(f, start + first)?.let { return it }
        // Tras una etiqueta puede quedar algún resto de otro editor. Se salta solo si después
        // hay una secuencia larga de tramas, que no puede darse por casualidad.
        if (tags == 0) return null
        for (i in first + 1 until window.size) {
            if (window[i] == 0xFF.toByte()) frames(f, start + i, 12)?.let { return it }
        }
        return null
    }

    /** Exige varias tramas MPEG consecutivas: unos bytes sueltos parecidos no bastan. */
    private fun frames(f: RandomAccessFile, start: Long, count: Int = 3): AudioFormat? {
        var at = start
        var format: AudioFormat? = null
        repeat(count) {
            val h = f.bytesAt(at, 7).map { b -> b.toInt() and 0xFF }
            if (h.size < 7 || h[0] != 0xFF || h[1] and 0xE0 != 0xE0) return null
            val found: AudioFormat
            val length: Int
            if (h[1] and 0xF6 == 0xF0) {
                found = AudioFormat.AAC
                length = ((h[3] and 3) shl 11) or (h[4] shl 3) or (h[5] shr 5)
            } else {
                found = AudioFormat.MP3
                length = mp3Frame(h) ?: return null
            }
            if (length < 7 || (format != null && format != found)) return null
            format = found
            at += length
        }
        return format
    }

    private fun mp3Frame(h: List<Int>): Int? {
        val version = h[1] shr 3 and 3 // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        val layer = h[1] shr 1 and 3   // solo capa III
        val bitrate = h[2] shr 4
        val rate = h[2] shr 2 and 3
        if (version == 1 || layer != 1 || bitrate == 0 || bitrate == 15 || rate == 3) return null
        val kbps = if (version == 3) intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)[bitrate]
        else intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)[bitrate]
        val hz = intArrayOf(44100, 48000, 32000)[rate] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        return (if (version == 3) 144 else 72) * kbps * 1000 / hz + (h[2] shr 1 and 1)
    }

    /** ZIP y APK se leen desde el final, así que podrían ir pegados detrás de una canción real. */
    private fun hasZipTail(f: RandomAccessFile): Boolean {
        val count = minOf(f.length(), 65_557L).toInt()
        val tail = f.bytesAt(f.length() - count, count)
        for (i in 0..tail.size - 22) {
            if (tail[i] == 'P'.code.toByte() && tail[i + 1] == 'K'.code.toByte() && tail[i + 2] == 5.toByte() && tail[i + 3] == 6.toByte()) {
                val comment = (tail[i + 20].toInt() and 0xFF) or ((tail[i + 21].toInt() and 0xFF) shl 8)
                if (i + 22 + comment == tail.size) return true
            }
        }
        return false
    }
}

/** Segunda barrera: Android debe poder abrirlo, sin video y con audio legible. */
object AndroidAudioCheck {
    fun inspect(file: File, name: String): Inspection {
        val first = AudioSignature.inspect(file, name)
        if (first is Inspection.Blocked) return first
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val mimes = formats.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
            val audio = mimes.indexOfFirst { it.startsWith("audio/") }
            when {
                mimes.any { it.startsWith("video/") } -> Inspection.Blocked("Contiene video, no es una canción")
                audio < 0 -> Inspection.Blocked("No contiene ninguna pista de audio")
                else -> {
                    extractor.selectTrack(audio)
                    val max = formats[audio].let { if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0 }
                    val buffer = ByteBuffer.allocate(max.coerceIn(1 shl 16, 1 shl 22))
                    if (extractor.readSampleData(buffer, 0) > 0) first else Inspection.Blocked("El audio está dañado")
                }
            }
        } catch (e: Exception) {
            Inspection.Blocked("Android no puede abrirlo como audio")
        } finally {
            extractor.release()
        }
    }
}
