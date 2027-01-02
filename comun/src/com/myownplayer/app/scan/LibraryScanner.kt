package com.myownplayer.app.scan

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.data.LibraryDao
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Track
import com.myownplayer.app.metadata.TagEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class ScanState(val running: Boolean = false, val found: Int = 0)

class LibraryScanner(private val source: MusicSource, private val dao: LibraryDao, private val tags: TagEditor) {
    val state = MutableStateFlow(ScanState())
    private val mutex = Mutex()

    suspend fun scan(settings: Settings) = mutex.withLock {
        if (!source.hasAccess()) return@withLock
        state.value = ScanState(running = true)
        try {
            withContext(Dispatchers.IO) { run(settings) }
        } finally {
            state.value = state.value.copy(running = false)
        }
    }

    private suspend fun run(settings: Settings) {
        val filter = ScanFilter(settings)
        val known = dao.allTracks().associateBy { it.path }
        val dates = source.createdDates()
        val shown = HashSet<Long>()
        val batch = ArrayList<Track>()
        var found = 0
        for (file in source.files(filter)) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val old = known[file.invariantSeparatorsPath]
            // Sin duración conocida se vuelve a leer: una versión nueva puede entender lo que la anterior no.
            val same = old != null && old.durationMs > 0 && old.size == file.length() && old.modified == file.lastModified()
            val fresh = if (same) old else read(file, old)
            val track = if (fresh.created != 0L) fresh else fresh.copy(created = dates[file.invariantSeparatorsPath] ?: file.lastModified())
            val visible = filter.acceptsDuration(track.durationMs)
            if (visible) {
                shown += track.id
                state.value = ScanState(true, ++found)
            }
            if (track !== old || track.visible != visible) batch += track.copy(visible = visible)
            if (batch.size >= 100) { dao.upsert(batch.toList()); batch.clear() }
        }
        dao.upsert(batch)
        known.values.filter { it.visible && it.id !in shown }.map { it.id }.chunked(500).forEach { dao.setVisible(it, false) }
    }

    /** Relee un solo archivo tras editarlo o recibirlo. Devuelve falso si los filtros lo ocultan. */
    suspend fun refresh(file: File, visible: (Track) -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val old = dao.trackByPath(file.invariantSeparatorsPath)
        // Editar una canción no cambia cuándo llegó.
        val track = read(file, old).let { if (it.created != 0L) it else it.copy(created = System.currentTimeMillis()) }
        val show = visible(track)
        dao.upsert(listOf(track.copy(visible = show)))
        show
    }

    private fun read(file: File, old: Track?): Track {
        val info = tags.read(file)
        return Track(
            id = old?.id ?: 0,
            path = file.invariantSeparatorsPath, // Con «/» también en Windows.
            title = info.title.ifBlank { file.nameWithoutExtension },
            artist = info.artist, album = info.album, genre = info.genre, year = info.year,
            trackNumber = info.trackNumber.substringBefore('/').trim().toIntOrNull() ?: 0,
            durationMs = info.durationMs, size = file.length(), modified = file.lastModified(), created = old?.created ?: 0,
            format = AudioFormat.ofName(file.name) ?: AudioFormat.MP3,
            favorite = old?.favorite ?: false,
        )
    }
}
