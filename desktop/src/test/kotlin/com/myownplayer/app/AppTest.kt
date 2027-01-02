package com.myownplayer.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.myownplayer.app.data.*
import com.myownplayer.app.metadata.tags.AudioTags
import com.myownplayer.app.metadata.tags.CoverChange
import com.myownplayer.app.share.*
import com.myownplayer.app.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

object NoDiscovery : Discovery {
    override fun register(name: String, port: Int) = Unit
    override fun unregister() = Unit
    override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) = Unit
    override fun stop() = Unit
}

class AppTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun bytes(name: String) = AppTest::class.java.classLoader.getResourceAsStream(if (name.endsWith(".png")) name else "audio/$name")!!.readBytes()
    private val main = newSingleThreadContext("principal")
    private val outs = java.util.concurrent.CopyOnWriteArrayList<FakeOut>()
    private fun graph(name: String) = File(tmp.root, name).let { h -> AppGraph(File(h, ".datos"), h, File(h, "Música"), { FakeOut(5).also(outs::add) }, NoDiscovery, main) }
    private suspend fun until(text: String, ms: Long = 15_000, test: suspend () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!test()) { assertTrue(text, System.nanoTime() < end); delay(20) } }

    private fun songs(home: String, vararg names: String) = names.mapIndexed { i, n ->
        File(tmp.root, "$home/$n").apply { parentFile.mkdirs(); AudioTags.write(File(tmp.root, "o${n.substringAfterLast('.')}.${n.substringAfterLast('.')}").apply { writeBytes(bytes("a.$extension")) }, this, mapOf("TITLE" to nameWithoutExtension, "ARTIST" to "Grupo ${i % 3}", "ALBUM" to "Disco ${i % 4}")) }
    }

    @Test fun `busca en la carpeta personal, pero no en lo oculto ni en programas`() = runBlocking {
        val system = when (Os.current) { Os.WINDOWS -> "AppData"; Os.MAC -> "Library"; Os.LINUX -> "snap" }
        songs("casa", "Música/Uno.mp3", "Descargas/Dos.flac", ".oculta/No.mp3", "proyecto/node_modules/x/No.mp3", "$system/algo/No.ogg", "Tres ñ.ogg")
        val g = graph("casa")
        g.settings.updateData { it.copy(minDurationSec = 0) }
        g.scanner.scan(g.settings.data.first())
        val t = g.dao.tracks().first()
        assertEquals(listOf("Dos", "Tres ñ", "Uno"), t.map { it.title }.sorted())
        assertTrue(t.all { it.created > 1_600_000_000_000 && '\\' !in it.path && it.durationMs > 2800 })
        // Favoritos y listas sobreviven a otra búsqueda y a que el archivo falte un rato.
        g.dao.toggleFavorite(t[0].id); g.dao.addToPlaylist(g.dao.insert(Playlist(name = "L")), t.map { it.id })
        val f = t[0].file; val away = File(tmp.root, "fuera"); f.renameTo(away)
        g.scanner.scan(g.settings.data.first()); assertEquals(2, g.dao.tracks().first().size)
        away.renameTo(f); g.scanner.scan(g.settings.data.first())
        assertTrue(g.dao.track(t[0].id)!!.let { it.visible && it.favorite }); assertEquals(3, g.dao.playlistItems().first().size)
        // Excluir por ruta y por nombre.
        g.scanner.scan(g.settings.updateData { it.copy(excludedFolders = listOf(File(tmp.root, "casa/Descargas").unixPath, "música")) })
        assertEquals(listOf("Tres ñ"), g.dao.tracks().first().map { it.title })
        g.close()
    }

    @Test fun `reproduce la cola, recuerda dónde quedó y para al terminar`() = runBlocking {
        songs("r", "Música/A.mp3", "Música/B.ogg", "Música/C.flac")
        var g = graph("r")
        g.settings.updateData { it.copy(minDurationSec = 0) }
        g.scanner.scan(g.settings.data.first())
        val t = g.dao.tracks().first()
        withContext(main) { g.player.play(t, 0) }
        until("pasa a la segunda") { g.player.state.value.index == 1 }
        withContext(main) { g.sleepTimer.endOfTrack() }
        until("se detiene") { !g.player.state.value.playing }
        assertEquals(2, g.player.state.value.index); assertEquals(com.myownplayer.app.playback.SleepState.Off, g.sleepTimer.state.value)
        withContext(main) { g.player.seekTo(1500) }
        until("salta") { g.player.positionMs == 1500L }
        g.close()
        g = graph("r")
        withContext(main) { g.player.restore(g.settings.data.first()) }
        until("restaura") { g.player.state.value.let { it.trackId == t[2].id && it.durationMs > 0 && !it.playing } && g.player.positionMs == 1500L }
        // Un archivo borrado se salta.
        t[0].file.delete()
        withContext(main) { g.player.play(t, 0) }
        until("salta el que falta") { g.player.state.value.index == 1 && g.player.positionMs > 200 }
        assertTrue(g.player.error.value!!.contains("No se encontró"))
        g.close()
    }

    @Test fun `dos PC se envían música`() = runBlocking {
        songs("emisor", "Música/Uno.mp3", "Música/Dos.m4a", "Música/Tres.wav", "Música/Cuatro.opus")
        File(tmp.root, "emisor/Música/Trampa.mp3").writeBytes(ByteArray(40_000) { (it * 7).toByte() })
        val a = graph("emisor"); val b = graph("receptor")
        for (g in listOf(a, b)) g.settings.updateData { it.copy(minDurationSec = 0) }
        a.scanner.scan(a.settings.data.first())
        b.share.startReceiving("PC de prueba")
        until("espera") { b.share.state.value is ShareState.Waiting }
        val port = (b.share.state.value as ShareState.Waiting).address.substringAfterLast(':').toInt()
        suspend fun send() {
            a.share.send(Peer("b", java.net.InetAddress.getLoopbackAddress(), port), "Emisor") { a.outgoing(a.dao.allTracks()) }
            until("pregunta ${a.share.state.value}") { b.share.state.value is ShareState.Confirm && a.share.state.value is ShareState.AwaitingReply }
            assertEquals((a.share.state.value as ShareState.AwaitingReply).code, (b.share.state.value as ShareState.Confirm).code)
            b.share.answer(true)
            until("termina") { a.share.state.value is ShareState.Done && b.share.state.value is ShareState.Done }
        }
        send()
        val r = (b.share.state.value as ShareState.Done).results
        assertEquals("$r", 4, r.count { it.ok }); assertTrue(r.single { !it.ok }.name.startsWith("Trampa"))
        val got = b.dao.tracks().first()
        assertEquals(listOf("Cuatro", "Dos", "Tres", "Uno"), got.map { it.title }.sorted())
        for (t in got) assertArrayEquals(t.title, File(tmp.root, "emisor/Música/${t.file.name}").readBytes(), t.file.readBytes())
        a.close(); b.close()
    }

    /** Dibuja las pantallas en memoria. Con -Pcapturas=CARPETA además las guarda. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `todas las pantallas se dibujan`() {
        val names = listOf("Amanecer", "Avenida 9", "Costa sin nombre", "Faro", "Gravedad cero", "Marea alta", "Pan caliente", "Perihelio", "Ventana", "Órbita", "Último tren", "Zarpar")
        val files = songs("ui", *names.map { "Música/$it.mp3" }.toTypedArray())
        files.take(5).forEachIndexed { i, f ->
            val img = java.awt.image.BufferedImage(300, 300, 1).apply { createGraphics().run { color = java.awt.Color.getHSBColor(i / 5f, .6f, .8f); fillRect(0, 0, 300, 300); color = java.awt.Color.WHITE; fillOval(90, 90, 120, 120) } }
            val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, "png", it) }.toByteArray()
            val t = File(tmp.root, "t.mp3"); AudioTags.write(f, t, mapOf("LYRICS" to (0..20).joinToString("\n") { "[00:%02d.00]Línea %d de la canción".format(it / 2, it) }), CoverChange(png, "image/png")); t.copyTo(f, true)
        }
        val g = File(tmp.root, "ui").let { h -> AppGraph(File(h, ".datos"), h, File(h, "Música"), { FakeOut(1).also(outs::add) }, NoDiscovery, Dispatchers.Main) }
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(coil3.PlatformContext.INSTANCE).components { add(CoverKeyer()); add(CoverFetcher.Factory(g.tags)) }.build())
        runBlocking { g.settings.updateData { it.copy(minDurationSec = 0, themeMode = ThemeMode.DARK, deviceName = "PC de prueba") }; g.scanner.scan(g.settings.data.first()) }
        val tracks = runBlocking { g.dao.tracks().first() }
        var ui: Ui? = null
        val out = System.getProperty("capturas").orEmpty()
        javax.swing.SwingUtilities.invokeAndWait {}
        fun <T> edt(action: () -> T): T { var r: Result<T>? = null; javax.swing.SwingUtilities.invokeAndWait { r = runCatching(action) }; return r!!.getOrThrow() }
        val scene = edt { ImageComposeScene(1180, 760, Density(1f), Dispatchers.Main) { DesktopRoot(g, Shortcuts(), { ui = it }) } }
        var at = 0L
        fun shot(name: String): Int {
            var image = edt { scene.render(at) }
            repeat(45) { Thread.sleep(16); at += 16_000_000; image = edt { scene.render(at) } }
            if (out.isNotEmpty()) File(out).apply { mkdirs() }.resolve("$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            val p = image.peekPixels()!!
            return (0 until 1180 step 9).flatMap { x -> (0 until 760 step 9).map { y -> p.getColor(x, y) } }.toSet().size
        }
        try {
            assertTrue(shot("canciones-sin-reproducir") > 20)
            edt { g.player.play(tracks, 0) }
            assertTrue(shot("canciones") > 20)
            for ((tab, n) in listOf(Tab.ALBUMS to "albumes", Tab.ARTISTS to "artistas", Tab.FOLDERS to "carpetas", Tab.PLAYLISTS to "listas", Tab.FAVORITES to "favoritos")) { edt { ui!!.tab = tab }; assertTrue(n, shot(n) > 10) }
            val id = tracks[0].id
            for ((route, n) in listOf("player" to "reproductor", "detail/album/Disco%200" to "album", "lyrics/$id" to "letra", "sync/$id" to "sincronizar", "edit/$id" to "editar", "equalizer" to "ecualizador", "settings" to "ajustes", "layout" to "diseno", "receive" to "recibir")) {
                edt { ui!!.nav.navigate(route) }; assertTrue(n, shot(n) > 10); edt { ui!!.nav.popBackStack() }
            }
            edt { ui!!.share(tracks.take(3)) }; assertTrue(shot("enviar") > 10); edt { ui!!.nav.popBackStack(); ui!!.tab = Tab.SONGS }
            edt { g.update { it.copy(themeMode = ThemeMode.LIGHT, accent = 2) } }; assertTrue(shot("claro") > 20)
            val picture = runBlocking { savePicture(g.filesDir, Picture.BACKGROUND, PickedImage(File(tmp.root, "foto.png").apply { writeBytes(bytes("icono.png")) })) }
            assertNotNull(picture)
            edt { g.update { it.copy(backgroundImage = picture!!, themeMode = ThemeMode.DARK) } }; assertTrue(shot("imagen-de-fondo") > 20)
        } finally { edt { scene.close() }; g.close() }
    }
}
