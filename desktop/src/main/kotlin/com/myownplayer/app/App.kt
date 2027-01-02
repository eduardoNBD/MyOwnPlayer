package com.myownplayer.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.myownplayer.app.data.LibraryDb
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Track
import com.myownplayer.app.data.settingsStore
import com.myownplayer.app.metadata.TagEditor
import com.myownplayer.app.playback.AudioEffects
import com.myownplayer.app.playback.AudioOut
import com.myownplayer.app.playback.PlayerConnection
import com.myownplayer.app.playback.SleepTimer
import com.myownplayer.app.playback.SpeakerOut
import com.myownplayer.app.scan.HomeSource
import com.myownplayer.app.scan.LibraryScanner
import com.myownplayer.app.scan.ScanFilter
import com.myownplayer.app.share.Discovery
import com.myownplayer.app.share.FfmpegCheck
import com.myownplayer.app.share.KnownFiles
import com.myownplayer.app.share.MdnsDiscovery
import com.myownplayer.app.share.Outgoing
import com.myownplayer.app.share.ShareManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/** Un apagón puede dañar la biblioteca y la app no volvería a abrir. Se aparta, sin borrarla, y se empieza otra. */
private fun setAsideIfDamaged(db: File): Boolean {
    if (!db.isFile || db.length() == 0L) return false
    val healthy = runCatching {
        BundledSQLiteDriver().open(db.path).use { c -> c.prepare("PRAGMA quick_check(1)").use { it.step() && it.getText(0) == "ok" } }
    }.getOrDefault(false)
    if (healthy) return false
    for (end in listOf("-wal", "-shm", "")) File(db.path + end).let { if (it.exists()) it.renameTo(File(db.parentFile, "biblioteca-dañada.db$end")) }
    return true
}

/** Dependencias de la app. Las carpetas se pueden cambiar para probarla sin tocar las reales. */
class AppGraph(
    data: File = Dirs.data, private val home: File = Dirs.home, music: File = Dirs.music,
    openOut: () -> AudioOut = ::SpeakerOut, discovery: Discovery = MdnsDiscovery(),
    main: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val cache = File(data, "temporal")
    init {
        privateFolder(data)
        // Restos de una transferencia que se cortó al cerrarse la app.
        File(cache, "cuarentena").deleteRecursively()
    }

    val scope = CoroutineScope(SupervisorJob() + main)
    /** Imágenes elegidas por el usuario. */
    val filesDir = data
    private val files = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settings = settingsStore(File(data, "settings.json"), files)
    private val repaired = setAsideIfDamaged(File(data, "library.db"))
    private val db = Room.databaseBuilder<LibraryDb>(File(data, "library.db").path)
        .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    val dao = db.dao()
    val tags = TagEditor()
    val source = HomeSource(home)
    val scanner = LibraryScanner(source, dao, tags)
    val effects = AudioEffects()
    val sleepTimer = SleepTimer(scope)
    val player = PlayerConnection(scope, settings, effects, sleepTimer, openOut) { dao.track(it) }
    val share = ShareManager(
        scope, discovery, cache, File(music, "MyOwnPlayer"), FfmpegCheck::inspect, ::onReceived,
        KnownFiles(File(data, "recibidas.txt")) { runBlocking { dao.allTracks() }.map { it.file } },
    )
    var toShare by mutableStateOf<List<Track>>(emptyList())

    init {
        scope.launch { settings.data.collect(effects::apply) }
        if (repaired) player.error.value = "La biblioteca estaba dañada y se creó de nuevo. Tus canciones siguen en su sitio, pero se perdieron favoritos y listas."
    }

    fun update(change: (Settings) -> Settings) { scope.launch { settings.updateData { change(it) } } }

    private var lastScan = 0L
    fun rescan() { lastScan = elapsedMs(); scope.launch { scanner.scan(settings.data.first()) } }
    /** Al volver a la ventana aparece sola la música que se haya descargado o copiado mientras tanto. */
    fun rescanIfStale() { if (elapsedMs() - lastScan > 15_000 && !scanner.state.value.running) rescan() }

    private suspend fun onReceived(file: File, lyrics: String?): String {
        if (!lyrics.isNullOrBlank() && tags.lyrics(file) == null) runCatching { tags.saveLyrics(file, lyrics) }
        val filter = ScanFilter(settings.data.first())
        val visible = scanner.refresh(File(file.unixPath)) { filter.acceptsPath(it.path, home.unixPath) && filter.acceptsDuration(it.durationMs) }
        return if (visible) "Añadida a tu biblioteca" else "Guardada, pero tus filtros la ocultan"
    }

    /** Las letras que viven en un .lrc aparte viajan junto a la canción. */
    suspend fun outgoing(tracks: List<Track>): List<Outgoing> = withContext(Dispatchers.IO) {
        tracks.filter { it.file.isFile }.map { t ->
            val side = TagEditor.sidecar(t.file)?.takeIf { it.isFile && it.length() < TagEditor.MAX_LYRICS }
            Outgoing(t.file, side?.let { { runCatching { it.readText() }.getOrNull() } })
        }
    }

    /** Guarda dónde se quedó la música y suelta todo antes de salir. */
    fun close() {
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(2000) { player.saveNow() } } }
        player.close()
        share.stop()
        // Lo que aún se esté guardando (un cambio de ajustes recién hecho) tiene un momento para terminar.
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(2000) { settings.updateData { it } } } }
        scope.cancel()
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(2000) { files.coroutineContext.job.cancelAndJoin() } } }
        runCatching { db.close() }
    }
}
