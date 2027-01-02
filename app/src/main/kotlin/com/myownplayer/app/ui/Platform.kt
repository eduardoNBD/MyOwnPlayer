package com.myownplayer.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import java.io.File

const val DESKTOP = false

/** Android ya reduce las imágenes al abrirlas: su tamaño original no importa. */
@Suppress("UNUSED_PARAMETER") fun coverFits(image: ByteArray) = true

@Composable
fun systemScheme(dark: Boolean): ColorScheme? = LocalContext.current.let { if (dark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }

@Composable
fun SystemBars(dark: Boolean) {
    val view = LocalView.current
    LaunchedEffect(dark) {
        (view.context as? android.app.Activity)?.window?.let {
            WindowCompat.getInsetsController(it, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
}

@Composable
fun OnBack(enabled: Boolean, action: () -> Unit) = BackHandler(enabled, action)

@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
}

/** Indica si la pantalla se está yendo solo por un giro del teléfono. */
@Composable
fun rememberRotating(): () -> Boolean {
    val activity = LocalActivity.current
    return remember(activity) { { activity?.isChangingConfigurations == true } }
}

@Composable
fun WhileVisible(start: () -> Unit, stop: () -> Unit) = LifecycleStartEffect(Unit) { start(); onStopOrDispose { stop() } }

fun gridCells(columns: Int): GridCells = GridCells.Fixed(columns)

@Composable fun ListScrollbar(state: LazyListState, modifier: Modifier) = Unit
@Composable fun GridScrollbar(state: LazyGridState, modifier: Modifier) = Unit

@Composable fun YouTubeTab() = YouTubePane()

class PickedImage(private val context: Context, private val uri: Uri) {
    val mime: String get() = context.contentResolver.getType(uri) ?: "image/jpeg"
    fun readBytes(): ByteArray? = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }

    fun saveJpeg(file: File, maxSize: Int) {
        val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = minOf(1f, maxSize.toFloat() / maxOf(info.size.width, info.size.height))
            d.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
    }
}

@Composable
fun rememberImagePicker(onPicked: (PickedImage) -> Unit): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) onPicked(PickedImage(context, uri)) }
    return { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
