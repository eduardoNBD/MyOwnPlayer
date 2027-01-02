package com.myownplayer.app

import android.app.Application
import android.content.Context
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.dataStoreFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.myownplayer.app.data.LibraryDb
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Track
import com.myownplayer.app.data.settingsStore
import com.myownplayer.app.metadata.TagEditor
import com.myownplayer.app.playback.AudioEffects
import com.myownplayer.app.playback.PlayerConnection
import com.myownplayer.app.playback.SleepTimer
import com.myownplayer.app.scan.AllFilesSource
import com.myownplayer.app.scan.LibraryScanner
import com.myownplayer.app.scan.ScanFilter
import com.myownplayer.app.share.AndroidAudioCheck
import com.myownplayer.app.share.KnownFiles
import com.myownplayer.app.share.NsdDiscovery
import com.myownplayer.app.share.Outgoing
import com.myownplayer.app.share.ShareManager
import com.myownplayer.app.share.TransferService
import com.myownplayer.app.ui.CoverFetcher
import com.myownplayer.app.ui.CoverKeyer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    val graph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        // Restos de una transferencia que se cortó al cerrarse la app.
        File(cacheDir, "cuarentena").deleteRecursively()
    }

    override fun newImageLoader(context: Context) = ImageLoader.Builder(context)
        .components { add(CoverKeyer()); add(CoverFetcher.Factory(graph.tags)) }
        .build()
}

/** Conserva listas y favoritos; la fecha se rellena en el siguiente escaneo. */
private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Track ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
}

/** Dependencias compartidas por la interfaz y el servicio de reproducción. */
class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = settingsStore(context.dataStoreFile("settings.json"), CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val dao = Room.databaseBuilder(context, LibraryDb::class.java, "library.db")
        .addMigrations(MIGRATION_1_2)
        .addCallback(object : RoomDatabase.Callback() {
            // Repara bibliotecas creadas por la versión 1.0.0, que no limitaba estos textos.
            override fun onOpen(db: SupportSQLiteDatabase) {
                for (c in listOf("title", "artist", "album", "genre", "year"))
                    db.execSQL("UPDATE Track SET $c = substr($c, 1, ${TagEditor.MAX_FIELD}) WHERE length($c) > ${TagEditor.MAX_FIELD}")
            }
        })
        .build().dao()
    val tags = TagEditor(context)
    /** Imágenes elegidas por el usuario. */
    val filesDir: File = context.filesDir
    val source = AllFilesSource(context)
    val scanner = LibraryScanner(source, dao, tags)
    val effects = AudioEffects()
    val sleepTimer = SleepTimer(scope)
    val player = PlayerConnection(context, scope, settings)
    val share = ShareManager(
        scope, NsdDiscovery(context, scope), context.cacheDir,
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyOwnPlayer"), AndroidAudioCheck::inspect, ::onReceived,
        KnownFiles(File(context.filesDir, "recibidas.txt")) { runBlocking { dao.allTracks() }.map { it.file } },
    ) { TransferService.start(context) }
    /** Canciones elegidas para enviar; vive aquí para no perderse al girar el teléfono. */
    var toShare by mutableStateOf<List<Track>>(emptyList())

    fun update(change: (Settings) -> Settings) { scope.launch { settings.updateData { change(it) } } }
    fun rescan() { scope.launch { scanner.scan(settings.data.first()) } }

    private suspend fun onReceived(file: File, lyrics: String?): String {
        if (!lyrics.isNullOrBlank() && tags.lyrics(file) == null) runCatching { tags.saveLyrics(file, lyrics) }
        val filter = ScanFilter(settings.data.first())
        val root = Environment.getExternalStorageDirectory().path
        val visible = scanner.refresh(file) { filter.acceptsPath(it.path, root) && filter.acceptsDuration(it.durationMs) }
        return if (visible) "Añadida a tu biblioteca" else "Guardada, pero tus filtros la ocultan"
    }

    /** Las letras que viven en un .lrc aparte viajan junto a la canción. */
    suspend fun outgoing(tracks: List<Track>): List<Outgoing> = withContext(Dispatchers.IO) {
        tracks.filter { it.file.isFile }.map { t ->
            val side = TagEditor.sidecar(t.file)?.takeIf { it.isFile && it.length() < TagEditor.MAX_LYRICS }
            Outgoing(t.file, side?.let { { runCatching { it.readText() }.getOrNull() } })
        }
    }
}
