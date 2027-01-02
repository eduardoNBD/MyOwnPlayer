package com.myownplayer.app.share

import com.myownplayer.app.playback.Ffmpeg
import java.io.File

/** Segunda barrera en la PC: FFmpeg debe poder abrirlo, sin video y con audio legible. */
object FfmpegCheck {
    fun inspect(file: File, name: String): Inspection {
        val first = AudioSignature.inspect(file, name)
        if (first is Inspection.Blocked) return first
        val probe = Ffmpeg.probe(file) ?: return Inspection.Blocked("No se pudo abrir como audio")
        return when {
            probe.video -> Inspection.Blocked("Contiene video, no es una canción")
            !probe.playable -> Inspection.Blocked("El audio está dañado")
            else -> first
        }
    }
}
