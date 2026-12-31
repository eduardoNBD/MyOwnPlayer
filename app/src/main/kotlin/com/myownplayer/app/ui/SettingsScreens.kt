package com.myownplayer.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myownplayer.app.data.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
private fun Section(title: String) = Text(title, Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) = ListItem(
    { Text(title) }, Modifier.clickable { onChange(!checked) },
    supportingContent = subtitle?.let { { Text(it) } }, trailingContent = { Switch(checked, onChange) },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(options: List<T>, selected: (T) -> Boolean, label: (T) -> String, onClick: (T) -> Unit) =
    FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected(o), { onClick(o) }, { Text(label(o)) }) }
    }

@Composable
fun SettingsScreen() {
    val ui = LocalUi.current
    val s = ui.settings
    var adding by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    // Los filtros se aplican una sola vez, al salir de la pantalla.
    val initial = remember { s }
    val latest by rememberUpdatedState(s)
    DisposableEffect(Unit) {
        onDispose {
            fun key(x: Settings) = listOf(x.formats, x.minDurationSec, x.excludedFolders, x.includeHidden)
            if (key(initial) != key(latest)) ui.graph.rescan()
        }
    }
    Page("Ajustes") { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            Section("Tipos de archivo")
            Text("Solo se añaden los formatos marcados.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
            Choices(AudioFormat.entries, { it in s.formats }, { it.label }) { f -> ui.graph.update { it.copy(formats = if (f in it.formats) it.formats - f else it.formats + f) } }

            Section("Duración mínima")
            Text(if (s.minDurationSec == 0) "Sin límite" else "Se omiten audios de menos de ${s.minDurationSec} segundos", Modifier.padding(horizontal = 16.dp))
            Slider(s.minDurationSec / 5f, { v -> ui.graph.update { it.copy(minDurationSec = v.roundToInt() * 5) } }, Modifier.padding(horizontal = 16.dp), valueRange = 0f..24f, steps = 23)

            Section("Carpetas excluidas")
            s.excludedFolders.forEach { f ->
                ListItem({ Text(f) }, trailingContent = {
                    IconButton({ ui.graph.update { it.copy(excludedFolders = it.excludedFolders - f) } }) { Icon(Icons.Rounded.Close, "Dejar de excluir $f") }
                })
            }
            TextButton({ adding = true }, Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Rounded.Add, null); Text("Excluir carpeta") }
            SwitchRow("Incluir carpetas ocultas", s.includeHidden, "Las que empiezan por un punto") { v -> ui.graph.update { it.copy(includeHidden = v) } }

            Section("Compartir")
            ListItem({ Text("Nombre de este teléfono") }, Modifier.clickable { naming = true }, supportingContent = { Text(s.shownDeviceName) })

            Section("Apariencia")
            ListItem({ Text("Colores y diseño") }, Modifier.clickable { ui.nav.navigate("layout") }, supportingContent = { Text("Colores, portada, pestañas, cuadrículas y reproductor") })
            Spacer(Modifier.height(24.dp))
        }
    }
    if (adding) {
        val folders = remember(ui.tracks) { ui.tracks.map { it.folder }.distinct().filter { it !in s.excludedFolders }.sorted() }
        var name by remember { mutableStateOf("") }
        fun add(f: String) { ui.graph.update { it.copy(excludedFolders = (it.excludedFolders + f).distinct()) }; adding = false }
        AlertDialog(
            { adding = false }, title = { Text("Excluir carpeta") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nombre o ruta") }, singleLine = true)
                    folders.forEach { f -> ListItem({ Text(f.substringAfterLast('/')) }, Modifier.clickable { add(f) }, supportingContent = { Text(f) }) }
                }
            },
            confirmButton = { TextButton({ add(name.trim()) }, enabled = name.isNotBlank()) { Text("Excluir") } },
            dismissButton = { TextButton({ adding = false }) { Text("Cancelar") } },
        )
    }
    if (naming) TextDialog("Nombre de este teléfono", s.shownDeviceName, "Guardar", { naming = false }) { n -> ui.graph.update { it.copy(deviceName = n.take(40)) } }
}

private val BACKGROUNDS = listOf(
    "negro" to Color(0xFF000000), "azul noche" to Color(0xFF0D1B2A), "vino" to Color(0xFF2A0F1C), "bosque" to Color(0xFF0F2419),
    "crema" to Color(0xFFFFF6E5), "lavanda" to Color(0xFFF1ECFF), "menta" to Color(0xFFE6F7EF),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Swatches(content: @Composable () -> Unit) =
    FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp)) { content() }

