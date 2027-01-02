package com.myownplayer.app.share

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer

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
