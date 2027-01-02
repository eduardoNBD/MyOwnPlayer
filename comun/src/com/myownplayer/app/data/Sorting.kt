package com.myownplayer.app.data

import java.text.Collator
import java.util.Locale

/** A igualdad de criterio se ordena por título. */
fun List<Track>.sortedFor(by: SortBy, descending: Boolean, locale: Locale = Locale.getDefault()): List<Track> {
    // Sin distinguir mayúsculas ni acentos: «Álamo» va junto a «alamo».
    val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    fun byText(text: (Track) -> String): Comparator<Track> {
        val keys = associate { it.id to collator.getCollationKey(text(it)) }
        return compareBy { keys.getValue(it.id) }
    }
    val main = when (by) {
        SortBy.TITLE -> byText { it.title }
        SortBy.ARTIST -> byText { it.shownArtist }
        SortBy.ALBUM -> byText { it.shownAlbum }.thenBy { it.trackNumber }
        SortBy.CREATED -> compareBy { it.created }
        SortBy.MODIFIED -> compareBy { it.modified }
        SortBy.DURATION -> compareBy { it.durationMs }
    }
    val ordered = if (descending) main.reversed() else main
    return sortedWith(if (by == SortBy.TITLE) ordered else ordered.then(byText { it.title }))
}
