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
                    if (query != null) TextField(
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
