package com.myownplayer.app

import com.myownplayer.app.share.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class BigBatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base by lazy { javaClass.classLoader!!.getResourceAsStream("audio/a.mp3")!!.readBytes() }
    private fun songs(n: Int): List<Outgoing> {
        val dir = tmp.newFolder()
        return (0 until n).map { i -> Outgoing(File(dir, "cancion $i.mp3").apply { writeBytes(base + ByteArray(4) { b -> (i shr (8 * b)).toByte() }) }, { "letra $i" }) }
    }
    private val asked = java.util.concurrent.atomic.AtomicInteger()
    private fun receiver(out: File, known: KnownFiles, q: File = tmp.newFolder()) = Receiver(
        q, AudioSignature::inspect, { Long.MAX_VALUE }, { _, _, _ -> asked.incrementAndGet(); true },
        { f, name, r -> val t = File(out, name); check(!t.exists()) { "repetida $name" }; f.copyTo(t); assertTrue(r.lyrics!!.startsWith("letra")); known.add(r.info.size, r.sha256, t); "ok" },
        { _, _, _, _, _ -> }, known = known,
    )

    private fun until(ok: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!ok() && System.nanoTime() < end) Thread.sleep(1) }

    private fun <A, B> connect(server: ServerSocket, a: (Socket) -> A, b: (Socket) -> B, during: (Socket) -> Unit = {}): Pair<Result<A>, Result<B>> {
        val out = Socket(server.inetAddress, server.localPort); val inp = server.accept()
        val x = CompletableFuture.supplyAsync { runCatching { inp.use(a) } }; val y = CompletableFuture.supplyAsync { runCatching { out.use(b) } }
        during(if (Random.nextBoolean()) out else inp)
        return x.get(40, TimeUnit.SECONDS) to y.get(40, TimeUnit.SECONDS)
    }

    @Test fun `1200 canciones con cortes al azar llegan todas una sola vez`() = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
        val files = songs(1200); val out = tmp.newFolder(); val ledger = File(tmp.root, "l.txt")
        val receiver = receiver(out, KnownFiles(ledger) { emptyList() }); val sender = SendSession("Ana", files)
        var cuts = 0
        var results: List<FileResult>? = null
        while (results == null) {
            val (r, s) = connect(server, { receiver.run(it) }, { sender.run(it, {}) { _, _, _, _, _ -> } }) { if (cuts < 25) { until { receiver.completed > 0 }; Thread.sleep(Random.nextLong(5, 90)); it.close() } }
            if (r.isSuccess && s.isSuccess) { assertEquals(r.getOrThrow(), s.getOrThrow()); results = s.getOrThrow() } else cuts++
            assertTrue(cuts < 40)
        }
        println("cortes: $cuts")
        assertTrue(cuts >= 5); assertEquals("solo se pregunta una vez", 1, asked.get())
        assertTrue(results.all { it.ok }); assertEquals(1200, out.list()!!.size)
        files.forEach { assertArrayEquals(it.file.readBytes(), File(out, it.file.name).readBytes()) }

        // Repetir el envío no copia nada, aunque la app se haya reiniciado; las nuevas sí viajan.
        val extra = songs(1).single().let { Outgoing(File(it.file.parentFile, "nueva.mp3").apply { writeBytes(base + ByteArray(4) { 99 }) }, it.lyrics) }
        val (again, _) = connect(server, { receiver(out, KnownFiles(ledger) { emptyList() }).run(it) }, { SendSession("Ana", files + extra).run(it, {}) { _, _, _, _, _ -> } })
        assertEquals(1200, again.getOrThrow().count { it.skipped }); assertEquals(1201, out.list()!!.size)
    }

    @Test fun `un corte justo al aceptar no deja ocupado al receptor`() = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
        val receiver = receiver(tmp.newFolder(), KnownFiles(File(tmp.root, "l")) { emptyList() })
        connect(server, { receiver.run(it) }, { c -> SecureChannel.open(c, true).run { send(0, """{"sender":"X","files":[{"name":"a.mp3","size":9}]}""".toByteArray()) } })
        assertFalse(receiver.resumable)
        val (r, _) = connect(server, { receiver.run(it) }, { SendSession("Ana", songs(2)).run(it, {}) { _, _, _, _, _ -> } })
        assertEquals(2, r.getOrThrow().size)
    }

    @Test fun `otro telefono no puede colarse en un envio cortado`() = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
        val out = tmp.newFolder(); val receiver = receiver(out, KnownFiles(File(tmp.root, "l")) { emptyList() }); val files = songs(300); val sender = SendSession("Ana", files)
        connect(server, { receiver.run(it) }, { sender.run(it, {}) { _, _, _, _, _ -> } }) { until { receiver.completed > 0 }; it.close() }
        assertTrue(receiver.resumable && sender.resumable)
        val before = receiver.completed
        for (offer in listOf("""{"sender":"X","files":[],"resume":"00"}""", """{"sender":"X","files":[{"name":"a.mp3","size":9}]}""")) {
            val (r, s) = connect(server, { receiver.run(it) }, { c -> SecureChannel.open(c, true).run { send(0, offer.toByteArray()); receive(0, 1000).decodeToString() } })
            assertTrue(r.exceptionOrNull() is Unrelated); assertTrue(s.getOrThrow().contains("\"accepted\":false"))
        }
        // Un receptor falso no obtiene ni los nombres ni las canciones.
        var seen = ""
        val (_, fooled) = connect(server, { c -> SecureChannel.open(c, false).run { seen = receive(0, 100_000).decodeToString(); send(0, """{"accepted":true,"proof":"00"}""".toByteArray()); receive(0, 100_000) } }, { sender.run(it, {}) { _, _, _, _, _ -> } })
        assertTrue(fooled.isFailure); assertFalse(seen.contains("cancion"))
        assertEquals(before, receiver.completed)
        val (ok, _) = connect(server, { receiver.run(it) }, { sender.run(it, {}) { _, _, _, _, _ -> } })
        assertEquals(300, ok.getOrThrow().count { it.ok }); assertEquals(1, asked.get())
    }

    @Test fun `una cancion borrada no detiene las demas y cancelar avisa al otro lado`() = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
        val files = songs(400); val sender = SendSession("Ana", files); files[3].file.delete()
        val receiver = receiver(tmp.newFolder(), KnownFiles(File(tmp.root, "l")) { emptyList() })
        val (r, _) = connect(server, { receiver.run(it) }, { sender.run(it, {}) { i, _, _, _, _ -> if (i == 50) sender.channel!!.bye() } })
        assertTrue("${r.exceptionOrNull()}", r.exceptionOrNull() is PeerCancelled); assertTrue(receiver.completed in 49..51)
    }

    @Test fun `reconoce canciones de la biblioteca por contenido`() {
        val (a, b) = songs(2).map { it.file }
        val known = KnownFiles(File(tmp.root, "l")) { listOf(a) }
        assertEquals(setOf(a.length()), known.sizes())
        assertTrue(known.has(a.length(), sha256(a))); assertFalse("mismo tamaño, otro contenido", known.has(b.length(), sha256(b)))
        a.delete(); known.sizes(); assertFalse(known.has(b.length(), sha256(b)))
    }
}
