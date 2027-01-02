package com.myownplayer.app.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.savedstate.read
import com.myownplayer.app.AppGraph
import com.myownplayer.app.data.*
import com.myownplayer.app.share.transferring
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/** Datos y acciones que comparten todas las pantallas. */
@Stable
class Ui(val graph: AppGraph, val nav: NavHostController) {
    var settings by mutableStateOf(Settings())
    var tracks by mutableStateOf<List<Track>>(emptyList())
    var byId by mutableStateOf<Map<Long, Track>>(emptyMap())
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
    var items by mutableStateOf<List<PlaylistItem>>(emptyList())
    var toPlaylist by mutableStateOf<List<Track>?>(null)
    var videoId by mutableStateOf<String?>(null)
    var tab by mutableStateOf<Tab?>(null)

    fun share(tracks: List<Track>) {
        // Con una transferencia en marcha se muestra esa, sin cambiar su lista.
        if (!graph.share.state.value.transferring) graph.toShare = tracks
        nav.navigate("send")
    }
    fun detail(kind: String, key: String) = nav.navigate("detail/$kind/${java.net.URLEncoder.encode(key, "UTF-8").replace("+", "%20")}")
    fun playlistTracks(id: Long) = items.filter { it.playlistId == id }.mapNotNull { i -> byId[i.trackId]?.let { i to it } }
}

val LocalUi = staticCompositionLocalOf<Ui> { error("Falta Ui") }

/** Mantiene [Ui] al día con la biblioteca y los ajustes. Devuelve cierto cuando ya hay ajustes que mostrar. */
@Composable
fun observe(ui: Ui): Boolean {
    val graph = ui.graph
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(ui) { graph.settings.data.collect { ui.settings = it; ready = true } }
    LaunchedEffect(ui) {
        // Durante un envío grande cambia con cada canción: se refresca como mucho dos veces por segundo.
        graph.dao.tracks().conflate().collect { l -> ui.byId = l.associateBy { it.id }; ui.tracks = l.sortedFor(SortBy.TITLE, false); delay(500) }
    }
    LaunchedEffect(ui) { graph.dao.playlists().collect { ui.playlists = it } }
    LaunchedEffect(ui) { graph.dao.playlistItems().collect { ui.items = it } }
    return ready
}

/** Tema, imagen de fondo y superficie sobre la que se dibuja todo lo demás. */
@Composable
fun Themed(ui: Ui, content: @Composable () -> Unit) = AppTheme(ui.settings) {
    val scheme = MaterialTheme.colorScheme
    val image = ui.settings.backgroundImage
    Surface(Modifier.fillMaxSize(), color = scheme.background) {
        if (image != 0L) Backdrop(Picture.BACKGROUND.file(ui.graph.filesDir, image), scheme.background, Modifier.fillMaxSize())
    }
    // Con imagen, las pantallas no pintan fondo propio; diálogos, menús y reproductor pequeño sí.
    MaterialTheme(if (image == 0L) scheme else scheme.copy(background = Color.Transparent, surface = Color.Transparent)) {
        Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = scheme.onBackground) { content() }
    }
}

@Composable
fun Screens(ui: Ui, home: @Composable () -> Unit, player: @Composable () -> Unit = { PlayerScreen() }, modifier: Modifier = Modifier, more: NavGraphBuilder.() -> Unit = {}) {
    // Al ser transparentes, una pantalla debe irse antes de que aparezca la siguiente.
    NavHost(ui.nav, "home", modifier, enterTransition = { fadeIn(tween(180, delayMillis = 90)) }, exitTransition = { fadeOut(tween(90)) }) {
        composable("home") { home() }
        composable("detail/{kind}/{key}") { DetailScreen(it.text("kind"), it.text("key")) }
        composable("player") { player() }
        composable("lyrics/{id}") { LyricsEditScreen(it.text("id").toLongOrNull() ?: 0) }
        composable("sync/{id}") { LyricsSyncScreen(it.text("id").toLongOrNull() ?: 0) }
        composable("edit/{id}") { TagEditScreen(it.text("id").toLongOrNull() ?: 0) }
        composable("equalizer") { EqualizerScreen() }
        composable("settings") { SettingsScreen() }
        composable("layout") { LayoutScreen() }
        composable("send") { SendScreen() }
        composable("receive") { ReceiveScreen() }
        more()
    }
    ui.toPlaylist?.let { AddToPlaylistDialog(it) { ui.toPlaylist = null } }
}

private fun androidx.navigation.NavBackStackEntry.text(key: String) = arguments?.read { if (contains(key)) getString(key) else "" }.orEmpty()
