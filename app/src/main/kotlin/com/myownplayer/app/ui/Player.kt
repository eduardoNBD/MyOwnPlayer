package com.myownplayer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.myownplayer.app.data.PlayerStyle
import com.myownplayer.app.data.Track
import com.myownplayer.app.metadata.Lyrics
import com.myownplayer.app.playback.PlayerState
import com.myownplayer.app.playback.SleepState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Posición actual, actualizada solo mientras la pantalla está a la vista. */
@Composable
fun rememberPosition(state: PlayerState): State<Long> {
    val player = LocalUi.current.graph.player
    return produceState(player.positionMs, state) {
        do { value = player.positionMs; delay(200) } while (true)
    }
}

@Composable
fun rememberLyrics(track: Track): State<Result<Lyrics?>?> {
    val tags = LocalUi.current.graph.tags
    return produceState<Result<Lyrics?>?>(null, track.path, track.modified) {
        value = withContext(Dispatchers.IO) { runCatching { tags.lyrics(track.file) } }
    }
}

private enum class Pane { COVER, LYRICS, QUEUE }

@Composable
fun PlayerScreen() {
    val ui = LocalUi.current
    val state by ui.graph.player.state.collectAsStateWithLifecycle()
    val track = ui.byId[state.trackId]
    if (track == null) { Page("Reproductor") { Empty("No hay nada en reproducción", Modifier.padding(it)) }; return }
    val style = ui.settings.playerStyle
    var pane by remember(style) {
        mutableStateOf(when (style) { PlayerStyle.CLASSIC -> Pane.COVER; PlayerStyle.LYRICS -> Pane.LYRICS; PlayerStyle.COMPACT -> Pane.QUEUE })
    }
    var menu by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    val timer by ui.graph.sleepTimer.state.collectAsStateWithLifecycle()

    Page("", actions = {
        TextButton({ sleep = true }) {
            Icon(Icons.Rounded.Bedtime, "Temporizador de apagado")
            when (val t = timer) {
                is SleepState.Running -> Text(" " + time(t.remainingMs))
                SleepState.EndOfTrack -> Text(" Al terminar")
                SleepState.Off -> Unit
            }
        }
        IconButton({ ui.nav.navigate("equalizer") }) { Icon(Icons.Rounded.Equalizer, "Ecualizador") }
        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones") }
        DropdownMenu(menu, { menu = false }) { TrackMenu(track) { menu = false } }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                when (pane) {
                    Pane.COVER -> Cover(track, Modifier.fillMaxHeight(.95f).aspectRatio(1f, matchHeightConstraintsFirst = false), 24.dp)
                    Pane.LYRICS -> LyricsPane(track, state)
                    Pane.QUEUE -> QueuePane(state)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (pane != Pane.COVER) { Cover(track, Modifier.size(56.dp)); Spacer(Modifier.width(12.dp)) }
                Column(Modifier.weight(1f)) {
                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                    Text(track.shownArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({ ui.graph.scope.launch { ui.graph.dao.toggleFavorite(track.id) } }) {
                    Icon(if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (track.favorite) "Quitar de favoritos" else "Añadir a favoritos", tint = MaterialTheme.colorScheme.primary)
                }
            }
            SeekBar(state)
            Controls(state)
            Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                FilterChip(pane == Pane.COVER, { pane = Pane.COVER }, { Text("Portada") }, leadingIcon = { Icon(Icons.Rounded.Album, null) })
                FilterChip(pane == Pane.LYRICS, { pane = Pane.LYRICS }, { Text("Letra") }, leadingIcon = { Icon(Icons.Rounded.Lyrics, null) })
                FilterChip(pane == Pane.QUEUE, { pane = Pane.QUEUE }, { Text("Cola") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) })
            }
        }
    }
    if (sleep) SleepDialog(timer) { sleep = false }
}

