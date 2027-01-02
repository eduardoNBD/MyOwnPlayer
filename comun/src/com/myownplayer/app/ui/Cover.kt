package com.myownplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.myownplayer.app.data.Track
import com.myownplayer.app.metadata.TagEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import java.io.File

data class CoverRequest(val path: String, val modified: Long)

class CoverKeyer : Keyer<CoverRequest> {
    override fun key(data: CoverRequest, options: Options) = "cover:${data.path}:${data.modified}"
}

class CoverFetcher(private val data: CoverRequest, private val options: Options, private val tags: TagEditor) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bytes = tags.cover(File(data.path))?.takeIf(::coverFits) ?: return null
        return SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), null, DataSource.DISK)
    }

    class Factory(private val tags: TagEditor) : Fetcher.Factory<CoverRequest> {
        override fun create(data: CoverRequest, options: Options, imageLoader: ImageLoader) = CoverFetcher(data, options, tags)
    }
}

/** Imágenes que elige el usuario para adornar la app. */
enum class Picture(private val prefix: String, val maxSize: Int) {
    COVER("portada-", 1024), BACKGROUND("fondo-", 2400);

    fun file(dir: File, version: Long) = File(dir, "$prefix$version.jpg")
    fun files(dir: File) = dir.listFiles { f -> f.name.startsWith(prefix) }.orEmpty()
}

/** Copia reducida dentro de la app: sigue funcionando aunque se borre la foto original. Devuelve su versión, o nulo si no se pudo. */
suspend fun savePicture(dir: File, kind: Picture, image: PickedImage): Long? = withContext(Dispatchers.IO) {
    runCatching {
        // Un nombre nuevo cada vez evita que quede en pantalla la imagen anterior.
        val version = System.currentTimeMillis()
        val file = kind.file(dir, version)
        image.saveJpeg(file, kind.maxSize)
        kind.files(dir).forEach { if (it != file) it.delete() }
        version
    }.getOrNull()
}

/**
 * Imagen de fondo con el color encima. Se pinta una sola vez, detrás de todo: si cada pantalla
 * pintara su propio color, las capas se sumarían y taparían la imagen.
 */
@Composable
fun Backdrop(image: File, color: Color, modifier: Modifier = Modifier) {
    AsyncImage(image, null, modifier.drawWithContent { drawContent(); drawRect(color, alpha = BACKDROP_OPACITY) }, contentScale = ContentScale.Crop)
}

@Composable
fun Cover(track: Track?, modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    Box(modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.45f), MaterialTheme.colorScheme.onSurfaceVariant)
        // Debajo de la portada real: solo se ve en las canciones que no tienen una.
        val version = LocalUi.current.settings.defaultCover
        if (version != 0L) AsyncImage(Picture.COVER.file(LocalUi.current.graph.filesDir, version), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (track != null) AsyncImage(CoverRequest(track.path, track.modified), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
