package com.myownplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myownplayer.app.data.Playlist
import com.myownplayer.app.data.Tab
import com.myownplayer.app.data.Track
import com.myownplayer.app.data.sortedFor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen() {
    val ui = LocalUi.current
    var search by remember { mutableStateOf<String?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val scan by ui.graph.scanner.state.collectAsStateWithLifecycle()
    val tabs = ui.settings.allTabs.filter { it.visible }.map { it.tab }.ifEmpty { listOf(Tab.SONGS) }
    val tab = ui.tab?.takeIf { it in tabs } ?: tabs.first()

    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, drawerContent = { HomeDrawer { action -> scope.launch { drawer.close() }; action() } }) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Rounded.Menu, "Abrir menú") } },
                title = {
                    val query = search
                    if (query == null) Text("MyOwnPlayer") else TextField(
                        query, { search = it }, placeholder = { Text("Canción, artista o álbum") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                },
                actions = {
                    IconButton({ search = if (search == null) "" else null }) {
                        Icon(if (search == null) Icons.Rounded.Search else Icons.Rounded.Close, if (search == null) "Buscar" else "Cerrar búsqueda")
                    }
                    IconButton({ ui.nav.navigate("receive") }) { Icon(Icons.Rounded.Download, "Recibir música") }
                },
            )
        },
        bottomBar = { MiniPlayer() },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (scan.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            val query = search?.trim().orEmpty()
            if (query.isNotEmpty()) {
                val found = remember(query, ui.tracks) { ui.tracks.filter { t -> listOf(t.title, t.artist, t.album).any { it.contains(query, ignoreCase = true) } } }
                TrackList(found, empty = "Nada coincide con «$query»")
                return@Column
            }
            PrimaryScrollableTabRow(tabs.indexOf(tab), edgePadding = 8.dp) {
                tabs.forEach { t -> Tab(t == tab, { ui.tab = t }, text = { Text(t.label) }) }
            }
            key(tab) { TabContent(tab, scan.running) }
        }
    }
    }
}

@Composable
private fun HomeDrawer(run: (() -> Unit) -> Unit) {
    val ui = LocalUi.current
    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text("MyOwnPlayer", Modifier.padding(16.dp, 24.dp, 16.dp, 4.dp), style = MaterialTheme.typography.headlineSmall)
            Text(songs(ui.tracks.size), Modifier.padding(16.dp, 0.dp, 16.dp, 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            @Composable fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
                NavigationDrawerItem({ Text(text) }, false, { run(action) }, icon = { Icon(icon, null) })
            item("Buscar música de nuevo", Icons.Rounded.Refresh) { ui.graph.rescan() }
            item("Recibir música", Icons.Rounded.Download) { ui.nav.navigate("receive") }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            item("Ecualizador", Icons.Rounded.Equalizer) { ui.nav.navigate("equalizer") }
            item("Colores y diseño", Icons.Rounded.Palette) { ui.nav.navigate("layout") }
            item("Ajustes", Icons.Rounded.Settings) { ui.nav.navigate("settings") }
        }
    }
}

@Composable
private fun TabContent(tab: Tab, scanning: Boolean) {
    val ui = LocalUi.current
    val grid = tab in ui.settings.gridTabs
    val tracks = ui.tracks
    when (tab) {
        Tab.SONGS -> TrackList(tracks, grid = grid, sortable = true, empty = if (scanning) "Buscando música…" else "No se encontró música. Revisa los formatos y filtros en Ajustes.")
        Tab.ALBUMS -> Groups("album", remember(tracks) { tracks.groupBy { it.album }.toSortedMap(String.CASE_INSENSITIVE_ORDER.thenBy { it }).toList() }, grid, "Álbum desconocido") { it.first().shownArtist }
        Tab.ARTISTS -> Groups("artist", remember(tracks) { tracks.groupBy { it.artist }.toSortedMap(String.CASE_INSENSITIVE_ORDER.thenBy { it }).toList() }, grid, "Artista desconocido") { songs(it.size) }
        Tab.FOLDERS -> {
            val folders = remember(tracks) { tracks.groupBy { it.folder }.toList().sortedBy { it.first.substringAfterLast('/').lowercase() } }
            LazyColumn {
                items(folders) { (path, list) ->
                    ListItem(
                        { Text(path.substringAfterLast('/')) }, Modifier.clickable { ui.detail("folder", path) },
                        supportingContent = { Text("${songs(list.size)} · $path", maxLines = 1, overflow = TextOverflow.StartEllipsis) },
                        leadingContent = { Icon(Icons.Rounded.Folder, null) },
                    )
                }
            }
        }
        Tab.PLAYLISTS -> Playlists()
        Tab.FAVORITES -> TrackList(tracks.filter { it.favorite }, grid = grid, sortable = true, empty = "Marca canciones con el corazón para verlas aquí")
        Tab.YOUTUBE -> YouTubePane()
    }
}

