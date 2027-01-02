package com.myownplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.myownplayer.app.AppGraph
import com.myownplayer.app.data.PlayerStyle
import com.myownplayer.app.data.Tab
import com.myownplayer.app.playback.RepeatMode
import com.myownplayer.app.playback.SleepState
import com.myownplayer.app.share.ShareState
import com.myownplayer.app.share.transferring
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Atajos de teclado. Solo llegan las teclas que no usó un campo de texto ni un botón. */
class Shortcuts {
    var back: () -> Unit = {}
    var search: () -> Unit = {}
    var graph: AppGraph? = null

    fun handle(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val player = graph?.player ?: return false
        val command = e.isCtrlPressed || e.isMetaPressed
        when {
            e.key == Key.Spacebar && !command -> player.toggle()
            e.key == Key.Escape -> back()
            command && e.key == Key.F -> search()
            command && e.key == Key.DirectionRight -> player.next()
            command && e.key == Key.DirectionLeft -> player.previous()
            else -> return false
        }
        return true
    }
}

private val Tab.icon: ImageVector get() = when (this) {
    Tab.SONGS -> Icons.Rounded.MusicNote; Tab.ALBUMS -> Icons.Rounded.Album; Tab.ARTISTS -> Icons.Rounded.Person; Tab.FOLDERS -> Icons.Rounded.Folder
    Tab.PLAYLISTS -> Icons.AutoMirrored.Rounded.QueueMusic; Tab.FAVORITES -> Icons.Rounded.Favorite; Tab.YOUTUBE -> Icons.Rounded.SmartDisplay
}

@Composable
fun DesktopRoot(graph: AppGraph, shortcuts: Shortcuts, start: (Ui) -> Unit = {}, extra: @Composable () -> Unit = {}) {
    val nav = rememberNavController()
    val ui = remember(nav) { Ui(graph, nav) }
    if (!observe(ui)) return
    LaunchedEffect(Unit) {
        graph.rescan()
        withContext(Dispatchers.IO) { graph.share.cleanLeftovers() }
        graph.player.restore(graph.settings.data.first())
    }
    val messages = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { graph.player.error.collect { if (it != null) { graph.player.error.value = null; messages.showSnackbar(it) } } }
    Themed(ui) {
        CompositionLocalProvider(LocalUi provides ui) {
            var query by remember { mutableStateOf("") }
            val focus = remember { FocusRequester() }
            SideEffect {
                shortcuts.graph = graph
                shortcuts.back = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
                shortcuts.search = { nav.popBackStack("home", false); runCatching { focus.requestFocus() } }
            }
            Box(Modifier.fillMaxSize()) {
                Column {
                    Row(Modifier.weight(1f)) {
                        Sidebar { query = "" }
                        VerticalDivider()
                        Screens(ui, { DesktopHome(query, { query = it }, focus) }, { WidePlayer() }, Modifier.weight(1f))
                    }
                    PlayerBar()
                }
                SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
            }
            LaunchedEffect(Unit) { start(ui) }
            extra()
        }
    }
}

