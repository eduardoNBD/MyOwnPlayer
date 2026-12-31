package com.myownplayer.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.ThemeMode

/** Acentos con tono para fondo claro y para fondo oscuro. */
val ACCENTS = listOf(
    "Violeta" to (Color(0xFF5B43B5) to Color(0xFFC9BEFF)),
    "Azul" to (Color(0xFF1F5FA8) to Color(0xFFA6C8FF)),
    "Verde" to (Color(0xFF1E6B45) to Color(0xFF8FD8AC)),
    "Naranja" to (Color(0xFF994700) to Color(0xFFFFB787)),
    "Rosa" to (Color(0xFFA1305F) to Color(0xFFFFB0C9)),
    "Rojo" to (Color(0xFFB3261E) to Color(0xFFFFB4AB)),
    "Turquesa" to (Color(0xFF006A6A) to Color(0xFF80D5D4)),
    "Dorado" to (Color(0xFF775A00) to Color(0xFFEBC248)),
)

private fun contrast(a: Color, b: Color): Float {
    val (x, y) = a.luminance() to b.luminance()
    return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
}

private fun readableOn(c: Color) = if (contrast(c, Color.White) >= contrast(c, Color.Black)) Color.White else Color.Black

/** Acerca el color a blanco o negro lo justo para que siempre se lea sobre el fondo. */
private fun Color.legibleOn(target: Color, backgrounds: List<Color>): Color {
    var t = 0f
    while (t < 1f) { val c = lerp(this, target, t); if (backgrounds.all { contrast(c, it) >= 3.5f }) return c; t += .05f }
    return target
}

/** Opacidad del color de fondo cuando hay una imagen detrás. */
const val BACKDROP_OPACITY = .8f

/** Esquema completo a partir de un color principal y un fondo cualesquiera. */
fun customScheme(accent: Color, background: Color, overImage: Boolean = false): ColorScheme {
    val on = readableOn(background)
    // Lo que asoma de la imagen puede aclarar u oscurecer el fondo: se cuenta con los dos extremos.
    val primary = if (overImage) accent.legibleOn(on, listOf(background, lerp(Color.White, background, BACKDROP_OPACITY), lerp(Color.Black, background, BACKDROP_OPACITY)))
    else accent.legibleOn(on, listOf(background))
    fun surface(t: Float) = lerp(background, on, t)
    val container = lerp(background, primary, .28f)
    val soft = lerp(background, primary, .2f)
    val base = if (on == Color.White) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary, onPrimary = readableOn(primary), primaryContainer = container, onPrimaryContainer = readableOn(container),
        secondary = primary, onSecondary = readableOn(primary), secondaryContainer = soft, onSecondaryContainer = readableOn(soft),
        tertiary = primary, onTertiary = readableOn(primary), surfaceTint = primary,
        background = background, onBackground = on, surface = background, onSurface = on,
        surfaceVariant = surface(.1f), onSurfaceVariant = surface(.72f), outline = surface(.5f), outlineVariant = surface(.2f),
        surfaceDim = surface(.03f), surfaceBright = surface(.08f), surfaceContainerLowest = background, surfaceContainerLow = surface(.04f),
        surfaceContainer = surface(.06f), surfaceContainerHigh = surface(.09f), surfaceContainerHighest = surface(.12f),
    )
}

val LIGHT_BACKGROUND = Color(0xFFFDFBFF)
val DARK_BACKGROUND = Color(0xFF121216)

/** El fondo elegido manda sobre claro u oscuro: con uno oscuro, los textos pasan a claros. */
@Composable
fun isDark(settings: Settings): Boolean {
    val custom = settings.customBackground?.takeIf { !settings.dynamicColor }
    if (custom != null) return readableOn(Color(custom)) == Color.White
    return when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}

@Composable
fun AppTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark = isDark(settings)
    val context = LocalContext.current
    val colors = if (settings.dynamicColor) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
    else remember(dark, settings.accent, settings.customAccent, settings.customBackground, settings.backgroundImage != 0L) {
        val preset = ACCENTS[settings.accent.coerceIn(ACCENTS.indices)].second
        customScheme(
            settings.customAccent?.let { Color(it) } ?: if (dark) preset.second else preset.first,
            settings.customBackground?.let { Color(it) } ?: if (dark) DARK_BACKGROUND else LIGHT_BACKGROUND,
            settings.backgroundImage != 0L,
        )
    }
    val view = LocalView.current
    LaunchedEffect(dark) {
        (view.context as? android.app.Activity)?.window?.let {
            WindowCompat.getInsetsController(it, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    MaterialTheme(colorScheme = colors, content = content)
}
