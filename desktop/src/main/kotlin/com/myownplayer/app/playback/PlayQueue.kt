package com.myownplayer.app.playback

import kotlin.random.Random

/** Cola de reproducción: qué suena y qué viene después. No sabe nada de audio. */
class PlayQueue(private val random: Random = Random.Default) {
    var items = emptyList<Long>()
        private set
    var index = 0
        private set
    var repeat = RepeatMode.OFF
    var shuffle = false
        set(on) { field = on; reorder() }
    /** Posiciones de [items] en el orden en que suenan. */
    private var order = emptyList<Int>()

    val current get() = items.getOrNull(index)

    private fun reorder() {
        order = if (!shuffle) items.indices.toList() else if (items.isEmpty()) emptyList() else listOf(index) + (items.indices - index).shuffled(random)
    }

    fun set(ids: List<Long>, start: Int, shuffled: Boolean) {
        items = ids
        index = start.coerceIn(0, maxOf(0, ids.lastIndex))
        shuffle = shuffled
    }

    /** Posición siguiente, o nulo si se acabó. [auto]: la canción terminó sola, así que cuenta «repetir una». */
    fun following(auto: Boolean): Int? {
        if (items.isEmpty()) return null
        if (auto && repeat == RepeatMode.ONE) return index
        val at = order.indexOf(index)
        return order.getOrNull(at + 1) ?: if (repeat == RepeatMode.OFF) null else order.first()
    }

    fun preceding(): Int? {
        val at = order.indexOf(index)
        return order.getOrNull(at - 1) ?: if (repeat == RepeatMode.ALL) order.lastOrNull() else null
    }

    fun moveTo(position: Int) { if (position in items.indices) index = position }

    fun add(ids: List<Long>, next: Boolean) {
        if (items.isEmpty()) { set(ids, 0, shuffle); return }
        val at = if (next) index + 1 else items.size
        items = items.take(at) + ids + items.drop(at)
        val fresh = at until at + ids.size
        val moved = order.map { if (it >= at) it + ids.size else it }
        val cut = if (next) moved.indexOf(index) + 1 else moved.size
        order = moved.take(cut) + fresh + moved.drop(cut)
    }

    /** Devuelve cierto si se quitó la que estaba sonando. */
    fun remove(position: Int): Boolean {
        if (position !in items.indices) return false
        val wasCurrent = position == index
        val after = if (wasCurrent) following(false)?.takeIf { it != position } else index
        items = items.filterIndexed { i, _ -> i != position }
        order = order.filter { it != position }.map { if (it > position) it - 1 else it }
        index = when { items.isEmpty() -> 0; after == null -> minOf(position, items.lastIndex); after > position -> after - 1; else -> after }
        return wasCurrent
    }
}