@Composable
private fun Sidebar(clearSearch: () -> Unit) {
    val ui = LocalUi.current
    val entry by ui.nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tabs = ui.settings.allTabs.filter { it.visible }.map { it.tab }
    val tab = ui.tab?.takeIf { it in tabs } ?: tabs.firstOrNull() ?: Tab.SONGS
    val transfer by ui.graph.share.state.collectAsState()
    val scan by ui.graph.scanner.state.collectAsState()
    Column(Modifier.width(232.dp).fillMaxHeight().padding(12.dp)) {
        @Composable fun item(text: String, icon: ImageVector, selected: Boolean, badge: (@Composable () -> Unit)? = null, action: () -> Unit) {
            val color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            Surface(action, Modifier.fillMaxWidth().padding(vertical = 2.dp), shape = RoundedCornerShape(12.dp), color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background, contentColor = color) {
                Row(Modifier.padding(12.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Icon(icon, null, Modifier.size(20.dp)); Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1); badge?.invoke() }
            }
        }
        fun open(screen: String) { if (route != screen) { ui.nav.popBackStack("home", false); ui.nav.navigate(screen) { launchSingleTop = true } } }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            tabs.forEach { t -> item(t.label, t.icon, route == "home" && t == tab) { clearSearch(); ui.tab = t; ui.nav.popBackStack("home", false) } }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            val busy: (@Composable () -> Unit)? = if (!transfer.transferring) null else ({ CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) })
            // Con un envío en marcha, el acceso lleva de vuelta a su pantalla.
            val sending = transfer.transferring && ui.graph.toShare.isNotEmpty()
            if (sending) item("Enviando…", Icons.Rounded.Upload, route == "send", busy) { open("send") }
            item("Recibir música", Icons.Rounded.Download, route == "receive", if (sending) null else busy) { if (!sending) open("receive") else open("send") }
            item("Ecualizador", Icons.Rounded.Equalizer, route == "equalizer") { open("equalizer") }
            item("Colores y diseño", Icons.Rounded.Palette, route == "layout") { open("layout") }
            item("Ajustes", Icons.Rounded.Settings, route == "settings") { open("settings") }
        }
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (scan.running) "Buscando… ${scan.found}" else songs(ui.tracks.size), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ ui.graph.rescan() }, enabled = !scan.running) { Icon(Icons.Rounded.Refresh, "Buscar música de nuevo", Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun DesktopHome(query: String, onQuery: (String) -> Unit, focus: FocusRequester) {
    val ui = LocalUi.current
    val scan by ui.graph.scanner.state.collectAsState()
    val tabs = ui.settings.allTabs.filter { it.visible }.map { it.tab }.ifEmpty { listOf(Tab.SONGS) }
    val tab = ui.tab?.takeIf { it in tabs } ?: tabs.first()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Text(if (query.isBlank()) tab.label else "Resultados", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                query, onQuery, Modifier.width(340.dp).focusRequester(focus).onPreviewKeyEvent { if (it.key == Key.Escape && it.type == KeyEventType.KeyDown && query.isNotEmpty()) { onQuery(""); true } else false },
                placeholder = { Text("Canción, artista o álbum") }, singleLine = true, shape = RoundedCornerShape(50), leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Rounded.Close, "Borrar búsqueda") } },
            )
        }
        val text = query.trim()
        if (text.isNotEmpty()) {
            val found = remember(text, ui.tracks) { ui.tracks.filter { t -> listOf(t.title, t.artist, t.album).any { it.contains(text, ignoreCase = true) } } }
            TrackList(found, sortable = true, empty = "Nada coincide con «$text»")
        } else key(tab) { TabContent(tab, scan.running) }
    }
}

