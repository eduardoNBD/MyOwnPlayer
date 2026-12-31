package com.myownplayer.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.myownplayer.app.AppGraph
import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.data.Track
import com.myownplayer.app.metadata.CoverChange
import com.myownplayer.app.metadata.Lrc
import com.myownplayer.app.metadata.LyricLine
import com.myownplayer.app.metadata.TagInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Guarda en el archivo y actualiza la biblioteca. Devuelve el error, o nulo si salió bien. */
private suspend fun AppGraph.save(track: Track, action: () -> Unit): String? = withContext(Dispatchers.IO) {
    runCatching { action(); scanner.refresh(track.file) { true } }.exceptionOrNull()?.let { it.message ?: "No se pudo guardar" }
}

@Composable
fun LyricsEditScreen(id: Long) {
    val ui = LocalUi.current
    val track = ui.byId[id] ?: return
    val loaded by rememberLyrics(track)
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(loaded) { if (text == null) loaded?.let { text = it.getOrNull()?.raw.orEmpty() } }
    val current = text ?: return
    val synced = remember(current) { Lrc.parse(current).size }

    fun save(then: () -> Unit) {
        saving = true
        scope.launch {
            error = ui.graph.save(track) { ui.graph.tags.saveLyrics(track.file, current) }
            saving = false
            if (error == null) then()
        }
    }
    Page("Letra", actions = {
        TextButton({ save { ui.nav.popBackStack() } }, enabled = !saving) { Text("Guardar") }
    }) { padding ->
        Column(Modifier.padding(padding).imePadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text(track.title, style = MaterialTheme.typography.titleMedium)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(current, { if (it.length <= 30_000) text = it }, Modifier.weight(1f).fillMaxWidth(), placeholder = { Text("Pega aquí la letra") })
            Text(
                if (synced > 0) "Tiene tiempos: se mostrará sincronizada ($synced líneas)."
                else if (track.format == AudioFormat.AAC) "AAC no admite metadatos: la letra se guardará en un archivo .lrc junto a la canción."
                else "Se guardará dentro de la canción como texto fijo. Si quieres, puedes sincronizarla.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton({ save { ui.nav.navigate("sync/$id") } }, enabled = current.isNotBlank() && !saving) {
                Icon(Icons.Rounded.Timer, null); Text(if (synced > 0) " Volver a sincronizar" else " Guardar y sincronizar")
            }
        }
    }
}