@Composable
private fun Groups(kind: String, groups: List<Pair<String, List<Track>>>, grid: Boolean, unknown: String, subtitle: (List<Track>) -> String) {
    val ui = LocalUi.current
    if (groups.isEmpty()) { Empty("Aún no hay música"); return }
    if (grid) LazyVerticalGrid(GridCells.Fixed(ui.settings.gridColumns), contentPadding = PaddingValues(8.dp)) {
        items(groups) { (name, list) -> Tile(list.first(), name.ifBlank { unknown }, subtitle(list)) { ui.detail(kind, name) } }
    } else LazyColumn {
        items(groups) { (name, list) ->
            ListItem(
                { Text(name.ifBlank { unknown }, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { ui.detail(kind, name) },
                supportingContent = { Text(subtitle(list), maxLines = 1) }, leadingContent = { Cover(list.first(), Modifier.size(48.dp)) },
            )
        }
    }
}

@Composable
private fun Playlists() {
    val ui = LocalUi.current
    var creating by remember { mutableStateOf(false) }
    LazyColumn {
        item { ListItem({ Text("Nueva lista") }, Modifier.clickable { creating = true }, leadingContent = { Icon(Icons.Rounded.Add, null) }) }
        items(ui.playlists) { p ->
            ListItem(
                { Text(p.name) }, Modifier.clickable { ui.detail("playlist", p.id.toString()) },
                supportingContent = { Text(songs(ui.playlistTracks(p.id).size)) },
                leadingContent = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
            )
        }
    }
    if (creating) TextDialog("Nueva lista", confirm = "Crear", onDismiss = { creating = false }) { n -> ui.graph.scope.launch { ui.graph.dao.insert(Playlist(name = n)) } }
}

@Composable
fun DetailScreen(kind: String, key: String) {
    val ui = LocalUi.current
    val dao = ui.graph.dao
    val listId = key.toLongOrNull() ?: 0
    val items = if (kind == "playlist") ui.playlistTracks(listId) else emptyList()
    val tracks = when (kind) {
        "album" -> ui.tracks.filter { it.album == key }.sortedBy { it.trackNumber }
        "artist" -> ui.tracks.filter { it.artist == key }.sortedBy { it.album }
        "folder" -> ui.tracks.filter { it.folder == key }
        else -> items.map { it.second }
    }
    val s = ui.settings
    val ordered = if (kind == "folder") remember(tracks, s.sortBy, s.sortDescending) { tracks.sortedFor(s.sortBy, s.sortDescending) } else tracks
    val title = when (kind) {
        "album" -> key.ifBlank { "Álbum desconocido" }
        "artist" -> key.ifBlank { "Artista desconocido" }
        "folder" -> key.substringAfterLast('/')
        else -> ui.playlists.find { it.id == listId }?.name.orEmpty()
    }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Page(title, actions = {
        IconButton({ ui.share(tracks) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Rounded.Share, "Enviar todo a otro teléfono") }
        if (kind == "playlist") {
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de la lista") }
            DropdownMenu(menu, { menu = false }) {
                MenuItem("Cambiar nombre") { menu = false; renaming = true }
                MenuItem("Eliminar lista") { menu = false; deleting = true }
            }
        }
    }, bottom = { MiniPlayer() }) { padding ->
        Column(Modifier.padding(padding)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Button({ ui.graph.player.play(ordered, 0) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Rounded.PlayArrow, null); Text("Reproducir") }
                FilledTonalButton({ ui.graph.player.play(tracks, 0, shuffle = true) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Rounded.Shuffle, null); Text("Aleatorio") }
            }
            TrackList(tracks, sortable = kind == "folder", empty = if (kind == "playlist") "Añade canciones desde su menú de opciones" else "No hay canciones aquí",
                extraMenu = if (kind != "playlist") null else { i, close ->
                    HorizontalDivider()
                    if (i > 0) MenuItem("Subir") { close(); ui.graph.scope.launch { dao.swap(items[i].first, items[i - 1].first) } }
                    if (i < items.lastIndex) MenuItem("Bajar") { close(); ui.graph.scope.launch { dao.swap(items[i].first, items[i + 1].first) } }
                    MenuItem("Quitar de esta lista") { close(); ui.graph.scope.launch { dao.deleteItem(items[i].first.id) } }
                })
        }
    }
    if (renaming) TextDialog("Cambiar nombre", title, "Guardar", { renaming = false }) { n -> ui.graph.scope.launch { dao.rename(listId, n) } }
    if (deleting) AlertDialog(
        { deleting = false }, title = { Text("¿Eliminar «$title»?") }, text = { Text("Las canciones no se borran del teléfono.") },
        confirmButton = { TextButton({ deleting = false; ui.nav.popBackStack(); ui.graph.scope.launch { dao.deletePlaylist(listId) } }) { Text("Eliminar") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancelar") } },
    )
}
