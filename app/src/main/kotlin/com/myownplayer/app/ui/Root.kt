package com.myownplayer.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.myownplayer.app.AppGraph
import com.myownplayer.app.data.Playlist
import com.myownplayer.app.data.PlaylistItem
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Tab
import com.myownplayer.app.data.Track
import com.myownplayer.app.share.transferring
import com.myownplayer.app.youtube.YouTubeLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first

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
    fun detail(kind: String, key: String) = nav.navigate("detail/$kind/${Uri.encode(key)}")
    fun playlistTracks(id: Long) = items.filter { it.playlistId == id }.mapNotNull { i -> byId[i.trackId]?.let { i to it } }
}

val LocalUi = staticCompositionLocalOf<Ui> { error("Falta Ui") }

@Composable
fun Root(graph: AppGraph, sharedText: MutableStateFlow<String?>) {
    val nav = rememberNavController()
    val ui = remember(nav) { Ui(graph, nav) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(ui) { graph.settings.data.collect { ui.settings = it; ready = true } }
    LaunchedEffect(ui) { 
        // Durante un envío grande cambia con cada canción: se refresca como mucho dos veces por segundo.
        graph.dao.tracks().conflate().collect { l -> ui.byId = l.associateBy { it.id }; ui.tracks = l; delay(500) }
    }
    LaunchedEffect(ui) { graph.dao.playlists().collect { ui.playlists = it } }
    LaunchedEffect(ui) { graph.dao.playlistItems().collect { ui.items = it } }
    if (!ready) return

    AppTheme(ui.settings) {
        val scheme = MaterialTheme.colorScheme
        val image = ui.settings.backgroundImage
        Surface(Modifier.fillMaxSize(), color = scheme.background) {
            if (image != 0L) Backdrop(image, scheme.background, Modifier.fillMaxSize())
        }
        // Con imagen, las pantallas no pintan fondo propio; diálogos, menús y reproductor pequeño sí.
        MaterialTheme(if (image == 0L) scheme else scheme.copy(background = Color.Transparent, surface = Color.Transparent)) {
        Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = scheme.onBackground) {
            var access by remember { mutableStateOf(graph.source.hasAccess()) }
            LifecycleResumeEffect(Unit) {
                access = graph.source.hasAccess()
                onPauseOrDispose { graph.player.save() }
            }
            if (!access) { AccessScreen(graph); return@Surface }

            val context = LocalContext.current
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            LaunchedEffect(Unit) {
                graph.rescan()
                withContext(Dispatchers.IO) { graph.share.cleanLeftovers() }
                graph.player.restore(graph.settings.data.first())
                if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            val text by sharedText.collectAsStateWithLifecycle()
            LaunchedEffect(text) {
                val id = text?.let(YouTubeLink::videoId)
                sharedText.value = null
                if (id != null) { ui.videoId = id; nav.navigate("youtube") { launchSingleTop = true } }
            }
            CompositionLocalProvider(LocalUi provides ui) {
                // Al ser transparentes, una pantalla debe irse antes de que aparezca la siguiente.
                NavHost(nav, "home", enterTransition = { fadeIn(tween(180, delayMillis = 90)) }, exitTransition = { fadeOut(tween(90)) }) {
                    composable("home") { HomeScreen() }
                    composable("detail/{kind}/{key}") { DetailScreen(it.arguments?.getString("kind").orEmpty(), it.arguments?.getString("key").orEmpty()) }
                    composable("player") { PlayerScreen() }
                    composable("lyrics/{id}") { LyricsEditScreen(it.arguments?.getString("id")?.toLongOrNull() ?: 0) }
                    composable("sync/{id}") { LyricsSyncScreen(it.arguments?.getString("id")?.toLongOrNull() ?: 0) }
                    composable("edit/{id}") { TagEditScreen(it.arguments?.getString("id")?.toLongOrNull() ?: 0) }
                    composable("equalizer") { EqualizerScreen() }
                    composable("settings") { SettingsScreen() }
                    composable("layout") { LayoutScreen() }
                    composable("send") { SendScreen() }
                    composable("receive") { ReceiveScreen() }
                    composable("youtube") { Page("YouTube") { YouTubePane(Modifier.padding(it)) } }
                }
                ui.toPlaylist?.let { AddToPlaylistDialog(it) { ui.toPlaylist = null } }
            }
        }
        }
    }
}

@Composable
private fun AccessScreen(graph: AppGraph) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.LibraryMusic, null, tint = MaterialTheme.colorScheme.primary)
        Text("Encuentra tu música", style = MaterialTheme.typography.headlineSmall)
        Text("MyOwnPlayer necesita acceso a los archivos para buscar canciones en todo el teléfono y guardar letras en ellas. Activa el permiso en la siguiente pantalla y vuelve aquí.")
        Button({ context.startActivity(graph.source.accessIntent()) }) { Text("Dar acceso a los archivos") }
    }
}
