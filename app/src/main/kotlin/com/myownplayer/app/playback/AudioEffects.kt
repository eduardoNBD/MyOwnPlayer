package com.myownplayer.app.playback

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import com.myownplayer.app.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow

data class EqInfo(val bandsHz: List<Int>, val minLevel: Int, val maxLevel: Int, val presets: List<Pair<String, List<Int>>>, val hasBass: Boolean)

/** Ecualizador del sistema aplicado solo al audio de esta app. */
class AudioEffects {
    /** Nulo mientras no hay reproductor o si el teléfono no ofrece ecualizador. */
    val info = MutableStateFlow<EqInfo?>(null)
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null

    fun attach(session: Int) {
        release()
        eq = runCatching { Equalizer(0, session) }.getOrNull()
        bass = runCatching { BassBoost(0, session) }.getOrNull()?.takeIf { it.strengthSupported }
        info.value = eq?.let { e ->
            runCatching {
                val bands = (0 until e.numberOfBands)
                val presets = (0 until e.numberOfPresets).map { p ->
                    e.usePreset(p.toShort())
                    e.getPresetName(p.toShort()).trimEnd('\u0000') to bands.map { e.getBandLevel(it.toShort()).toInt() }
                }
                EqInfo(bands.map { e.getCenterFreq(it.toShort()) / 1000 }, e.bandLevelRange[0].toInt(), e.bandLevelRange[1].toInt(), presets, bass != null)
            }.getOrNull()
        }
    }

    fun apply(s: Settings) {
        runCatching {
            eq?.let { e ->
                for (b in 0 until e.numberOfBands) e.setBandLevel(b.toShort(), (s.eqBands.getOrNull(b) ?: 0).toShort())
                e.enabled = s.eqEnabled
            }
        }
        runCatching {
            bass?.let { it.setStrength(s.bass.coerceIn(0, 1000).toShort()); it.enabled = s.eqEnabled && s.bass > 0 }
        }
    }

    fun release() {
        eq?.release(); bass?.release()
        eq = null; bass = null; info.value = null
    }
}
