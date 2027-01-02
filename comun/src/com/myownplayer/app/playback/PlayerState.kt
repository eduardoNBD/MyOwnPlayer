package com.myownplayer.app.playback

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerState(
    val trackId: Long? = null, val playing: Boolean = false, val durationMs: Long = 0,
    val shuffle: Boolean = false, val repeat: RepeatMode = RepeatMode.OFF,
    val queue: List<Long> = emptyList(), val index: Int = 0,
)

/** Niveles en milibelios (100 = 1 dB). */
data class EqInfo(val bandsHz: List<Int>, val minLevel: Int, val maxLevel: Int, val presets: List<Pair<String, List<Int>>>, val hasBass: Boolean)