@Composable
fun SeekBar(state: PlayerState) {
    val player = LocalUi.current.graph.player
    val position by rememberPosition(state)
    var drag by remember { mutableStateOf<Float?>(null) }
    val duration = state.durationMs.coerceAtLeast(1)
    val shown = drag ?: (position.toFloat() / duration).coerceIn(0f, 1f)
    Slider(shown, { drag = it }, onValueChangeFinished = { drag?.let { player.seekTo((it * duration).toLong()) }; drag = null })
    Row(Modifier.fillMaxWidth()) {
        Text(time((shown * duration).toLong()), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.weight(1f))
        Text(time(state.durationMs), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Controls(state: PlayerState) {
    val player = LocalUi.current.graph.player
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        IconButton({ player.toggleShuffle() }) { Icon(Icons.Rounded.Shuffle, if (state.shuffle) "Aleatorio activado" else "Aleatorio desactivado", tint = if (state.shuffle) on else off) }
        IconButton({ player.previous() }) { Icon(Icons.Rounded.SkipPrevious, "Anterior", Modifier.size(36.dp)) }
        FilledIconButton({ player.toggle() }, Modifier.size(72.dp)) {
            Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (state.playing) "Pausar" else "Reproducir", Modifier.size(40.dp))
        }
        IconButton({ player.next() }) { Icon(Icons.Rounded.SkipNext, "Siguiente", Modifier.size(36.dp)) }
        IconButton({ player.cycleRepeat() }) {
            Icon(
                if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                when (state.repeat) { Player.REPEAT_MODE_ONE -> "Repetir canción"; Player.REPEAT_MODE_ALL -> "Repetir todo"; else -> "Repetir desactivado" },
                tint = if (state.repeat == Player.REPEAT_MODE_OFF) off else on,
            )
        }
    }
}

@Composable
private fun LyricsPane(track: Track, state: PlayerState) {
    val ui = LocalUi.current
    val loaded by rememberLyrics(track)
    val result = loaded ?: return
    val lyrics = result.getOrNull()
    if (lyrics == null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Esta canción no tiene letra")
            TextButton({ ui.nav.navigate("lyrics/${track.id}") }) { Text("Pegar letra") }
        }
        return
    }
    if (lyrics.synced.isEmpty()) {
        Text(lyrics.plain, Modifier.fillMaxSize().verticalScroll(rememberScrollState()), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        return
    }
    val position by rememberPosition(state)
    val current by remember(lyrics) { derivedStateOf { lyrics.lineAt(position) } }
    val list = rememberLazyListState()
    LaunchedEffect(current, lyrics) {
        // No se mueve la letra mientras alguien la está desplazando con el dedo.
        if (current >= 0 && !list.isScrollInProgress) list.animateScrollToItem(current, -list.layoutInfo.viewportSize.height / 3)
    }
    LazyColumn(Modifier.fillMaxSize(), list) {
        itemsIndexed(lyrics.synced) { i, line ->
            Text(
                line.text.ifBlank { "♪" }, Modifier.fillMaxWidth().clickable { ui.graph.player.seekTo(line.timeMs) }.padding(vertical = 10.dp),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge,
                fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                color = if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QueuePane(state: PlayerState) {
    val ui = LocalUi.current
    LazyColumn(Modifier.fillMaxSize(), rememberLazyListState(state.index)) {
        itemsIndexed(state.queue) { i, id ->
            val t = ui.byId[id]
            ListItem(
                { Text(t?.title ?: "No disponible", maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (i == state.index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                Modifier.clickable { ui.graph.player.jumpTo(i) },
                supportingContent = { Text(t?.shownArtist.orEmpty(), maxLines = 1) },
                trailingContent = { IconButton({ ui.graph.player.removeAt(i) }) { Icon(Icons.Rounded.Close, "Quitar de la cola") } },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
        }
    }
}

@Composable
private fun SleepDialog(timer: SleepState, onDismiss: () -> Unit) {
    val ui = LocalUi.current
    var text by remember { mutableStateOf(ui.settings.sleepMinutes.toString()) }
    val minutes = text.toIntOrNull()?.takeIf { it in 1..1440 }
    AlertDialog(
        onDismiss, title = { Text("Temporizador de apagado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { m -> FilterChip(minutes == m, { text = "$m" }, { Text("$m min") }) }
                }
                OutlinedTextField(text, { v -> text = v.filter(Char::isDigit).take(4) }, label = { Text("Minutos") }, singleLine = true, isError = minutes == null,
                    supportingText = { if (minutes == null) Text("Escribe entre 1 y 1440 minutos") })
                TextButton({ ui.graph.sleepTimer.endOfTrack(); onDismiss() }) { Text("Parar al terminar esta canción") }
                if (timer != SleepState.Off) TextButton({ ui.graph.sleepTimer.cancel(); onDismiss() }) { Text("Desactivar temporizador") }
            }
        },
        confirmButton = {
            TextButton({ minutes?.let { m -> ui.graph.sleepTimer.start(m); ui.graph.update { it.copy(sleepMinutes = m) } }; onDismiss() }, enabled = minutes != null) { Text("Iniciar") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
