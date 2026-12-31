package com.myownplayer.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import java.io.File

@Entity(indices = [Index("path", unique = true)])
data class Track(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val path: String,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String = "",
    val year: String = "",
    val trackNumber: Int = 0,
    val durationMs: Long,
    val size: Long,
    val modified: Long,
    /** Cuándo llegó al teléfono, en milisegundos; 0 si aún no se conoce. */
    @ColumnInfo(defaultValue = "0") val created: Long = 0,
    val format: AudioFormat,
    /** Falso si los filtros la excluyen o el archivo no está; así no se pierden listas ni favoritos. */
    val visible: Boolean = true,
    val favorite: Boolean = false,
) {
    val file get() = File(path)
    val folder: String get() = path.substringBeforeLast('/')
    val shownArtist get() = artist.ifBlank { "Artista desconocido" }
    val shownAlbum get() = album.ifBlank { "Álbum desconocido" }
}

@Entity
data class Playlist(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

@Entity(
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Track::class, ["id"], ["trackId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("playlistId"), Index("trackId")],
)
data class PlaylistItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val trackId: Long,
    val position: Int,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM Track WHERE visible = 1 ORDER BY title COLLATE LOCALIZED")
    fun tracks(): Flow<List<Track>>

    @Query("SELECT * FROM Track") suspend fun allTracks(): List<Track>
    @Query("SELECT * FROM Track WHERE id = :id") suspend fun track(id: Long): Track?
    @Query("SELECT * FROM Track WHERE path = :path") suspend fun trackByPath(path: String): Track?
    @Upsert suspend fun upsert(tracks: List<Track>)
    @Query("UPDATE Track SET visible = :visible WHERE id IN (:ids)") suspend fun setVisible(ids: List<Long>, visible: Boolean)
    @Query("UPDATE Track SET favorite = NOT favorite WHERE id = :id") suspend fun toggleFavorite(id: Long)

    @Query("SELECT * FROM Playlist ORDER BY name COLLATE LOCALIZED") fun playlists(): Flow<List<Playlist>>
    @Query("SELECT * FROM PlaylistItem ORDER BY position") fun playlistItems(): Flow<List<PlaylistItem>>
    @Insert suspend fun insert(playlist: Playlist): Long
    @Insert suspend fun insertItems(items: List<PlaylistItem>)
    @Query("UPDATE Playlist SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)
    @Query("DELETE FROM Playlist WHERE id = :id") suspend fun deletePlaylist(id: Long)
    @Query("DELETE FROM PlaylistItem WHERE id = :id") suspend fun deleteItem(id: Long)
    @Query("UPDATE PlaylistItem SET position = :position WHERE id = :id") suspend fun setPosition(id: Long, position: Int)
    @Query("SELECT COALESCE(MAX(position), -1) FROM PlaylistItem WHERE playlistId = :id") suspend fun lastPosition(id: Long): Int

    @Transaction
    suspend fun addToPlaylist(playlistId: Long, trackIds: List<Long>) {
        val start = lastPosition(playlistId) + 1
        insertItems(trackIds.mapIndexed { i, t -> PlaylistItem(playlistId = playlistId, trackId = t, position = start + i) })
    }

    @Transaction
    suspend fun swap(a: PlaylistItem, b: PlaylistItem) {
        setPosition(a.id, b.position)
        setPosition(b.id, a.position)
    }
}

@Database(entities = [Track::class, Playlist::class, PlaylistItem::class], version = 2)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        /** Conserva listas y favoritos; la fecha se rellena en el siguiente escaneo. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Track ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
        }
    }
}