@Composable
private fun PlayerBar() {
    val ui = LocalUi.current
    val player = ui.graph.player
    val state by player.state.collectAsState()
    val track = ui.byId[state.trackId] ?: return
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onSurfaceVariant
    var sleep by remember { mutableStateOf(false) }
    val timer by ui.graph.sleepTimer.state.collectAsState()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().height(84.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            fun toggleBig() { if (ui.nav.currentDestination?.route == "player") ui.nav.popBackStack() else ui.nav.navigate("player") { launchSingleTop = true } }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f, false).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Abrir reproductor") { toggleBig() }, verticalAlignment = Alignment.CenterVertically) {
                    Cover(track, Modifier.size(56.dp))
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(track.shownArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = off)
                    }
                }
                IconButton({ ui.graph.scope.launch { ui.graph.dao.toggleFavorite(track.id) } }) {
                    Icon(if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (track.favorite) "Quitar de favoritos" else "Añadir a favoritos", tint = if (track.favorite) on else off)
                }
            }
            Column(Modifier.weight(1.4f), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ player.toggleShuffle() }, Modifier.size(36.dp)) { Icon(Icons.Rounded.Shuffle, if (state.shuffle) "Aleatorio activado" else "Aleatorio desactivado", Modifier.size(20.dp), if (state.shuffle) on else off) }
                    IconButton({ player.previous() }, Modifier.size(40.dp)) { Icon(Icons.Rounded.SkipPrevious, "Anterior") }
                    FilledIconButton({ player.toggle() }, Modifier.size(40.dp)) { Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (state.playing) "Pausar" else "Reproducir") }
                    IconButton({ player.next() }, Modifier.size(40.dp)) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
                    IconButton({ player.cycleRepeat() }, Modifier.size(36.dp)) {
                        Icon(if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            when (state.repeat) { RepeatMode.ONE -> "Repetir canción"; RepeatMode.ALL -> "Repetir todo"; RepeatMode.OFF -> "Repetir desactivado" },
                            Modifier.size(20.dp), if (state.repeat == RepeatMode.OFF) off else on)
                    }
                }
                val position by rememberPosition(state)
                var drag by remember { mutableStateOf<Float?>(null) }
                val length = state.durationMs.coerceAtLeast(1)
                val shown = drag ?: (position.toFloat() / length).coerceIn(0f, 1f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(time((shown * length).toLong()), style = MaterialTheme.typography.labelSmall, color = off)
                    ThinSlider(shown, { drag = it }, Modifier.weight(1f).padding(horizontal = 8.dp)) { drag?.let { player.seekTo((it * length).toLong()) }; drag = null }
                    Text(time(state.durationMs), style = MaterialTheme.typography.labelSmall, color = off)
                }
            }
            Row(Modifier.weight(1f), Arrangement.End, Alignment.CenterVertically) {
                TextButton({ sleep = true }, contentPadding = PaddingValues(8.dp)) {
                    Icon(Icons.Rounded.Bedtime, "Temporizador de apagado", Modifier.size(20.dp), if (timer == SleepState.Off) off else on)
                    when (val t = timer) { is SleepState.Running -> Text(" " + time(t.remainingMs)); SleepState.EndOfTrack -> Text(" Al terminar", maxLines = 1); SleepState.Off -> Unit }
                }
                IconButton({ toggleBig() }) { Icon(Icons.Rounded.Lyrics, "Letra y cola", Modifier.size(20.dp), off) }
                var volume by remember { mutableStateOf<Float?>(null) }
                val v = volume ?: ui.settings.volume
                var before by remember { mutableFloatStateOf(1f) }
                fun set(x: Float) { ui.graph.update { it.copy(volume = x) } }
                IconButton({ if (v > 0) { before = v; set(0f) } else set(before) }) { Icon(if (v > 0) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, if (v > 0) "Silenciar" else "Activar sonido", Modifier.size(20.dp), off) }
                // Se oye al arrastrar; se guarda al soltar.
                ThinSlider(v, { volume = it; ui.graph.effects.apply(ui.settings.copy(volume = it)) }, Modifier.width(100.dp)) { volume?.let(::set); volume = null }
            }
        }
    }
    if (sleep) SleepDialog(timer) { sleep = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(value: Float, onChange: (Float) -> Unit, modifier: Modifier, onDone: () -> Unit) {
    val on = MaterialTheme.colorScheme.primary
    // Un solo estado para toda la vida del control: cambiarlo a mitad cortaría el arrastre.
    val slider = remember { SliderState(value) }
    SideEffect { if (slider.value != value) slider.value = value }
    Slider(
        state = slider, onValueChange = onChange, modifier = modifier.height(24.dp), onValueChangeFinished = onDone,
        thumb = { Box(Modifier.size(12.dp).background(on, RoundedCornerShape(50))) },
        track = { state ->
            // Se lee al dibujar, para que el relleno vaya siempre a la par del punto.
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.outlineVariant).drawBehind { drawRect(on, size = size.copy(width = size.width * state.value.coerceIn(0f, 1f))) })
        },
    )
}

/** Portada a un lado, y letra o cola al otro. */
@Composable
private fun WidePlayer() {
    val ui = LocalUi.current
    val state by ui.graph.player.state.collectAsState()
    val track = ui.byId[state.trackId]
    if (track == null) { Page("Reproductor") { Empty("No hay nada en reproducción", Modifier.padding(it)) }; return }
    val style = ui.settings.playerStyle
    var queue by remember(style) { mutableStateOf(style == PlayerStyle.COMPACT) }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ ui.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") }
            Spacer(Modifier.weight(1f))
            FilterChip(!queue, { queue = false }, { Text("Letra") }, leadingIcon = { Icon(Icons.Rounded.Lyrics, null) })
            Spacer(Modifier.width(8.dp))
            FilterChip(queue, { queue = true }, { Text("Cola") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) })
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones") }
                DropdownMenu(menu, { menu = false }) { TrackMenu(track) { menu = false } }
            }
        }
        Row(Modifier.weight(1f).padding(20.dp, 8.dp), Arrangement.spacedBy(36.dp)) {
            if (style != PlayerStyle.LYRICS) Column(Modifier.weight(if (style == PlayerStyle.CLASSIC) 1f else .5f).fillMaxHeight(), Arrangement.Center, Alignment.CenterHorizontally) {
                Cover(track, Modifier.weight(1f, false).aspectRatio(1f), 20.dp)
                Text(track.title, Modifier.padding(top = 16.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall)
                Text("${track.shownArtist} · ${track.shownAlbum}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) { if (queue) QueuePane(state) else LyricsPane(track, state) }
        }
    }
}
