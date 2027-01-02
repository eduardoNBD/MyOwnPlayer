package com.myownplayer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myownplayer.app.share.Peer
import com.myownplayer.app.share.ShareState
import com.myownplayer.app.share.transferring

private fun size(bytes: Long) = if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1e6) else "${bytes / 1000} KB"

@Composable
private fun Centered(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally, content)

@Composable
private fun Code(code: String) = Text(code, style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)

/** Al salir se cierra todo, salvo una transferencia en marcha (la sigue la notificación) o un giro de pantalla. */
@Composable
private fun StopOnLeave() {
    val share = LocalUi.current.graph.share
    val rotating = rememberRotating()
    DisposableEffect(Unit) {
        onDispose { if (!share.state.value.transferring && !rotating()) share.stop() }
    }
}

@Composable
fun SendScreen() {
    val ui = LocalUi.current
    val share = ui.graph.share
    val state by share.state.collectAsStateWithLifecycle()
    val peers by share.peers.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf("") }
    val tracks = ui.graph.toShare
    KeepScreenOn()
    StopOnLeave()
    val idle = state == ShareState.Idle
    DisposableEffect(idle) { if (idle) share.startDiscovery(); onDispose { share.stopDiscovery() } }
    fun send(peer: Peer) = share.send(peer, ui.settings.shownDeviceName) { ui.graph.outgoing(tracks) }

    Page("Enviar ${songs(tracks.size)}") { padding ->
        Box(Modifier.padding(padding)) {
            if (state != ShareState.Idle) { TransferStatus(state) { share.stop() }; return@Box }
            if (tracks.isEmpty()) { Empty("Elige canciones para enviar"); return@Box }
            LazyColumn(Modifier.fillMaxSize().form()) {
                item {
                    Text("En el otro dispositivo abre MyOwnPlayer y toca «Recibir música». Los dos deben estar en la misma red Wi-Fi.", Modifier.padding(16.dp))
                    if (peers.isEmpty()) Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Text("Buscando dispositivos…") }
                }
                if (peers.any { it.repeated }) item {
                    Card(Modifier.padding(16.dp, 8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
                        Text("Hay más de un dispositivo con el mismo nombre. Elige el que tenga la dirección que muestra la pantalla del otro. Antes de enviar, compararás un código.", Modifier.padding(16.dp))
                    }
                }
                items(peers) { p ->
                    ListItem(
                        { Text(p.name) }, Modifier.clickable { send(p) }, leadingContent = { Icon(Icons.Rounded.Devices, null) },
                        supportingContent = if (p.repeated) ({ Text("${p.address.hostAddress}:${p.port}") }) else null,
                    )
                }
                item {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                        Text("¿No aparece? Escribe la dirección que muestra el otro dispositivo.", style = MaterialTheme.typography.bodyMedium)
                        val peer = remember(address) { share.parseAddress(address) }
                        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), placeholder = { Text("192.168.1.20:41234") }, singleLine = true)
                        Button({ peer?.let(::send) }, enabled = peer != null) { Text("Conectar") }
                    }
                }
            }
        }
    }
}

@Composable
fun ReceiveScreen() {
    val ui = LocalUi.current
    val share = ui.graph.share
    val state by share.state.collectAsStateWithLifecycle()
    KeepScreenOn()
    StopOnLeave()
    val rotating = rememberRotating()
    // Solo se escucha con la pantalla a la vista: en segundo plano no queda ningún puerto abierto esperando.
    WhileVisible(
        { if (share.state.value == ShareState.Idle) share.startReceiving(ui.settings.shownDeviceName) },
        { if (share.state.value is ShareState.Waiting && !rotating()) share.stop() },
    )
    Page("Recibir música") { padding ->
        Box(Modifier.padding(padding)) {
            when (val s = state) {
                is ShareState.Waiting -> Centered {
                    CircularProgressIndicator()
                    Text("Esperando a otro dispositivo", style = MaterialTheme.typography.titleLarge)
                    Text("Este dispositivo aparece como «${ui.settings.shownDeviceName}»")
                    Text("Dirección: ${s.address}", style = MaterialTheme.typography.bodyMedium)
                }
                is ShareState.Confirm -> Column(Modifier.fillMaxSize().form().padding(16.dp), Arrangement.spacedBy(12.dp)) {
                    Text("«${s.offer.sender}» quiere enviarte ${songs(s.offer.files.size)} (${size(s.offer.files.sumOf { it.size })})", style = MaterialTheme.typography.titleLarge)
                    Text("Acepta solo si conoces a quien envía y su dispositivo muestra este mismo código:")
                    Code(s.code)
                    LazyColumn(Modifier.weight(1f)) {
                        items(s.offer.files) { f -> ListItem({ Text(f.name) }, supportingContent = { Text(size(f.size)) }, leadingContent = { Icon(Icons.Rounded.MusicNote, null) }) }
                    }
                    Text("Cada archivo se analizará antes de guardarse. Lo que no sea música se eliminará.", style = MaterialTheme.typography.bodySmall)
                    if (s.accepted) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text("Esperando a quien envía…", Modifier.weight(1f))
                        OutlinedButton({ share.stop(); ui.nav.popBackStack() }) { Text("Cancelar") }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton({ share.answer(false) }, Modifier.weight(1f)) { Text("Rechazar") }
                        Button({ share.answer(true) }, Modifier.weight(1f)) { Text("Aceptar") }
                    }
                }
                else -> TransferStatus(s) { share.startReceiving(ui.settings.shownDeviceName) }
            }
        }
    }
}

