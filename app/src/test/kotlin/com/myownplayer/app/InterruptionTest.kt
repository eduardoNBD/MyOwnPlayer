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

/** Cortes de red y cancelaciones en cualquier momento. */
class InterruptionTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun song(mb: Int): File {
        val base = javaClass.classLoader!!.getResourceAsStream("audio/a.wav")!!.readBytes()
        return File(tmp.newFolder(), "a.wav").apply { outputStream().use { o -> o.write(base); repeat(mb) { o.write(ByteArray(1 shl 20)) } } }
    }
    private fun receiver(q: File, stallMs: Int = 25_000) =
        Receiver(q, AudioSignature::inspect, { Long.MAX_VALUE }, { _, _, _ -> true }, { _, _, _ -> "ok" }, { _, _, _, _, _ -> }, stallMs)

    @Test fun `si el otro telefono deja de leer el envio se corta`() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
        val files = listOf(Outgoing(song(40), null))
        CompletableFuture.runAsync { val s = server.accept(); SecureChannel.open(s, false).run { receive(0, 100_000); send(0, """{"accepted":true}""".toByteArray()); receive(0, 1000); send(0, "{}".toByteArray()) } ; Thread.sleep(8000); s.close() }
        val start = System.nanoTime()
        val r = runCatching { Socket(server.inetAddress, server.localPort).use { SendSession("Ana", files, 1000).run(it, {}) { _, _, _, _, _ -> } } }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(r.exceptionOrNull()!!.message!!.contains("dejó de avanzar")); assertTrue("$ms ms", ms < 4000)
    }

    @Test fun `si quien envia enmudece la recepcion se corta y limpia`() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
        val q = tmp.newFolder()
        CompletableFuture.runAsync { Socket(server.inetAddress, server.localPort).use { s -> SecureChannel.open(s, true).run {
            send(0, """{"sender":"X","files":[{"name":"a.mp3","size":9000000}]}""".toByteArray()); receive(0, 1000); send(0, """{"index":0}""".toByteArray()); receive(0, 1000)
            // Goteo: hay datos cada poco, pero casi no avanza.
            repeat(60) { send(1, ByteArray(10)); Thread.sleep(100) }
        } } }
        val r = server.accept().use { s -> runCatching { receiver(q, 1000).run(s) } }
        assertTrue(r.exceptionOrNull()!!.message!!.contains("dejó de avanzar")); assertEquals(0, q.list()!!.size)
    }

    @Test fun `estres con 300 transferencias canceladas no deja hilos ni archivos`() {
        val q = tmp.newFolder(); val files = listOf(Outgoing(song(40), null)); val rnd = Random(3)
        fun guards() = Thread.getAllStackTraces().keys.count { it.name.startsWith("envio") || it.name.startsWith("Timer-") }
        var cancelled = 0
        repeat(300) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                val out = Socket(server.inetAddress, server.localPort); val inp = server.accept()
                val a = CompletableFuture.supplyAsync { runCatching { inp.use { receiver(q).run(it) } } }
                val b = CompletableFuture.supplyAsync { runCatching { out.use { SendSession("Ana", files).run(it, {}) { _, _, _, _, _ -> } } } }
                Thread.sleep(rnd.nextLong(0, 60)); (if (rnd.nextBoolean()) out else inp).close()
                // Ambos lados terminan enseguida, sin importar quién canceló.
                if (a.get(3, TimeUnit.SECONDS).isFailure) cancelled++
                b.get(3, TimeUnit.SECONDS)
            }
        }
        Thread.sleep(300)
        println("canceladas a medias: $cancelled de 300")
        assertTrue(cancelled > 100); assertEquals(0, guards()); assertEquals(0, q.list()!!.size)
    }
}
