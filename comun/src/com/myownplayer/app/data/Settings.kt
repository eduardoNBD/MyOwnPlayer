package com.myownplayer.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.CorruptionException
import com.myownplayer.app.MISSING_TABS
import com.myownplayer.app.systemDeviceName
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

enum class AudioFormat(val label: String, val extensions: List<String>) {
    MP3("MP3", listOf("mp3")),
    FLAC("FLAC", listOf("flac")),
    M4A("M4A / ALAC", listOf("m4a", "m4b")),
    OGG("OGG Vorbis", listOf("ogg", "oga")),
    OPUS("OPUS", listOf("opus")),
    WAV("WAV", listOf("wav")),
    AAC("AAC", listOf("aac"));

    companion object {
        private val byExtension = entries.flatMap { f -> f.extensions.map { it to f } }.toMap()
        fun ofName(name: String): AudioFormat? = byExtension[name.substringAfterLast('.', "").lowercase()]
    }
}

enum class ThemeMode(val label: String) { SYSTEM("Sistema"), LIGHT("Claro"), DARK("Oscuro") }

enum class PlayerStyle(val label: String) {
    CLASSIC("Portada grande"), LYRICS("Letra al centro"), COMPACT("Compacto con cola")
}

enum class SortBy(val label: String, val ascending: String, val descending: String, val newestFirst: Boolean = false) {
    TITLE("Título", "De la A a la Z", "De la Z a la A"),
    ARTIST("Artista", "De la A a la Z", "De la Z a la A"),
    ALBUM("Álbum", "De la A a la Z", "De la Z a la A"),
    CREATED("Fecha de creación", "Más antiguas primero", "Más recientes primero", true),
    MODIFIED("Fecha de actualización", "Más antiguas primero", "Más recientes primero", true),
    DURATION("Duración", "Más cortas primero", "Más largas primero"),
}

enum class Tab(val label: String, val canGrid: Boolean) {
    SONGS("Canciones", true), ALBUMS("Álbumes", true), ARTISTS("Artistas", true), FOLDERS("Carpetas", false),
    PLAYLISTS("Listas", false), FAVORITES("Favoritos", true), YOUTUBE("YouTube", false)
}

@Serializable
data class TabConfig(val tab: Tab, val visible: Boolean = true)

/** Nombres de carpeta que casi nunca contienen música. */
val DEFAULT_EXCLUDED = listOf(
    "WhatsApp", "com.whatsapp", "com.whatsapp.w4b", "Ringtones", "Notifications", "Alarms",
    "Recordings", "Voice Recorder", "Call Recordings", "Grabaciones",
)

@Serializable
data class Settings(
    val formats: Set<AudioFormat> = AudioFormat.entries.toSet(),
    val minDurationSec: Int = 30,
    /** Nombre de carpeta en cualquier lugar, o ruta absoluta si empieza por '/'. */
    val excludedFolders: List<String> = DEFAULT_EXCLUDED,
    val includeHidden: Boolean = false,

    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val accent: Int = 0,
    /** Color principal elegido a mano (ARGB); nulo si se usa uno de la lista. */
    val customAccent: Int? = null,
    /** Color de fondo elegido a mano (ARGB); nulo para el del tema. */
    val customBackground: Int? = null,
    /** Momento en que se eligió la portada predeterminada; 0 si no hay. */
    val defaultCover: Long = 0,
    /** Momento en que se eligió la imagen de fondo; 0 si no hay. */
    val backgroundImage: Long = 0,
    val tabs: List<TabConfig> = Tab.entries.map { TabConfig(it) },
    val gridTabs: Set<Tab> = setOf(Tab.ALBUMS),
    val gridColumns: Int = 2,
    val sortBy: SortBy = SortBy.TITLE,
    val sortDescending: Boolean = false,
    val playerStyle: PlayerStyle = PlayerStyle.CLASSIC,

    val eqEnabled: Boolean = false,
    /** Ganancia por banda en milibelios. */
    val eqBands: List<Int> = emptyList(),
    val bass: Int = 0,
    val sleepMinutes: Int = 30,
    val deviceName: String = "",
    /** Volumen propio de la app en la PC; en el teléfono manda el del sistema. */
    val volume: Float = 1f,

    val lastQueue: List<Long> = emptyList(),
    val lastIndex: Int = 0,
    val lastPositionMs: Long = 0,
) {
    val shownDeviceName get() = deviceName.ifBlank { systemDeviceName() }

    /** Si una versión nueva añade pestañas, aparecen al final sin perder el orden guardado. */
    val allTabs get() = (tabs + Tab.entries.filter { t -> tabs.none { it.tab == t } }.map { TabConfig(it) }).filter { it.tab !in MISSING_TABS }
}

private object SettingsSerializer : Serializer<Settings> {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    override val defaultValue = Settings()
    override suspend fun readFrom(input: InputStream): Settings = try {
        json.decodeFromString(input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("Ajustes ilegibles", e)
    }
    override suspend fun writeTo(t: Settings, output: OutputStream) =
        output.write(json.encodeToString(Settings.serializer(), t).encodeToByteArray())
}

fun settingsStore(file: File, scope: CoroutineScope): DataStore<Settings> = DataStoreFactory.create(
    serializer = SettingsSerializer,
    corruptionHandler = ReplaceFileCorruptionHandler { Settings() },
    scope = scope,
) { file }
