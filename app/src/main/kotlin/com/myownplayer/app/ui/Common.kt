package com.myownplayer.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myownplayer.app.data.Playlist
import com.myownplayer.app.data.SortBy
import com.myownplayer.app.data.Track
import com.myownplayer.app.data.sortedFor
import kotlinx.coroutines.launch

fun time(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun songs(n: Int) = if (n == 1) "1 canción" else "$n canciones"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, actions: @Composable RowScope.() -> Unit = {}, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val ui = LocalUi.current
    Scaffold(
        topBar = {
            TopAppBar(
                { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton({ ui.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver") } },
                actions = actions,
            )
        },
        bottomBar = bottom, content = content,
    )
}

@Composable
fun Empty(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SortBar(count: Int) {
    val ui = LocalUi.current
    val s = ui.settings
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(songs(count), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            TextButton({ open = true }) { Icon(Icons.Rounded.SwapVert, "Ordenar por"); Text(" " + if (s.sortBy.newestFirst) (if (s.sortDescending) "Más recientes" else "Más antiguas") else s.sortBy.label) }
            DropdownMenu(open, { open = false }) {
                SortBy.entries.forEach { o ->
                    DropdownMenuItem({ Text(o.label) }, {
                        // Al elegir una fecha, lo natural es ver primero lo más reciente.
                        if (o != s.sortBy) ui.graph.update { it.copy(sortBy = o, sortDescending = o.newestFirst) }
                        open = false
                    }, leadingIcon = { RadioButton(o == s.sortBy, null) })
                }
                HorizontalDivider()
                listOf(false, true).forEach { d ->
                    DropdownMenuItem({ Text(if (d) s.sortBy.descending else s.sortBy.ascending) }, { ui.graph.update { it.copy(sortDescending = d) }; open = false },
                        leadingIcon = { RadioButton(d == s.sortDescending, null) })
                }
            }
        }
    }
}

/** Lista o cuadrícula de canciones con menú y selección múltiple (pulsación larga). */
@Composable
fun TrackList(
    source: List<Track>, modifier: Modifier = Modifier, grid: Boolean = false, empty: String = "No hay canciones aquí",
    sortable: Boolean = false,
    extraMenu: (@Composable (index: Int, close: () -> Unit) -> Unit)? = null,
) {
    val ui = LocalUi.current
    val by = ui.settings.sortBy
    val descending = ui.settings.sortDescending
    val tracks = if (!sortable) source else remember(source, by, descending) { source.sortedFor(by, descending) }
    val player by ui.graph.player.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    if (tracks.isEmpty()) { Empty(empty, modifier); return }
    fun click(i: Int) {
        val id = tracks[i].id
        if (selected.isEmpty()) ui.graph.player.play(tracks, i) else selected = if (id in selected) selected - id else selected + id
    }
    Column(modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) {
            val chosen = tracks.filter { it.id in selected }
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ selected = emptySet() }) { Icon(Icons.Rounded.Close, "Cancelar selección") }
                Text("${chosen.size}", Modifier.weight(1f))
                IconButton({ selected = tracks.map { it.id }.toSet() }) { Icon(Icons.Rounded.SelectAll, "Seleccionar todo") }
                IconButton({ ui.toPlaylist = chosen; selected = emptySet() }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Añadir a una lista") }
                IconButton({ ui.share(chosen); selected = emptySet() }) { Icon(Icons.Rounded.Share, "Enviar a otro teléfono") }
            }
        }
        else if (sortable) SortBar(tracks.size)
        // Al cambiar el orden se vuelve al principio de la lista.
        key(if (sortable) by to descending else null) {
        if (grid) LazyVerticalGrid(GridCells.Fixed(ui.settings.gridColumns), contentPadding = PaddingValues(8.dp)) {
            itemsIndexed(tracks) { i, t ->
                Tile(t, t.title, t.shownArtist, t.id == player.trackId, t.id in selected, { selected = selected + t.id }) { click(i) }
            }
        } else LazyColumn {
            itemsIndexed(tracks) { i, t ->
                TrackRow(t, t.id == player.trackId, t.id in selected, { selected = selected + t.id }, { click(i) }) { close -> extraMenu?.invoke(i, close) }
            }
        }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(track: Track?, title: String, subtitle: String, active: Boolean = false, selected: Boolean = false, onLong: () -> Unit = {}, onClick: () -> Unit) {
    Column(
        Modifier.combinedClickable(onLongClick = onLong, onClick = onClick)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background).padding(8.dp),
    ) {
        Cover(track, Modifier.fillMaxWidth().aspectRatio(1f), 12.dp)
        Text(title, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground)
        Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(t: Track, active: Boolean, selected: Boolean, onLong: () -> Unit, onClick: () -> Unit, extra: @Composable (() -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
        supportingContent = { Text("${t.shownArtist} · ${time(t.durationMs)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Cover(t, Modifier.size(48.dp)) },
        trailingContent = {
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de ${t.title}") }
            DropdownMenu(menu, { menu = false }) { TrackMenu(t) { menu = false }; extra { menu = false } }
        },
        colors = ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background),
        modifier = Modifier.combinedClickable(onLongClick = onLong, onClick = onClick),
    )
}

@Composable
fun MenuItem(text: String, onClick: () -> Unit) = DropdownMenuItem({ Text(text) }, onClick)

@Composable
fun TrackMenu(t: Track, close: () -> Unit) {
    val ui = LocalUi.current
    @Composable fun item(text: String, action: () -> Unit) = MenuItem(text) { close(); action() }
    item("Reproducir después") { ui.graph.player.playNext(listOf(t)) }
    item("Añadir a la cola") { ui.graph.player.enqueue(listOf(t)) }
    item("Añadir a una lista") { ui.toPlaylist = listOf(t) }
    item(if (t.favorite) "Quitar de favoritos" else "Añadir a favoritos") { ui.graph.scope.launch { ui.graph.dao.toggleFavorite(t.id) } }
    item("Letra") { ui.nav.navigate("lyrics/${t.id}") }
    item("Editar datos") { ui.nav.navigate("edit/${t.id}") }
    item("Enviar a otro teléfono") { ui.share(listOf(t)) }
}

@Composable
fun TextDialog(title: String, initial: String = "", confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton({ onConfirm(text.trim()); onDismiss() }, enabled = text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
fun AddToPlaylistDialog(tracks: List<Track>, onDismiss: () -> Unit) {
    val ui = LocalUi.current
    var creating by remember { mutableStateOf(false) }
    fun add(id: Long) { ui.graph.scope.launch { ui.graph.dao.addToPlaylist(id, tracks.map { it.id }) }; onDismiss() }
    if (creating) TextDialog("Nueva lista", confirm = "Crear y añadir", onDismiss = onDismiss) { name ->
        ui.graph.scope.launch { ui.graph.dao.run { addToPlaylist(insert(Playlist(name = name)), tracks.map { it.id }) } }
    } else AlertDialog(
        onDismiss, title = { Text("Añadir a una lista") },
        text = {
            LazyColumn {
                item { ListItem({ Text("Nueva lista") }, Modifier.clickable { creating = true }, leadingContent = { Icon(Icons.Rounded.Add, null) }) }
                itemsIndexed(ui.playlists) { _, p -> ListItem({ Text(p.name) }, Modifier.clickable { add(p.id) }) }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
fun MiniPlayer() {
    val ui = LocalUi.current
    val state by ui.graph.player.state.collectAsStateWithLifecycle()
    val track = ui.byId[state.trackId] ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.clickable { ui.nav.navigate("player") { launchSingleTop = true } }) {
        Row(Modifier.navigationBarsPadding().fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(track, Modifier.size(48.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(track.shownArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            IconButton({ ui.graph.player.toggle() }) { Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (state.playing) "Pausar" else "Reproducir") }
            IconButton({ ui.graph.player.next() }) { Icon(Icons.Rounded.SkipNext, "Siguiente") }
        }
    }
}
