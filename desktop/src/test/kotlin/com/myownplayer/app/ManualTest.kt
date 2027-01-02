package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.metadata.tags.AudioTags
import com.myownplayer.app.share.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/** Con la música real o con un teléfono: solo corren si se piden con -Pmanual. */
class ManualTest {
    @get:Rule val tmp = TemporaryFolder()
    private val mode = System.getProperty("manual").orEmpty()
    private val main = newSingleThreadContext("principal")
    private suspend fun until(text: String, ms: Long = 60_000, test: () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!test()) { assertTrue(text, System.nanoTime() < end); delay(20) } }

    /** Solo lee la música de quien la ejecuta; los datos de la app van a una carpeta temporal. */
    @Test fun biblioteca() = runBlocking {
        assumeTrue(mode == "biblioteca")
        val g = AppGraph(tmp.newFolder(), openOut = { FakeOut() }, discovery = NoDiscovery, main = main)
        val t0 = System.nanoTime()
        g.scanner.scan(g.settings.data.first())
        val t1 = System.nanoTime()
        g.scanner.scan(g.settings.data.first())
        println("primera búsqueda ${(t1 - t0) / 1_000_000} ms, segunda ${(System.nanoTime() - t1) / 1_000_000} ms")
        val all = g.dao.tracks().first()
        println("${all.size} canciones; sin duración: ${all.count { it.durationMs <= 0 }}; formatos: ${all.groupingBy { it.path.substringAfterLast('.').lowercase() }.eachCount()}")
        val bad = AtomicInteger()
        withContext(Dispatchers.IO.limitedParallelism(4)) { all.map { t -> async { val r = FfmpegCheck.inspect(t.file, t.file.name); if (r is Inspection.Blocked && bad.incrementAndGet() <= 10) println("rechazada: ${t.file.name}: ${r.reason}") } }.awaitAll() }
        println("rechazadas: $bad; total ${(System.nanoTime() - t0) / 1_000_000} ms")
        g.close()
    }

    /** El altavoz de verdad, en silencio. */
    @Test fun altavoz() {
        assumeTrue(mode == "altavoz")
        val song = File(tmp.root, "a.mp3").apply { writeBytes(ManualTest::class.java.classLoader.getResourceAsStream("audio/a.mp3")!!.readBytes()) }
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mute = com.myownplayer.app.playback.Equalizer(48_000).apply { set(emptyList(), 0, 0f) }
        val e = com.myownplayer.app.playback.Engine(mute, onAdvance = { log += "sigue" }, onEnd = { log += "fin" }, onError = { _, m, _ -> log += m })
        val t = System.nanoTime()
        e.play(song, 0, false); e.next = song
        Thread.sleep(1500); println("a los 1500 ms va por ${e.positionMs}")
        e.pause(true); Thread.sleep(300); val p = e.positionMs; Thread.sleep(300); println("en pausa avanza ${e.positionMs - p}"); e.pause(false)
        while ("sigue" !in log && log.isEmpty()) Thread.sleep(5)
        println("cambia a los ${(System.nanoTime() - t) / 1_000_000} ms, posición ${e.positionMs}"); e.next = null
        while ("fin" !in log && System.nanoTime() - t < 15_000_000_000) Thread.sleep(5)
        println("$log a los ${(System.nanoTime() - t) / 1_000_000} ms")
        assertEquals(listOf("sigue", "fin"), log)
    }

    /** Recorre toda la biblioteca real dibujando cada portada y vigila la memoria. */
    @OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun memoria() {
        assumeTrue(mode == "memoria")
        val g = AppGraph(tmp.newFolder(), openOut = { FakeOut(1000) }, discovery = NoDiscovery, main = Dispatchers.Main)
        coil3.SingletonImageLoader.setUnsafe(imageLoader(coil3.PlatformContext.INSTANCE, g.tags))
        runBlocking { g.scanner.scan(g.settings.data.first()) }
        fun <T> edt(action: () -> T): T { var r: Result<T>? = null; javax.swing.SwingUtilities.invokeAndWait { r = runCatching(action) }; return r!!.getOrThrow() }
        fun rss() = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter(Char::isDigit).toLong() / 1024
        var ui: com.myownplayer.app.ui.Ui? = null
        val scene = edt { androidx.compose.ui.ImageComposeScene(1180, 760, androidx.compose.ui.unit.Density(1f), Dispatchers.Main) { com.myownplayer.app.ui.DesktopRoot(g, com.myownplayer.app.ui.Shortcuts(), { ui = it }) } }
        var at = 0L; var peak = 0L
        fun frames(n: Int, wheel: Float = 0f) = repeat(n) { at += 16_000_000; edt { if (wheel != 0f) scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, androidx.compose.ui.geometry.Offset(700f, 400f), androidx.compose.ui.geometry.Offset(0f, wheel)); scene.render(at).close() }; peak = maxOf(peak, rss()); Thread.sleep(8) }
        frames(60); println("al abrir: ${rss()} MB")
        val tracks = runBlocking { g.dao.tracks().first() }
        repeat(3) { lap ->
            edt { ui!!.tab = com.myownplayer.app.data.Tab.SONGS }; frames(500, 6f); frames(300, -20f)
            edt { ui!!.tab = com.myownplayer.app.data.Tab.ALBUMS }; frames(400, 6f); frames(20)
            println("vuelta ${lap + 1}: ${rss()} MB, pico $peak MB, Java ${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) shr 20} MB")
        }
        edt { g.player.play(tracks, 0) }; repeat(60) { edt { g.player.next() }; frames(6) }
        println("60 cambios de canción: ${rss()} MB, pico $peak MB, hilos ${Thread.activeCount()}")
        edt { g.player.pause() }; frames(100); println("en pausa: ${rss()} MB")
        edt { scene.close() }; g.close()
    }

    /** Capturas para enseñar la app: -Pmanual=capturas:CARPETA_DE_MUSICA:TÍTULO_QUE_SUENA -Pcapturas=DESTINO */
    @OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun capturas() {
        assumeTrue(mode.startsWith("capturas:"))
        val (_, music, star) = mode.split(':')
        val h = tmp.newFolder("ana"); File(music).copyRecursively(File(h, "Música"))
        val g = AppGraph(File(h, ".datos"), h, File(h, "Recibida"), { FakeOut(1) }, NoDiscovery, Dispatchers.Main)
        val phone = AppGraph(tmp.newFolder(), h, tmp.newFolder(), { FakeOut(1) }, NoDiscovery, main)
        coil3.SingletonImageLoader.setUnsafe(imageLoader(coil3.PlatformContext.INSTANCE, g.tags))
        runBlocking { g.settings.updateData { it.copy(themeMode = com.myownplayer.app.data.ThemeMode.DARK, accent = 3, customBackground = 0xFF0F1B2A.toInt(), deviceName = "PC de Ana") }; g.scanner.scan(g.settings.data.first()); phone.scanner.scan(phone.settings.data.first()) }
        val tracks = runBlocking { g.dao.tracks().first() }
        fun <T> edt(action: () -> T): T { var r: Result<T>? = null; javax.swing.SwingUtilities.invokeAndWait { r = runCatching(action) }; return r!!.getOrThrow() }
        var ui: com.myownplayer.app.ui.Ui? = null
        val scene = edt { androidx.compose.ui.ImageComposeScene(1600, 1000, androidx.compose.ui.unit.Density(1.4f), Dispatchers.Main) { com.myownplayer.app.ui.DesktopRoot(g, com.myownplayer.app.ui.Shortcuts(), { ui = it }) } }
        var at = 0L
        fun shot(name: String?, frames: Int = 70) { var image = edt { scene.render(at) }; repeat(frames) { Thread.sleep(16); at += 16_000_000; image = edt { scene.render(at) } }
            if (name != null) File(System.getProperty("capturas"), "$name.png").writeBytes(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes) }
        shot(null)
        edt { g.player.play(tracks, tracks.indexOfFirst { it.title == star }); ui!!.nav.navigate("player") }; shot(null)
        edt { g.player.seekTo(73_000) }; shot("pc-letra")
        // «Cola», arriba a la derecha.
        for (type in listOf(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.input.pointer.PointerEventType.Press, androidx.compose.ui.input.pointer.PointerEventType.Release)) edt { scene.sendPointerEvent(type, androidx.compose.ui.geometry.Offset(1456f, 52f), button = if (type == androidx.compose.ui.input.pointer.PointerEventType.Move) null else androidx.compose.ui.input.pointer.PointerButton.Primary) }
        edt { scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.geometry.Offset(700f, 20f)) }
        shot("pc-reproductor")
        edt { ui!!.nav.popBackStack() }; shot("pc-canciones")
        edt { ui!!.tab = com.myownplayer.app.data.Tab.ALBUMS }; shot("pc-albumes")
        edt { ui!!.nav.navigate("receive") }; shot(null)
        val port = (g.share.state.value as ShareState.Waiting).address.substringAfterLast(':').toInt()
        phone.share.send(Peer("PC", InetAddress.getLoopbackAddress(), port), "Tel de Ana") { phone.outgoing(phone.dao.allTracks().sortedBy { it.title }) }
        shot("pc-codigo")
        edt { g.share.answer(true) }
        runBlocking { until("avanza") { g.share.state.value.let { it is ShareState.Progressing && it.index >= 5 } } }
        shot("pc-progreso", 4)
        runBlocking { until("termina") { g.share.state.value is ShareState.Done } }
        edt { ui!!.nav.popBackStack(); ui!!.tab = com.myownplayer.app.data.Tab.SONGS }
        // Lo recibido son las mismas canciones: fuera, para que no salgan repetidas.
        File(h, "Recibida").deleteRecursively(); runBlocking { g.scanner.scan(g.settings.data.first()) }
        val rock = g.effects.info.value!!.presets.first { it.first == "Rock" }.second
        runBlocking { g.settings.updateData { it.copy(eqEnabled = true, eqBands = rock, bass = 300) } }
        for ((route, name) in listOf("equalizer" to "ecualizador", "layout" to "colores", "edit/${tracks.first { it.title == star }.id}" to "editar-datos")) { edt { ui!!.nav.navigate(route) }; shot("pc-$name"); edt { ui!!.nav.popBackStack() } }
        runBlocking { g.settings.updateData { it.copy(themeMode = com.myownplayer.app.data.ThemeMode.LIGHT, customBackground = null, accent = 2) } }
        edt { ui!!.tab = com.myownplayer.app.data.Tab.ALBUMS }; shot("pc-tema-claro")
        phone.share.stop(); edt { scene.close() }; g.close(); phone.close()
    }

    private fun home() = tmp.newFolder("casa").also { h ->
        for (f in AudioFormat.entries) { val e = f.extensions.first(); val o = File(tmp.root, "o.$e").apply { writeBytes(javaClass.classLoader.let { ManualTest::class.java.classLoader.getResourceAsStream("audio/a.$e")!!.readBytes() }) }
            File(h, "Música/PC $e.$e").let { it.parentFile.mkdirs(); if (e == "aac") o.copyTo(it) else AudioTags.write(o, it, mapOf("TITLE" to "Desde PC $e", "ARTIST" to "PC", "LYRICS" to "Hola desde la PC")) } }
    }

    @Test fun telefono() = runBlocking {
        assumeTrue(mode == "recibir" || mode.startsWith("enviar"))
        val own = mode.split(':').getOrNull(2)
        val h = if (own == null) home() else tmp.newFolder("casa").also { File(own).copyRecursively(File(it, "Música")) }
        val g = AppGraph(File(h, ".datos"), h, File(h, "Recibida"), { FakeOut() }, NoDiscovery, main)
        g.settings.updateData { it.copy(minDurationSec = 0) }
        g.scanner.scan(g.settings.data.first())
        if (mode == "recibir") {
            g.share.startReceiving("PC de prueba")
            until("espera") { g.share.state.value is ShareState.Waiting }
            File(System.getProperty("capturas"), "puerto").writeText((g.share.state.value as ShareState.Waiting).address.substringAfterLast(':'))
            until("pide permiso") { g.share.state.value is ShareState.Confirm }
            println("código ${(g.share.state.value as ShareState.Confirm).code}")
            delay(1500)
            g.share.answer(true)
        } else g.share.send(Peer("t", InetAddress.getLoopbackAddress(), mode.split(':')[1].toInt()), if (own == null) "PC de prueba" else "PC de Ana") { g.outgoing(g.dao.allTracks()) }
        until("termina: ${g.share.state.value}") { g.share.state.value.let { it is ShareState.Done || it is ShareState.Failed } }
        println("resultado: ${g.share.state.value}")
        assertTrue(g.share.state.value is ShareState.Done)
        g.close()
    }

    /** Pantallas de dos dispositivos con el mismo nombre, en tamaño de teléfono: -Pmanual=repetidos -Pcapturas=DESTINO */
    @OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun repetidos() {
        assumeTrue(mode == "repetidos")
        val net = object : com.myownplayer.app.share.Discovery {
            override fun register(name: String, port: Int) = Unit
            override fun unregister() = Unit
            override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) { for ((n, i) in listOf("Tel de Ana" to 5, "PC de Leo" to 7, "Tel de Ana (2)" to 9)) onFound(Peer(n, InetAddress.getByName("192.168.1.$i"), 41234)) }
            override fun stop() = Unit
        }
        fun graph(h: File) = AppGraph(File(h, ".datos"), h, File(h, "Música"), { FakeOut(1) }, net, Dispatchers.Main).also { g -> runBlocking { g.settings.updateData { it.copy(minDurationSec = 0) }; g.scanner.scan(g.settings.data.first()) } }
        val a = graph(home()); val b = graph(tmp.newFolder("otra"))
        a.toShare = runBlocking { a.dao.tracks().first() }
        fun <T> edt(action: () -> T): T { var r: Result<T>? = null; javax.swing.SwingUtilities.invokeAndWait { r = runCatching(action) }; return r!!.getOrThrow() }
        fun scene(g: AppGraph, route: String) = edt { androidx.compose.ui.ImageComposeScene(1060, 1400, androidx.compose.ui.unit.Density(1.75f), Dispatchers.Main) { com.myownplayer.app.ui.DesktopRoot(g, com.myownplayer.app.ui.Shortcuts(), { it.nav.navigate(route) }) } }
        val send = scene(a, "send"); val receive = scene(b, "receive")
        var at = 0L
        fun shot(name: String) { repeat(50) { Thread.sleep(16); at += 16_000_000; edt { send.render(at); receive.render(at) } }
            for ((x, s) in listOf("envia" to send, "recibe" to receive)) File(System.getProperty("capturas"), "$name-$x.png").writeBytes(edt { s.render(at) }.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes) }
        shot("1")
        val port = (b.share.state.value as ShareState.Waiting).address.substringAfterLast(':').toInt()
        a.share.send(Peer("Tel de Ana", InetAddress.getLoopbackAddress(), port, repeated = true), "PC de Leo") { a.outgoing(a.toShare) }
        shot("2"); b.share.answer(true); shot("3"); a.share.codeMatches(false); shot("4")
        edt { send.close(); receive.close() }; a.close(); b.close()
    }
}