@Composable
private fun TransferStatus(state: ShareState, again: () -> Unit) {
    val ui = LocalUi.current
    var leaving by remember { mutableStateOf(false) }
    OnBack(state.transferring) { leaving = true }
    fun cancel() { ui.graph.share.stop(); ui.nav.popBackStack() }
    @Composable fun CancelButton() = OutlinedButton({ if (state is ShareState.Progressing || state is ShareState.Reconnecting) leaving = true else cancel() }) { Icon(Icons.Rounded.Close, null); Text("Cancelar") }
    if (leaving && state.transferring) AlertDialog(
        { leaving = false }, title = { Text("¿Cancelar la transferencia?") }, text = { Text("Las canciones que ya terminaron se conservan.") },
        confirmButton = { TextButton({ leaving = false; cancel() }) { Text("Cancelar transferencia") } },
        dismissButton = { TextButton({ leaving = false }) { Text("Continuar") } },
    )
    when (state) {
        is ShareState.Connecting -> Centered { CircularProgressIndicator(); Text("Conectando con ${state.name}…"); CancelButton() }
        is ShareState.AwaitingReply -> if (state.check) Centered {
            Text("¿El otro dispositivo muestra este mismo código?", style = MaterialTheme.typography.titleLarge)
            Code(state.code)
            Text("Hay más de un dispositivo con ese nombre. Las canciones no se envían hasta que lo confirmes.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ ui.graph.share.codeMatches(false) }) { Text("No coincide") }
                Button({ ui.graph.share.codeMatches(true) }) { Text("Sí, coincide") }
            }
        } else Centered { Text("Comprueba que el otro dispositivo muestra este código y acepta el envío:"); Code(state.code); CircularProgressIndicator(); CancelButton() }
        is ShareState.Progressing -> Centered {
            Text("Canción ${state.index + 1} de ${state.total}", style = MaterialTheme.typography.titleLarge)
            Text(state.name)
            LinearProgressIndicator({ state.fraction }, Modifier.form().fillMaxWidth())
            val left = state.total - state.index - 1
            Text((if (left == 0) "Es la última" else if (left == 1) "Falta 1 canción más" else "Faltan $left canciones más") + " · ${size(state.totalBytes - state.doneBytes)} restantes")
            if (!DESKTOP) Text("Puedes usar otras apps: el progreso sigue en la notificación.", style = MaterialTheme.typography.bodySmall)
            CancelButton()
        }
        is ShareState.Reconnecting -> Centered {
            CircularProgressIndicator()
            Text("Se cortó la conexión", style = MaterialTheme.typography.titleLarge)
            Text("Reintentando. Van ${state.completed} de ${state.total} canciones y seguirá donde quedó. Mantén la app abierta en ambos dispositivos.")
            CancelButton()
        }
        is ShareState.Failed -> Centered { Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error); Text(state.message); Button(again) { Text("Reintentar") } }
        is ShareState.Done -> Column(Modifier.fillMaxSize().form().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            val blocked = state.results.filterNot { it.ok }
            val good = state.results.filter { it.ok }.groupingBy { it.message }.eachCount().toList().sortedByDescending { it.second }
            Text(if (blocked.isEmpty()) "Transferencia completa" else "Transferencia terminada con avisos", style = MaterialTheme.typography.titleLarge)
            if (blocked.isNotEmpty()) Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
                Text(
                    if (state.received) "Archivos de «${state.from}» que no se guardaron: ${blocked.size}. Los que no superaron el análisis se eliminaron."
                    else "Archivos que no se guardaron en el otro dispositivo: ${blocked.size}", Modifier.padding(16.dp),
                )
            }
            LazyColumn(Modifier.weight(1f)) {
                items(good) { (message, count) ->
                    ListItem({ Text(songs(count)) }, supportingContent = { Text(message) }, leadingContent = { Icon(Icons.Rounded.CheckCircle, "Correcto", tint = MaterialTheme.colorScheme.primary) })
                }
                items(blocked) { r ->
                    ListItem({ Text(r.name) }, supportingContent = { Text(r.message) }, leadingContent = { Icon(Icons.Rounded.Block, "No se guardó", tint = MaterialTheme.colorScheme.error) })
                }
            }
            Button({ ui.nav.popBackStack() }, Modifier.fillMaxWidth()) { Text("Listo") }
        }
        else -> Unit
    }
}