@Composable
private fun Swatch(color: Color, name: String, chosen: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).background(color).clickable(onClick = onClick)
        .border(if (chosen) 4.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
        .semantics { contentDescription = name + if (chosen) ", elegido" else "" },
    Alignment.Center,
) { if (chosen) Icon(Icons.Rounded.Check, null, tint = if (color.luminance() > .4f) Color.Black else Color.White) }

@Composable
private fun PickButton(name: String, current: Int?, chosen: Boolean, onClick: () -> Unit) = FilledTonalIconButton(
    onClick, Modifier.size(48.dp).border(if (chosen) 4.dp else 0.dp, if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape),
    colors = if (chosen && current != null) IconButtonDefaults.filledTonalIconButtonColors(Color(current), if (Color(current).luminance() > .4f) Color.Black else Color.White) else IconButtonDefaults.filledTonalIconButtonColors(),
) { Icon(Icons.Rounded.Colorize, name) }

@Composable
private fun PictureRow(kind: Picture, version: Long, onChange: (Long) -> Unit, preview: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val saved = savePicture(context, kind, uri)
            error = if (saved == null) "No se pudo abrir la imagen" else null
            if (saved != null) onChange(saved)
        }
    }
    Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        preview()
        Column {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(if (version == 0L) "Elegir imagen" else "Cambiar imagen") }
            if (version != 0L) TextButton({ onChange(0) }) { Text("Quitar imagen") }
        }
    }
}

