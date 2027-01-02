package com.myownplayer.app.playback

import com.myownplayer.app.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow

class AudioEffects {
    val equalizer = Equalizer(Ffmpeg.RATE)
    val info = MutableStateFlow<EqInfo?>(EqInfo(Equalizer.BANDS, -1200, 1200, listOf(
        "Rock" to listOf(450, 350, 150, 0, -100, 0, 150, 300, 400, 400),
        "Pop" to listOf(-100, 0, 150, 300, 350, 250, 100, 0, -50, -100),
        "Jazz" to listOf(300, 200, 100, 150, -100, -100, 0, 100, 200, 300),
        "Clásica" to listOf(300, 250, 200, 150, 0, 0, 0, 150, 250, 300),
        "Electrónica" to listOf(500, 450, 200, 0, -200, 100, 50, 200, 400, 450),
        "Metal" to listOf(400, 300, 0, -150, 0, 200, 350, 400, 350, 300),
        "Voz" to listOf(-300, -200, -50, 150, 350, 400, 350, 200, 0, -100),
        "Graves" to listOf(600, 500, 350, 150, 0, 0, 0, 0, 0, 0),
        "Agudos" to listOf(0, 0, 0, 0, 0, 50, 200, 350, 500, 550),
    ), hasBass = true))

    fun apply(s: Settings) = equalizer.set(if (s.eqEnabled) s.eqBands else emptyList(), if (s.eqEnabled) s.bass else 0, s.volume)
}
