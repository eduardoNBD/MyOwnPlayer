package com.myownplayer.app

import com.myownplayer.app.data.*
import com.myownplayer.app.metadata.LyricLine
import com.myownplayer.app.metadata.Lyrics
import com.myownplayer.app.metadata.Lrc
import com.myownplayer.app.scan.ScanFilter
import com.myownplayer.app.youtube.YouTubeLink
import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.graphics.luminance

class CoreTest {
    private val root = "/storage/emulated/0"

    @Test fun `filtra por formato carpeta y duracion`() {
        val f = ScanFilter(Settings(formats = setOf(AudioFormat.MP3), excludedFolders = listOf("WhatsApp", "$root/Music/No")))
        assertTrue(f.acceptsPath("$root/Music/x.MP3", root))
        assertFalse(f.acceptsPath("$root/Music/x.flac", root))
        assertFalse(f.acceptsPath("$root/Android/media/whatsapp/Media/x.mp3", root))
        assertFalse(f.acceptsPath("$root/Music/No/sub/x.mp3", root))
        assertTrue(f.acceptsPath("$root/Music/Noche/x.mp3", root))
        assertFalse(f.acceptsPath("$root/.oculta/x.mp3", root))
        assertFalse(f.acceptsDuration(29_999)); assertTrue(f.acceptsDuration(30_000))
    }

    @Test fun `lee LRC con varios tiempos desfase y etiquetas`() {
        val lines = Lrc.parse("[ar:Alguien]\r\n[offset:500]\n[00:12.50][01:00.5]Coro\n[00:05]Uno <00:06.10>dos\ntexto suelto")
        assertEquals(listOf(LyricLine(4500, "Uno dos"), LyricLine(12_000, "Coro"), LyricLine(60_000, "Coro")), lines)
        assertTrue(Lyrics("Hola\n[Coro]\nAdiós").synced.isEmpty())
    }

    @Test fun `LRC conserva los tiempos al guardar y leer`() {
        val lines = listOf(LyricLine(0, "a"), LyricLine(61_230, "b"), LyricLine(3_600_000, "c"))
        assertEquals(lines, Lrc.parse(Lrc.format(lines)))
        val l = Lyrics(Lrc.format(lines))
        assertEquals(0, l.lineAt(100)); assertEquals(1, l.lineAt(70_000))
    }

    @Test fun `autocompleta albumes`() {
        val all = listOf("Canción de amor", "Horizontes", "Mis canciones", "Tierra")
        assertEquals(listOf("Canción de amor", "Mis canciones"), com.myownplayer.app.ui.albumMatches(all, "CANCION"))
        assertEquals(all, com.myownplayer.app.ui.albumMatches(all, "")); assertTrue(com.myownplayer.app.ui.albumMatches(all, "zzz").isEmpty())
    }

    @Test fun `cualquier color elegido se puede leer`() {
        fun ratio(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Float { val x = a.luminance(); val y = b.luminance(); return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f) }
        val steps = listOf(0, 64, 128, 192, 255)
        val colors = steps.flatMap { r -> steps.flatMap { g -> steps.map { b -> androidx.compose.ui.graphics.Color(r, g, b) } } }
        var worstText = 99f; var worstPrimary = 99f
        for (a in colors) for (b in colors) {
            val s = com.myownplayer.app.ui.customScheme(a, b)
            assertTrue("texto $b", ratio(s.onBackground, s.background) >= 4.5f)
            assertTrue("principal $a en $b", ratio(s.primary, s.background) >= 3.4f)
            val over = com.myownplayer.app.ui.customScheme(a, b, overImage = true)
            for (pixel in listOf(androidx.compose.ui.graphics.Color.Black, androidx.compose.ui.graphics.Color.White)) {
                val seen = androidx.compose.ui.graphics.lerp(pixel, b, com.myownplayer.app.ui.BACKDROP_OPACITY)
                worstText = minOf(worstText, ratio(over.onBackground, seen)); worstPrimary = minOf(worstPrimary, ratio(over.primary, seen))
            }
            assertTrue("botón $a", ratio(s.onPrimary, s.primary) >= 4.5f)
            assertTrue("secundario $b", ratio(s.onSurfaceVariant, s.background) >= 2.8f)
        }
        println("sobre imagen: texto $worstText principal $worstPrimary")
        // El peor caso posible: fondo de tono medio y una foto blanca o negra por completo.
        assertTrue("$worstText $worstPrimary", worstText >= 2.8f && worstPrimary >= 2.8f)
    }

    @Test fun `ordena canciones`() {
        fun t(id: Long, title: String, created: Long, modified: Long) = Track(id, "/$id.mp3", title, "", "", durationMs = 10 - id, size = 1, modified = modified, created = created, format = AudioFormat.MP3)
        val list = listOf(t(1, "beta", 30, 5), t(2, "Álamo", 10, 9), t(3, "alazán", 30, 1))
        fun ids(by: SortBy, desc: Boolean) = list.sortedFor(by, desc, java.util.Locale.forLanguageTag("es")).map { it.id }
        assertEquals(listOf(2L, 3L, 1L), ids(SortBy.TITLE, false))
        assertEquals(listOf(1L, 3L, 2L), ids(SortBy.TITLE, true))
        assertEquals("empate por título", listOf(3L, 1L, 2L), ids(SortBy.CREATED, true))
        assertEquals(listOf(2L, 1L, 3L), ids(SortBy.MODIFIED, true))
        assertEquals(listOf(3L, 2L, 1L), ids(SortBy.DURATION, false))
    }

    @Test fun `reconoce enlaces de YouTube`() {
        val id = "dQw4w9WgXcQ"
        listOf("https://youtu.be/$id?si=abc", "https://www.youtube.com/watch?v=$id&t=3", "https://m.youtube.com/watch?app=x&v=$id",
            "Mira esto https://youtube.com/shorts/$id?x=1 !", "https://music.youtube.com/watch?v=$id", id).forEach { assertEquals(it, id, YouTubeLink.videoId(it)) }
        listOf("https://example.com/watch?v=$id", "hola", "https://youtu.be/corto").forEach { assertNull(it, YouTubeLink.videoId(it)) }
    }
}
