package com.myownplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp

/** Acepta "#RRGGBB" o "RRGGBB". */
fun parseHex(text: String): Int? =
    text.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or (0xFF shl 24) }

/** Tono (0–360), intensidad y brillo (0–1). */
fun hsv(argb: Int): FloatArray {
    val (r, g, b) = listOf(16, 8, 0).map { (argb shr it and 0xFF) / 255f }
    val max = maxOf(r, g, b)
    val d = max - minOf(r, g, b)
    val hue = when { d == 0f -> 0f; max == r -> 60 * ((g - b) / d); max == g -> 60 * ((b - r) / d + 2); else -> 60 * ((r - g) / d + 4) }
    return floatArrayOf((hue + 360) % 360, if (max == 0f) 0f else d / max, max)
}

@Composable
fun ColorDialog(title: String, initial: Color, preview: (Color) -> ColorScheme, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val start = remember { hsv(initial.toArgb()) }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    val color = Color.hsv(hue.coerceIn(0f, 360f), saturation, value)
    fun hex() = "#%06X".format(Color.hsv(hue.coerceIn(0f, 360f), saturation, value).toArgb() and 0xFFFFFF)
    var text by remember { mutableStateOf(hex()) }

    @Composable fun slider(label: String, v: Float, max: Float, colors: List<Color>, change: (Float) -> Unit) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(8.dp)).background(Brush.horizontalGradient(colors)))
            Slider(v, { change(it); text = hex() }, valueRange = 0f..max, colors = SliderDefaults.colors(activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent, thumbColor = MaterialTheme.colorScheme.onSurface))
        }
    }
    AlertDialog(
        onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                val p = preview(color)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.background).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Así se verá", color = p.onBackground)
                        Text("Artista", color = p.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Box(Modifier.clip(RoundedCornerShape(50)).background(p.primary).padding(16.dp, 8.dp)) { Text("Botón", color = p.onPrimary) }
                }
                Spacer(Modifier.height(8.dp))
                slider("Color", hue, 360f, (0..6).map { Color.hsv(it * 60f, 1f, 1f) }) { hue = it }
                slider("Intensidad", saturation, 1f, listOf(Color.hsv(hue, 0f, value), Color.hsv(hue, 1f, value))) { saturation = it }
                slider("Brillo", value, 1f, listOf(Color.Black, Color.hsv(hue, saturation, 1f))) { value = it }
                OutlinedTextField(text, { t ->
                    text = t.take(7)
                    parseHex(text)?.let { c -> val h = hsv(c); hue = h[0]; saturation = h[1]; value = h[2] }
                }, label = { Text("Código") }, singleLine = true, isError = parseHex(text) == null)
            }
        },
        confirmButton = { TextButton({ onPick(color.toArgb()); onDismiss() }) { Text("Usar") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
