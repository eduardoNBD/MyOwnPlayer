package com.myownplayer.app.scan

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
import java.io.File

/**
 * Punto único de acceso al almacenamiento. Una variante para Google Play solo tendría
 * que ofrecer otra implementación (MediaStore más carpetas elegidas).
 */
interface MusicSource {
    fun hasAccess(): Boolean
    fun accessIntent(): Intent
    fun files(filter: ScanFilter): Sequence<File>
    /** Fecha en que el sistema vio cada archivo por primera vez, en milisegundos. */
    fun createdDates(): Map<String, Long>
}

class AllFilesSource(private val context: Context) : MusicSource {
    override fun hasAccess() = Environment.isExternalStorageManager()

    override fun accessIntent() =
        Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))

    // Linux no expone la fecha de creación; el índice de Android guarda cuándo apareció cada archivo.
    override fun createdDates(): Map<String, Long> = runCatching {
        val found = HashMap<String, Long>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_ADDED),
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO}", null, null,
        )?.use { while (it.moveToNext()) it.getString(0)?.let { path -> found[path] = it.getLong(1) * 1000 } }
        found
    }.getOrDefault(emptyMap())

    /** Memoria interna, tarjetas SD y USB montados. */
    private fun roots(): List<File> = context.getSystemService(StorageManager::class.java)
        .storageVolumes.filter { it.state == Environment.MEDIA_MOUNTED }.mapNotNull { it.directory }

    override fun files(filter: ScanFilter): Sequence<File> = roots().asSequence().flatMap { root ->
        val blocked = setOf(File(root, "Android/data"), File(root, "Android/obb"))
        root.walkTopDown()
            .onEnter { it == root || (it !in blocked && filter.acceptsFolder(it.path)) }
            .filter { it.isFile && filter.acceptsFile(it.name) }
    }
}
