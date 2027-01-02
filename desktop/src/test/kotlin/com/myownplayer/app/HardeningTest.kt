package com.myownplayer.app

import androidx.compose.ui.unit.IntSize
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import com.myownplayer.app.metadata.TagEditor
import com.myownplayer.app.metadata.tags.AudioTags
import com.myownplayer.app.metadata.tags.CoverChange
import com.myownplayer.app.share.*
import com.myownplayer.app.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random

/** Situaciones hostiles o de mala suerte que puede encontrarse la app en una PC. */
class HardeningTest {
    @get:Rule val tmp = TemporaryFolder()
    private val main = newSingleThreadContext("principal")
    private fun sample(name: String) = HardeningTest::class.java.classLoader.getResourceAsStream("audio/$name")!!.readBytes()
    private fun graph(name: String, discovery: Discovery = NoDiscovery) = File(tmp.root, name).let { h -> h.mkdirs(); AppGraph(File(h, ".datos"), h, File(h, "Música"), { FakeOut(5) }, discovery, main) }
    private suspend fun until(text: String, ms: Long = 20_000, now: () -> Any? = { "" }, test: suspend () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!test()) { if (System.nanoTime() > end) fail("$text ${now()}"); delay(10) } }
    private fun rssMb() = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter(Char::isDigit).toLong() / 1024
    private fun fds() = File("/proc/self/fd").list()?.size ?: 0 // Solo Linux lo dice.

    /** PNG de un solo color: unos cientos de KB que al abrirse ocupan gigas. */
    private fun bomb(side: Int): ByteArray {
        val out = ByteArrayOutputStream(); val d = DataOutputStream(out)
        fun chunk(type: String, b: ByteArray) { d.writeInt(b.size); val t = type.toByteArray(); d.write(t); d.write(b); d.writeInt(CRC32().apply { update(t); update(b) }.value.toInt()) }
        d.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 13, 10, 26, 10))
        chunk("IHDR", ByteArrayOutputStream().also { DataOutputStream(it).run { writeInt(side); writeInt(side); write(byteArrayOf(8, 6, 0, 0, 0)) } }.toByteArray())
        chunk("IDAT", ByteArrayOutputStream().also { z -> DeflaterOutputStream(z).use { o -> val row = ByteArray(side * 4 + 1); repeat(side) { o.write(row) } } }.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test fun `una portada gigante no agota la memoria`() = runBlocking {
        org.junit.Assume.assumeTrue("La memoria solo se mide en Linux", Os.current == Os.LINUX)
        val song = File(tmp.root, "bomba.mp3")
        AudioTags.write(File(tmp.root, "o.mp3").apply { writeBytes(sample("a.mp3")) }, song, emptyMap(), CoverChange(bomb(14_000), "image/png"))
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components { add(CoverKeyer()); add(CoverFetcher.Factory(TagEditor())) }.build()
        val before = rssMb(); var peak = before
        val watch = launch(Dispatchers.Default) { while (isActive) { peak = maxOf(peak, rssMb()); delay(5) } }
        loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(CoverRequest(song.path, 1)).size(200).build())
        watch.cancel()
        println("portada gigante: ${song.length() / 1024} KB en disco, +${peak - before} MB de memoria")
        assertTrue("usó ${peak - before} MB", peak - before < 300)
    }

    @Test fun `con la biblioteca o los ajustes dañados la app abre`() = runBlocking {
        for (junk in listOf(Random(1).nextBytes(20_000), ByteArray(4096), "SQLite format 3\u0000".toByteArray() + Random(2).nextBytes(30_000))) {
            val name = "dañada${junk.size}"
            File(tmp.root, "$name/.datos").mkdirs(); File(tmp.root, "$name/.datos/library.db").writeBytes(junk); File(tmp.root, "$name/.datos/settings.json").writeBytes(junk)
            File(tmp.root, "$name/a.mp3").writeBytes(sample("a.mp3"))
            val g = graph(name)
            g.settings.updateData { it.copy(minDurationSec = 0) }
            g.scanner.scan(g.settings.data.first())
            assertEquals(1, g.dao.tracks().first().size)
            g.close()
        }
    }

    @Test fun `archivos ilegibles, enlaces y nombres raros no detienen la búsqueda`() = runBlocking {
        org.junit.Assume.assumeTrue("En Windows no existen", Os.current != Os.WINDOWS)
        val h = File(tmp.root, "raros").apply { mkdirs() }
        File(h, "buena.mp3").writeBytes(sample("a.mp3"))
        File(h, "sin permiso.mp3").apply { writeBytes(sample("a.mp3")); setReadable(false) }
        File(h, "cerrada").apply { mkdirs(); File(this, "x.mp3").writeBytes(sample("a.mp3")); setExecutable(false); setReadable(false) }
        File(h, "vacía.mp3").writeBytes(ByteArray(0))
        File(h, "con\nsalto\u202E.mp3").writeBytes(sample("a.mp3"))
        java.nio.file.Files.createSymbolicLink(File(h, "bucle").toPath(), h.toPath())
        java.nio.file.Files.createSymbolicLink(File(h, "roto.mp3").toPath(), File("/no/existe").toPath())
        ProcessBuilder("mkfifo", File(h, "tubo.mp3").path).start().waitFor()
        val g = graph("raros")
        g.settings.updateData { it.copy(minDurationSec = 0) }
        withTimeout(10_000) { g.scanner.scan(g.settings.data.first()) }
        val t = g.dao.tracks().first().map { it.file.name }
        assertTrue("$t", "buena.mp3" in t && t.any { "salto" in it } && "roto.mp3" !in t && "tubo.mp3" !in t)
        File(h, "cerrada").apply { setReadable(true); setExecutable(true) }
        g.close()
    }

    @Test fun `editar un enlace cambia la canción y conserva el enlace y los permisos`() {
        org.junit.Assume.assumeTrue("En Windows no existen", Os.current != Os.WINDOWS)
        val real = File(tmp.root, "real.mp3").apply { writeBytes(sample("a.mp3")) }
        java.nio.file.Files.setPosixFilePermissions(real.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        val link = File(tmp.root, "enlace.mp3").also { java.nio.file.Files.createSymbolicLink(it.toPath(), real.toPath()) }
        val e = TagEditor()
        e.saveInfo(link, e.read(link).copy(title = "Nuevo"), null)
        assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
        assertEquals("Nuevo", e.read(real).title)
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(real.toPath())))
    }

    private fun library(name: String, n: Int, extra: Int = 0): AppGraph {
        val h = File(tmp.root, "$name/Música").apply { mkdirs() }
        val o = File(tmp.root, "o.mp3").apply { writeBytes(sample("a.mp3")) }
        repeat(n) { i -> val f = File(h, "%04d.mp3".format(i)); AudioTags.write(o, f, mapOf("TITLE" to "T$i")); if (extra > 0) f.appendBytes(ByteArray(extra)) }
        return graph(name).also { g -> runBlocking { g.settings.updateData { it.copy(minDurationSec = 0) }; g.scanner.scan(g.settings.data.first()) } }
    }
    private fun port(g: AppGraph) = (g.share.state.value as ShareState.Waiting).address.substringAfterLast(':').toInt()

    /** Un router malo entre las dos PC: corta cada conexión tras una cantidad de datos al azar. */
    private class BadNetwork(private val target: () -> Int, seed: Int) : AutoCloseable {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        @Volatile var perfect = false
        val cuts = java.util.concurrent.atomic.AtomicInteger()
        private val rnd = Random(seed)
        init { kotlin.concurrent.thread(isDaemon = true) { while (!server.isClosed) { val a = runCatching { server.accept() }.getOrNull() ?: break
            val b = runCatching { Socket(InetAddress.getLoopbackAddress(), target()) }.getOrElse { a.close(); null } ?: continue
            val left = java.util.concurrent.atomic.AtomicLong(rnd.nextLong(3_000, 900_000))
            for ((x, y) in listOf(a to b, b to a)) kotlin.concurrent.thread(isDaemon = true) {
                val buf = ByteArray(16_384)
                runCatching { while (true) { val n = x.getInputStream().read(buf); if (n < 0) break; if (!perfect && left.addAndGet(-n.toLong()) < 0) { cuts.incrementAndGet(); break }; y.getOutputStream().write(buf, 0, n) } }
                runCatching { a.close() }; runCatching { b.close() }
            } } } }
        override fun close() = server.close()
    }

    @Test fun `con cortes constantes llega todo, una sola vez`() = runBlocking {
        val a = library("a", 120, 40_000); val b = graph("b")
        b.settings.updateData { it.copy(minDurationSec = 0) }
        b.share.startReceiving("B")
        val p = port(b)
        BadNetwork({ p }, 4).use { net ->
            // El primer saludo debe salir bien: antes de aceptar no hay nada que retomar.
            net.perfect = true
            a.share.send(Peer("B", InetAddress.getLoopbackAddress(), net.server.localPort), "A") { a.outgoing(a.dao.allTracks()) }
            until("pregunta") { b.share.state.value is ShareState.Confirm }
            net.perfect = false
            // La conexión inicial es perfecta; se corta a mano para pasar a la mala.
            b.share.answer(true)
            until("avanza") { b.share.state.value.let { it is ShareState.Progressing && it.index > 3 } }
            until("termina", 90_000, { "${a.share.state.value} / ${b.share.state.value}" }) { a.share.state.value is ShareState.Done && b.share.state.value is ShareState.Done }
            println("cortes: ${net.cuts}"); assertTrue(net.cuts.get() > 3)
        }
        assertEquals(120, (b.share.state.value as ShareState.Done).results.count { it.ok })
        assertEquals(120, b.dao.tracks().first().size)
        assertEquals(120, File(tmp.root, "b/Música/MyOwnPlayer").list()!!.size)
        a.close(); b.close()
    }

    @Test fun `si el receptor se cierra, quien envía lo sabe pronto`() = runBlocking {
        val a = library("a2", 40, 3_000_000); val b = graph("b2")
        b.share.startReceiving("B")
        a.share.send(Peer("B", InetAddress.getLoopbackAddress(), port(b)), "A") { a.outgoing(a.dao.allTracks()) }
        until("pregunta") { b.share.state.value is ShareState.Confirm }
        b.share.answer(true)
        until("avanza") { a.share.state.value.let { it is ShareState.Progressing && it.index > 2 } }
        // Como si se matara el proceso: se cierra todo sin despedirse.
        for (n in listOf("server", "socket")) ShareManager::class.java.getDeclaredField(n).apply { isAccessible = true }.get(b.share).let { (it as java.io.Closeable).close() }
        val t = System.nanoTime()
        until("se entera", 14_000, { a.share.state.value }) { a.share.state.value is ShareState.Failed }
        val ms = (System.nanoTime() - t) / 1_000_000
        println("se entera en $ms ms: ${(a.share.state.value as ShareState.Failed).message}")
        assertTrue("$ms ms", ms < 10_000)
        a.close(); b.close()
    }

    @Test fun `150 envíos cancelados no dejan hilos, conexiones ni procesos`() = runBlocking {
        val a = library("a3", 30, 500_000); val b = graph("b3")
        val rnd = Random(9)
        var threads = 0; var files = 0
        repeat(160) { i ->
            if (i == 10) { delay(1500); threads = Thread.activeCount(); files = fds() }
            b.share.startReceiving("B")
            a.share.send(Peer("B", InetAddress.getLoopbackAddress(), port(b)), "A") { a.outgoing(a.dao.allTracks()) }
            val stop = System.nanoTime() + rnd.nextLong(0, 250) * 1_000_000
            while (System.nanoTime() < stop) { if (b.share.state.value is ShareState.Confirm) b.share.answer(true); delay(2) }
            if (rnd.nextBoolean()) a.share.stop() else b.share.stop()
            if (rnd.nextBoolean()) { a.share.stop(); b.share.stop() }
        }
        a.share.stop(); b.share.stop(); delay(2500)
        println("hilos $threads → ${Thread.activeCount()}, archivos abiertos $files → ${fds()}")
        assertTrue("hilos $threads → ${Thread.activeCount()}", Thread.activeCount() <= threads + 8)
        assertTrue("archivos $files → ${fds()}", fds() <= files + 10)
        assertEquals(0, File(tmp.root, "b3/.datos/temporal/cuarentena").list().orEmpty().size)
        assertTrue(File(tmp.root, "b3/Música/MyOwnPlayer").list().orEmpty().none { it.startsWith(".") })
        assertTrue(ProcessHandle.current().children().noneMatch { it.info().command().orElse("").contains("ffmpeg") })
        // Después de todo eso, un envío normal funciona.
        b.share.startReceiving("B")
        a.share.send(Peer("B", InetAddress.getLoopbackAddress(), port(b)), "A") { a.outgoing(a.dao.allTracks().take(3)) }
        until("pregunta") { b.share.state.value is ShareState.Confirm }; b.share.answer(true)
        until("termina") { b.share.state.value is ShareState.Done }
        a.close(); b.close()
    }

    @Test fun `quien se conecta sin hablar no impide recibir`() = runBlocking {
        org.junit.Assume.assumeTrue("macOS solo tiene 127.0.0.1", Os.current != Os.MAC)
        val a = library("a4", 2); val b = graph("b4")
        b.share.startReceiving("B"); val p = port(b)
        // Mudos, habladores sin sentido y uno que saluda bien y luego calla, desde varias direcciones, todos abiertos a la vez.
        val idle = List(24) { i -> Socket().also { s -> s.bind(java.net.InetSocketAddress("127.0.0.${2 + i % 12}", 0)); s.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), p), 2000); if (i % 3 == 0) s.getOutputStream().write(ByteArray(200) { 7 }) } }
        val t = System.nanoTime()
        a.share.send(Peer("B", InetAddress.getLoopbackAddress(), p), "A") { a.outgoing(a.dao.allTracks()) }
        until("pregunta: ${a.share.state.value}") { b.share.state.value is ShareState.Confirm }
        idle.forEach { it.close() }
        assertTrue("${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 5_000_000_000)
        println("tras 24 conexiones vacías pregunta en ${(System.nanoTime() - t) / 1_000_000} ms")
        a.close(); b.close()
    }

    @Test fun `quien saluda y calla queda fuera al tercer intento`() = runBlocking {
        org.junit.Assume.assumeTrue("macOS solo tiene 127.0.0.1", Os.current != Os.MAC)
        val b = graph("b5"); b.share.startReceiving("B"); val p = port(b)
        val bad = InetAddress.getByName("127.0.0.9")
        fun knock(data: ByteArray) = Socket().also { it.bind(java.net.InetSocketAddress(bad, 0)); it.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), p), 2000); it.soTimeout = 2000; it.getOutputStream().write(data) }
        repeat(3) { knock(ByteArray(64) { 1 }).use { s -> runCatching { while (s.getInputStream().read() >= 0) Unit } } }
        // Vetado: le cuelgan sin contestar ni un byte. A los demás se les atiende.
        knock(ByteArray(64) { 1 }).use { s -> assertEquals(-1, runCatching { s.getInputStream().read() }.getOrDefault(-1)) }
        val a = library("a5", 1)
        a.share.send(Peer("B", InetAddress.getLoopbackAddress(), p), "A") { a.outgoing(a.dao.allTracks()) }
        until("pregunta", 5000) { b.share.state.value is ShareState.Confirm }
        a.close(); b.close()
    }

    @Test fun `anuncios falsos en la red no llenan la pantalla`() = runBlocking {
        val fake = object : Discovery {
            override fun register(name: String, port: Int) = Unit
            override fun unregister() = Unit
            override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) { repeat(20_000) { onFound(Peer("x\u202E\n$it" + "y".repeat(5000), InetAddress.getLoopbackAddress(), 1)) } }
            override fun stop() = Unit
        }
        val g = graph("anuncios", fake)
        val t = System.nanoTime()
        g.share.startDiscovery()
        assertTrue("${g.share.peers.value.size}", g.share.peers.value.size <= 50)
        assertTrue(g.share.peers.value.all { it.name.length <= 100 && it.name.none { c -> c.isISOControl() || c == '\u202E' } })
        assertTrue(System.nanoTime() - t < 10_000_000_000) // Los Mac de GitHub son lentos.
        g.close()
    }

    @Test fun `solo quien usa la PC puede leer los datos`() {
        org.junit.Assume.assumeTrue("En Windows no existen", Os.current != Os.WINDOWS)
        val g = graph("privado"); g.close()
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(File(tmp.root, "privado/.datos").toPath())))
    }

    @Test fun `preguntar e irse sin parar acaba en veto, y no estorba a los demás`() = runBlocking {
        org.junit.Assume.assumeTrue("macOS solo tiene 127.0.0.1", Os.current != Os.MAC)
        val b = graph("b6"); b.share.startReceiving("B"); val p = port(b)
        val bad = InetAddress.getByName("127.0.0.8")
        /** Pregunta de verdad y cuelga sin esperar respuesta. Falso si ya no le dejan. */
        suspend fun teaseAndLeave(): Boolean = Socket().use { s ->
            s.bind(java.net.InetSocketAddress(bad, 0)); s.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), p), 2000)
            s.soTimeout = 4000
            val c = runCatching { SecureChannel.open(s, sender = true) }.getOrNull() ?: return false
            c.send(0, """{"sender":"X","files":[{"name":"a.mp3","size":1000}]}""".toByteArray())
            until("aparece la pregunta") { b.share.state.value is ShareState.Confirm }
            true
        }
        var asked = 0
        while (asked < 20 && teaseAndLeave()) { asked++; until("desaparece la pregunta") { b.share.state.value is ShareState.Waiting } }
        assertEquals(6, asked)
        val a = library("a6", 1)
        a.share.send(Peer("B", InetAddress.getLoopbackAddress(), p), "A") { a.outgoing(a.dao.allTracks()) }
        until("pregunta", 5000) { b.share.state.value is ShareState.Confirm }
        a.close(); b.close()
    }

    @Test fun `un lrc que enlaza a un archivo privado ni se envía ni se toca`() = runBlocking {
        org.junit.Assume.assumeTrue("En Windows no existen", Os.current != Os.WINDOWS)
        val g = library("enlaces", 2)
        val secret = File(tmp.root, "id_ed25519").apply { writeText("CLAVE PRIVADA") }
        val (one, two) = g.dao.allTracks()
        java.nio.file.Files.createSymbolicLink(File(one.file.parentFile, one.file.nameWithoutExtension + ".lrc").toPath(), secret.toPath())
        // Un enlace a otro .lrc es normal en colecciones ordenadas con enlaces.
        val shared = File(tmp.root, "buena.lrc").apply { writeText("la la la") }
        java.nio.file.Files.createSymbolicLink(File(two.file.parentFile, two.file.nameWithoutExtension + ".lrc").toPath(), shared.toPath())
        val out = g.outgoing(listOf(one, two))
        assertNull(out[0].lyrics?.invoke()); assertEquals("la la la", out[1].lyrics?.invoke())
        assertNull(g.tags.lyrics(one.file))
        g.tags.saveLyrics(one.file, "otra letra"); g.tags.saveLyrics(one.file, "")
        assertEquals("CLAVE PRIVADA", secret.readText())
        g.close()
    }

    private class Network : Discovery {
        lateinit var found: (Peer) -> Unit; lateinit var lost: (String) -> Unit
        override fun register(name: String, port: Int) = Unit
        override fun unregister() = Unit
        override fun start(onFound: (Peer) -> Unit, onLost: (String) -> Unit) { found = onFound; lost = onLost }
        override fun stop() = Unit
    }

    @Test fun `avisa de los nombres repetidos, aunque el verdadero desaparezca`() = runBlocking {
        val net = Network(); val g = graph("repetidos", net)
        fun ip(n: Int) = InetAddress.getByName("192.168.1.$n")
        g.share.startDiscovery()
        net.found(Peer("Tel de Ana", ip(5), 1000)); net.found(Peer("PC", ip(6), 1000))
        // El mismo teléfono cierra y vuelve a abrir la pantalla: otro puerto, pero no es otro dispositivo.
        net.found(Peer("Tel de Ana", ip(5), 2000))
        assertEquals(2, g.share.peers.value.size); assertTrue(g.share.peers.value.none { it.repeated })
        net.found(Peer("tel de ana (2)", ip(9), 1000))
        assertEquals(listOf("Tel de Ana", "tel de ana (2)"), g.share.peers.value.filter { it.repeated }.map { it.name })
        net.lost("Tel de Ana")
        assertTrue(g.share.peers.value.single { it.address == ip(9) }.repeated)
        net.found(Peer("PC", ip(9), 1000))
        assertEquals(2, g.share.peers.value.count { it.name == "PC" && it.repeated })
        g.share.startDiscovery(); net.found(Peer("Tel de Ana", ip(5), 1000))
        assertFalse(g.share.peers.value.single().repeated)
        g.close()
    }

    @Test fun `con nombre repetido no sale ninguna canción hasta confirmar el código`() = runBlocking {
        val a = library("a7", 3); val b = graph("b7"); b.settings.updateData { it.copy(minDurationSec = 0) }
        val inbox = File(tmp.root, "b7/Música/MyOwnPlayer")
        fun waiting() = b.share.state.value as? ShareState.Confirm
        suspend fun ask() {
            if (b.share.state.value !is ShareState.Waiting) b.share.startReceiving("B")
            a.share.send(Peer("B", InetAddress.getLoopbackAddress(), port(b), repeated = true), "A") { a.outgoing(a.dao.allTracks()) }
            until("pregunta") { waiting() != null && a.share.state.value is ShareState.AwaitingReply }
            val s = a.share.state.value as ShareState.AwaitingReply
            assertTrue(s.check); assertEquals(s.code, waiting()!!.code)
        }
        // Un impostor acepta al instante: aun así no recibe nada, y con «No coincide» se acaba.
        ask(); b.share.answer(true); delay(1500)
        assertTrue(waiting()!!.accepted); assertTrue((a.share.state.value as ShareState.AwaitingReply).check)
        assertEquals(0, inbox.list().orEmpty().size)
        a.share.codeMatches(false)
        assertTrue("${a.share.state.value}", a.share.state.value is ShareState.Failed)
        until("vuelve a esperar") { b.share.state.value is ShareState.Waiting }
        assertEquals(0, inbox.list().orEmpty().size)
        // Si quien recibe cancela mientras tanto, quien envía lo sabe.
        ask(); b.share.answer(true); delay(300); b.share.stop()
        until("se entera", 3000) { a.share.state.value is ShareState.Failed }
        // Se confirma antes o después de que acepten: da igual el orden.
        ask(); a.share.codeMatches(true); delay(300); b.share.answer(true)
        until("termina") { a.share.state.value is ShareState.Done && b.share.state.value is ShareState.Done }
        ask(); b.share.answer(true); delay(300); a.share.codeMatches(true)
        until("termina otra vez") { a.share.state.value is ShareState.Done && b.share.state.value is ShareState.Done }
        assertEquals(3, inbox.list()!!.size)
        a.close(); b.close()
    }
}