@Composable
fun LayoutScreen() {
    val ui = LocalUi.current
    val s = ui.settings
    Page("Colores y diseño") { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            Section("Tema")
            Choices(ThemeMode.entries, { it == s.themeMode }, { it.label }) { m -> ui.graph.update { it.copy(themeMode = m) } }
            SwitchRow("Usar los colores del teléfono", s.dynamicColor, "Apágalo, o elige un color abajo, para usar los tuyos") { v -> ui.graph.update { it.copy(dynamicColor = v) } }
            var picking by remember { mutableStateOf<String?>(null) }
            val dark = isDark(s)
            val own = !s.dynamicColor
            val accent = s.customAccent?.let { Color(it) } ?: ACCENTS[s.accent.coerceIn(ACCENTS.indices)].second.let { if (dark) it.second else it.first }
            val background = s.customBackground?.let { Color(it) } ?: if (dark) DARK_BACKGROUND else LIGHT_BACKGROUND
            Section("Color principal")
            Swatches {
                ACCENTS.forEachIndexed { i, (name, pair) ->
                    Swatch(if (dark) pair.second else pair.first, "Color $name", own && s.customAccent == null && i == s.accent) { ui.graph.update { it.copy(accent = i, customAccent = null, dynamicColor = false) } }
                }
                PickButton("Elegir color principal", s.customAccent, own && s.customAccent != null) { picking = "accent" }
            }
            Section("Color de fondo")
            Swatches {
                Swatch(if (dark) DARK_BACKGROUND else LIGHT_BACKGROUND, "Fondo del tema", own && s.customBackground == null) { ui.graph.update { it.copy(customBackground = null, dynamicColor = false) } }
                BACKGROUNDS.forEach { (name, c) -> Swatch(c, "Fondo $name", own && s.customBackground == c.toArgb()) { ui.graph.update { it.copy(customBackground = c.toArgb(), dynamicColor = false) } } }
                PickButton("Elegir color de fondo", s.customBackground, own && s.customBackground != null && BACKGROUNDS.none { it.second.toArgb() == s.customBackground }) { picking = "background" }
            }
            when (picking) {
                "accent" -> ColorDialog("Color principal", accent, { customScheme(it, background, s.backgroundImage != 0L) }, { picking = null }) { c -> ui.graph.update { it.copy(customAccent = c, dynamicColor = false) } }
                "background" -> ColorDialog("Color de fondo", background, { customScheme(accent, it, s.backgroundImage != 0L) }, { picking = null }) { c -> ui.graph.update { it.copy(customBackground = c, dynamicColor = false) } }
            }

            Section("Imagen de fondo")
            Text("Se ve detrás del color de fondo, que queda un poco transparente.", Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), style = MaterialTheme.typography.bodyMedium)
            PictureRow(Picture.BACKGROUND, s.backgroundImage, { v -> ui.graph.update { it.copy(backgroundImage = v) } }) {
                Box(Modifier.size(66.dp, 110.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
                    Icon(Icons.Rounded.Wallpaper, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.backgroundImage != 0L) AsyncImage(Picture.BACKGROUND.file(LocalContext.current, s.backgroundImage), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }

            Section("Canciones sin portada")
            PictureRow(Picture.COVER, s.defaultCover, { v -> ui.graph.update { it.copy(defaultCover = v) } }) { Cover(null, Modifier.size(88.dp)) }

            Section("Reproductor")
            Choices(PlayerStyle.entries, { it == s.playerStyle }, { it.label }) { p -> ui.graph.update { it.copy(playerStyle = p) } }

            Section("Pestañas")
            Text("Elige cuáles se ven, en qué orden y si usan cuadrícula.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
            val tabs = s.allTabs
            tabs.forEachIndexed { i, t ->
                fun move(to: Int) = ui.graph.update { it.copy(tabs = it.allTabs.toMutableList().apply { add(to, removeAt(i)) }) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(t.visible, { v -> ui.graph.update { it.copy(tabs = it.allTabs.map { c -> if (c.tab == t.tab) c.copy(visible = v) else c }) } },
                        Modifier.semantics { contentDescription = "Mostrar ${t.tab.label}" }, enabled = !t.visible || tabs.count { it.visible } > 1)
                    Text(t.tab.label, Modifier.weight(1f))
                    if (t.tab.canGrid) {
                        val grid = t.tab in s.gridTabs
                        IconButton({ ui.graph.update { it.copy(gridTabs = if (grid) it.gridTabs - t.tab else it.gridTabs + t.tab) } }) {
                            Icon(if (grid) Icons.Rounded.GridView else Icons.Rounded.ViewList, if (grid) "${t.tab.label}: cuadrícula" else "${t.tab.label}: lista")
                        }
                    }
                    IconButton({ move(i - 1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Subir ${t.tab.label}") }
                    IconButton({ move(i + 1) }, enabled = i < tabs.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "Bajar ${t.tab.label}") }
                }
            }

            Section("Columnas de la cuadrícula")
            Choices(listOf(2, 3, 4), { it == s.gridColumns }, { "$it" }) { n -> ui.graph.update { it.copy(gridColumns = n) } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun EqualizerScreen() {
    val ui = LocalUi.current
    val s = ui.settings
    val info by ui.graph.effects.info.collectAsStateWithLifecycle()
    Page("Ecualizador") { padding ->
        val eq = info
        if (eq == null) { Empty("Reproduce una canción para usar el ecualizador. Si ya hay música sonando, este teléfono no lo admite.", Modifier.padding(padding)); return@Page }
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            SwitchRow("Activar ecualizador", s.eqEnabled) { v -> ui.graph.update { it.copy(eqEnabled = v) } }
            val levels = eq.bandsHz.indices.map { s.eqBands.getOrNull(it) ?: 0 }
            Section("Perfiles")
            Choices(listOf("Plano" to eq.bandsHz.map { 0 }) + eq.presets, { it.second == levels }, { it.first }) { p -> ui.graph.update { it.copy(eqBands = p.second, eqEnabled = true) } }
            Section("Bandas")
            eq.bandsHz.forEachIndexed { i, hz ->
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (hz >= 1000) "%.1f kHz".format(hz / 1000f) else "$hz Hz", Modifier.width(72.dp))
                    Slider(levels[i].toFloat(), { v -> ui.graph.update { it.copy(eqBands = levels.toMutableList().apply { set(i, v.roundToInt()) }) } },
                        Modifier.weight(1f), enabled = s.eqEnabled, valueRange = eq.minLevel.toFloat()..eq.maxLevel.toFloat())
                    Text("%+.0f dB".format(levels[i] / 100f), Modifier.width(56.dp).padding(start = 8.dp))
                }
            }
            if (eq.hasBass) {
                Section("Refuerzo de graves")
                Slider(s.bass.toFloat(), { v -> ui.graph.update { it.copy(bass = v.roundToInt()) } }, Modifier.padding(horizontal = 16.dp), enabled = s.eqEnabled, valueRange = 0f..1000f)
            }
        }
    }
}
