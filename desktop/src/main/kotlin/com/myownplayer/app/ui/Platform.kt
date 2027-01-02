package com.myownplayer.app.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

const val DESKTOP = true

/** Aquí las imágenes se abren enteras: una de pocos KB puede declarar medidas que ocupen gigas. */
fun coverFits(image: ByteArray): Boolean = runCatching {
    Data.makeFromBytes(image).use { d -> Codec.makeFromData(d).use { it.width.toLong() * it.height <= 40_000_000 } }
}.getOrDefault(false)

@Composable fun systemScheme(dark: Boolean): ColorScheme? = null
@Composable fun SystemBars(dark: Boolean) = Unit
@Composable fun OnBack(enabled: Boolean, action: () -> Unit) = Unit
@Composable fun KeepScreenOn() = Unit
@Composable fun rememberRotating(): () -> Boolean = { false }

/** En la PC se sigue esperando aunque la ventana esté minimizada o detrás de otra. */
@Composable
fun WhileVisible(start: () -> Unit, stop: () -> Unit) = DisposableEffect(Unit) { start(); onDispose { stop() } }

/** La ventana cambia de tamaño: se elige lo grandes que son las portadas y caben las que quepan. */
fun gridCells(columns: Int): GridCells = GridCells.Adaptive(when (columns) { 2 -> 220.dp; 3 -> 170.dp; else -> 130.dp })

@Composable
private fun scrollbarStyle() = MaterialTheme.colorScheme.onSurface.let { LocalScrollbarStyle.current.copy(thickness = 10.dp, unhoverColor = it.copy(alpha = .2f), hoverColor = it.copy(alpha = .5f)) }

@Composable
fun ListScrollbar(state: LazyListState, modifier: Modifier) = VerticalScrollbar(rememberScrollbarAdapter(state), modifier.fillMaxHeight(), style = scrollbarStyle())

@Composable
fun GridScrollbar(state: LazyGridState, modifier: Modifier) = VerticalScrollbar(rememberScrollbarAdapter(state), modifier.fillMaxHeight(), style = scrollbarStyle())

@Composable fun YouTubeTab() = Unit
/** El reproductor va siempre abajo, fuera de cada pantalla. */
@Composable fun MiniPlayer() = Unit

class PickedImage(private val file: File) {
    private val head by lazy { file.inputStream().use { it.readNBytes(12) } }
    val mime: String get() = when {
        head.size > 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> "image/jpeg"
        head.size > 3 && head[1] == 'P'.code.toByte() && head[2] == 'N'.code.toByte() -> "image/png"
        else -> "image/otro"
    }
    fun readBytes(): ByteArray = file.readBytes()

    fun saveJpeg(target: File, maxSize: Int) {
        check(file.length() < 100_000_000)
        val codec = Codec.makeFromData(Data.makeFromBytes(file.readBytes()))
        check(codec.width.toLong() * codec.height < 200_000_000)
        val bitmap = Bitmap().apply { allocPixels(codec.imageInfo); codec.readPixels(this) }
        // Las fotos del móvil suelen estar giradas y lo indican aparte.
        val origin = codec.encodedOrigin
        val turned = origin.swapsWidthHeight()
        val w = if (turned) codec.height else codec.width
        val h = if (turned) codec.width else codec.height
        val scale = minOf(1f, maxSize.toFloat() / maxOf(w, h))
        val out = Surface.makeRasterN32Premul((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
        out.canvas.run {
            clear(0xFFFFFFFF.toInt())
            scale(scale, scale)
            concat(origin.toMatrix(w, h))
            drawImageRect(Image.makeFromBitmap(bitmap), Rect.makeWH(codec.width.toFloat(), codec.height.toFloat()), Rect.makeWH(codec.width.toFloat(), codec.height.toFloat()), SamplingMode.MITCHELL, null, true)
        }
        target.writeBytes(out.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 90)!!.bytes)
    }
}

@Composable
fun rememberImagePicker(onPicked: (PickedImage) -> Unit): () -> Unit = {
    val dialog = FileDialog(Frame.getFrames().firstOrNull { it.isActive } ?: Frame.getFrames().firstOrNull(), "Elegir imagen", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") }
    dialog.isVisible = true
    dialog.files.firstOrNull()?.let { onPicked(PickedImage(it)) }
}