@Composable
fun LyricsSyncScreen(id: Long) {
    val ui = LocalUi.current
    val track = ui.byId[id] ?: return
    val player = ui.graph.player
    val state by player.state.collectAsStateWithLifecycle()
    val loaded by rememberLyrics(track)
    val lines = remember(loaded) { loaded?.getOrNull()?.plain?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty() }
    var times by remember { mutableStateOf(emptyList<Long>()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(times.size) { list.animateScrollToItem((times.size - 2).coerceAtLeast(0)) }
    val started = state.trackId == id
    // Siempre se sincroniza desde el principio de la canción.
    LaunchedEffect(Unit) { if (player.state.value.trackId == id) { player.pause(); player.seekTo(0) } }
    val done = lines.isNotEmpty() && times.size == lines.size

    Page("Sincronizar letra", actions = {
        TextButton({
            scope.launch {
                val lrc = Lrc.format(times.mapIndexed { i, t -> LyricLine(t, lines[i]) })
                error = ui.graph.save(track) { ui.graph.tags.saveLyrics(track.file, lrc) }
                if (error == null) ui.nav.popBackStack("lyrics/{id}", inclusive = true)
            }
        }, enabled = done) { Text("Guardar") }
    }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Inicia la canción y toca «Marcar línea» justo cuando empiece a cantarse cada una.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
                itemsIndexed(lines) { i, line ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(times.getOrNull(i)?.let(::time) ?: "–:––", Modifier.width(56.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(line, fontWeight = if (i == times.size) FontWeight.Bold else FontWeight.Normal,
                            color = if (i == times.size) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            if (started) SeekBar(state)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton({ if (started) player.toggle() else player.play(listOf(track), 0) }) {
                    Icon(if (started && state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir o pausar")
                }
                IconButton({ times = times.dropLast(1); player.seekTo(((times.lastOrNull() ?: 0) - 1000).coerceAtLeast(0)) }, enabled = started && times.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Deshacer última línea")
                }
                Button({ times = times + maxOf(player.positionMs, times.lastOrNull() ?: 0) }, Modifier.weight(1f).height(64.dp), enabled = started && state.playing && !done) {
                    Text(if (done) "Listo: guarda los cambios" else "Marcar línea")
                }
            }
        }
    }
}

/** Los que empiezan por lo escrito van primero; no distingue mayúsculas ni acentos. */
fun albumMatches(albums: List<String>, text: String): List<String> {
    fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
    val q = plain(text.trim())
    return albums.filter { q in plain(it) }.sortedBy { !plain(it).startsWith(q) }
}

/** Se elige de los álbumes que ya existen; escribir filtra la lista y también permite crear uno nuevo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val ui = LocalUi.current
    val albums = remember(ui.tracks) { ui.tracks.map { it.album }.filter { it.isNotBlank() }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER) }
    var open by remember { mutableStateOf(false) }
    // Al abrir sin haber escrito se muestran todos, no solo el actual.
    var typed by remember { mutableStateOf(false) }
    val options = remember(albums, value, typed) { (if (typed) albumMatches(albums, value) else albums).take(100) }
    ExposedDropdownMenuBox(open && options.isNotEmpty(), { if (enabled) { open = it; if (it) typed = false } }) {
        OutlinedTextField(
            value, { onChange(it); typed = true; open = true }, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled),
            enabled = enabled, label = { Text("Álbum") }, singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.SecondaryEditable, enabled)) },
            supportingText = { if (value.isNotBlank() && value.trim() !in albums) Text("Se creará un álbum nuevo") },
        )
        ExposedDropdownMenu(open && options.isNotEmpty(), { open = false }) {
            options.forEach { a -> DropdownMenuItem({ Text(a) }, { onChange(a); typed = false; open = false }) }
        }
    }
}

@Composable
fun TagEditScreen(id: Long) {
    val ui = LocalUi.current
    val track = ui.byId[id] ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<TagInfo?>(null) }
    var cover by remember { mutableStateOf<CoverChange?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(id) { info = withContext(Dispatchers.IO) { ui.graph.tags.read(track.file) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            val data = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            when {
                data == null -> error = "No se pudo abrir la imagen"
                mime != "image/jpeg" && mime != "image/png" -> error = "La portada debe ser JPG o PNG"
                data.size > 10_000_000 -> error = "La portada debe pesar menos de 10 MB"
                else -> { cover = CoverChange(data, mime); error = null }
            }
        }
    }
    val editable = track.format != AudioFormat.AAC
    Page("Editar datos", actions = {
        TextButton({
            val i = info ?: return@TextButton
            saving = true
            scope.launch {
                error = ui.graph.save(track) { ui.graph.tags.saveInfo(track.file, i, cover) }
                saving = false
                if (error == null) ui.nav.popBackStack()
            }
        }, enabled = editable && !saving && info != null) { Text("Guardar") }
    }) { padding ->
        val i = info ?: return@Page
        Column(Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            if (!editable) Text("El formato AAC no admite metadatos.", color = MaterialTheme.colorScheme.error)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.size(120.dp)) {
                    val change = cover
                    if (change?.data != null) AsyncImage(change.data, "Portada nueva", Modifier.fillMaxSize())
                    else Cover(if (change == null) track else null, Modifier.fillMaxSize())
                }
                Column {
                    TextButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = editable) { Text("Cambiar portada") }
                    TextButton({ cover = CoverChange(null) }, enabled = editable) { Text("Quitar portada") }
                }
            }
            @Composable fun field(label: String, value: String, change: (String) -> TagInfo) =
                OutlinedTextField(value, { info = change(it) }, Modifier.fillMaxWidth(), enabled = editable, label = { Text(label) }, singleLine = true)
            field("Título", i.title) { i.copy(title = it) }
            field("Artista", i.artist) { i.copy(artist = it) }
            AlbumField(i.album, editable) { info = i.copy(album = it) }
            field("Género", i.genre) { i.copy(genre = it) }
            field("Año", i.year) { i.copy(year = it) }
            field("Número de pista", i.trackNumber) { i.copy(trackNumber = it) }
            Text(track.path, style = MaterialTheme.typography.bodySmall)
        }
    }
}
