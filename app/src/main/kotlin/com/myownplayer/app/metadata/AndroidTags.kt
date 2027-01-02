package com.myownplayer.app.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import java.io.File

fun TagEditor(context: Context) = TagEditor(
    notifySystem = { MediaScannerConnection.scanFile(context, arrayOf(it.path), null, null) },
    systemDuration = ::retrieverDuration,
)

private fun retrieverDuration(file: File): Long = runCatching {
    MediaMetadataRetriever().use {
        it.setDataSource(file.path)
        it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
    }
}.getOrNull() ?: 0
