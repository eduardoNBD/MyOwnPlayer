package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.share.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShareTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun audio(name: String) = javaClass.classLoader!!.getResourceAsStream("audio/$name")!!.readBytes()
    private fun file(name: String, bytes: ByteArray) = File(tmp.newFolder(), name).apply { writeBytes(bytes) }
    private fun zip() = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry("classes.dex")); it.write(ByteArray(500)); it.closeEntry() } }.toByteArray()
    private fun blocked(name: String, bytes: ByteArray) = AudioSignature.inspect(file("x", bytes), name) as? Inspection.Blocked

    @Test fun `acepta cada formato de musica real`() {
        for (f in AudioFormat.entries) {
            val ext = f.extensions.first()
            assertEquals(ext, Inspection.Safe(f), AudioSignature.inspect(file("x", audio("a.$ext")), "cancion.$ext"))
        }
        assertEquals(Inspection.Safe(AudioFormat.OPUS), AudioSignature.inspect(file("x", audio("a.opus")), "a.ogg"))
    }

    @Test fun `bloquea lo que no es musica`() {
        assertNotNull("apk", blocked("a.mp3", zip()))
        assertNotNull("elf", blocked("a.mp3", byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()) + ByteArray(5000) { it.toByte() }))
        assertNotNull("script", blocked("a.mp3", "#!/bin/sh\nrm -rf /\n".repeat(50).toByteArray()))
        assertNotNull("solo cabecera ID3", blocked("a.mp3", "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 0) + zip()))
        assertNotNull("sincronia suelta", blocked("a.mp3", byteArrayOf(-1, -5, -112, 0) + ByteArray(5000) { 7 }))
        assertNotNull("extension", blocked("a.apk", audio("a.mp3")))
        assertEquals("musica con otra extension", Inspection.Safe(AudioFormat.FLAC), AudioSignature.inspect(file("x", audio("a.flac")), "a.mp3"))
        assertEquals("a.flac", safeName("a.mp3", AudioFormat.FLAC))
        assertNotNull("zip pegado", blocked("a.mp3", audio("a.mp3") + zip()))
        assertNotNull("vacio", blocked("a.mp3", ByteArray(0)))
        assertNotNull("ceros", blocked("a.mp3", ByteArray(9000)))
    }

    @Test fun `limpia nombres peligrosos`() {
        assertEquals("evil.mp3", safeName("../../../data/evil.mp3", AudioFormat.MP3))
        assertEquals("evil.mp3", safeName("..\\..\\evil.mp3", AudioFormat.MP3))
        assertEquals("a3pm.mp3", safeName("a\u202E3pm.apk", AudioFormat.MP3))
        assertEquals("Canción.mp3", safeName("...", AudioFormat.MP3))
        assertEquals("a.apk.mp3", safeName("a.apk.mp3", AudioFormat.MP3))
        assertTrue(safeName("x".repeat(5000) + ".flac", AudioFormat.FLAC).length <= 160)
    }

    /** Conecta dos extremos reales por la red local del equipo. */
    private fun <A, B> pair(receive: (Socket) -> A, send: (Socket) -> B): Pair<Result<A>, Result<B>> {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val a = CompletableFuture.supplyAsync { runCatching { server.accept().use(receive) } }
            val b = CompletableFuture.supplyAsync { runCatching { Socket(server.inetAddress, server.localPort).use(send) } }
            return a.get(20, TimeUnit.SECONDS) to b.get(20, TimeUnit.SECONDS)
        }
    }

    private val delivered = mutableMapOf<String, ByteArray>()
    private var codeSeen = ""
    private fun receiver(quarantine: File, accept: Boolean = true, free: Long = Long.MAX_VALUE) = Receiver(
        quarantine, AudioSignature::inspect, { free }, { _, code, _ -> codeSeen = code; accept },
        { f, name, _ -> delivered[name] = f.readBytes(); "ok" }, { _, _, _, _, _ -> },
    )

    @Test fun `entrega la musica y elimina lo demas`() {
        val q = tmp.newFolder("q")
        val flac = audio("a.flac")
        val files = listOf(file("uno.flac", flac), file("virus.mp3", zip()), file("dos.mp3", audio("a.mp3"))).map { Outgoing(it, null) }
        var senderCode = ""
        val (got, sent) = pair({ receiver(q).run(it) }, { SendSession("Ana", files).run(it, { c -> senderCode = c }) { _, _, _, _, _ -> } })
        assertEquals(listOf(true, false, true), got.getOrThrow().map { it.ok })
        assertEquals(got.getOrThrow(), sent.getOrThrow())
        assertEquals(setOf("uno.flac", "dos.mp3"), delivered.keys)
        assertArrayEquals(flac, delivered["uno.flac"])
        assertEquals("la cuarentena queda vacía", 0, q.list()!!.size)
        assertEquals(senderCode, codeSeen)
        assertTrue(senderCode.matches(Regex("\\d{3} \\d{3}")))
    }

    @Test fun `rechazar no transfiere nada`() {
        val (got, sent) = pair({ receiver(tmp.newFolder("q"), accept = false).run(it) }, { SendSession("Ana", listOf(Outgoing(file("a.mp3", audio("a.mp3")), null))).run(it, {}) { _, _, _, _, _ -> } })
        assertTrue(got.getOrThrow().isEmpty()); assertTrue(sent.isFailure); assertTrue(delivered.isEmpty())
    }

    @Test fun `sin espacio se rechaza antes de preguntar`() {
        val (got, sent) = pair({ receiver(tmp.newFolder("q"), free = 1000).run(it) }, { SendSession("Ana", listOf(Outgoing(file("a.mp3", audio("a.mp3")), null))).run(it, {}) { _, _, _, _, _ -> } })
        assertTrue(got.isFailure); assertTrue(sent.exceptionOrNull()!!.message!!.contains("espacio")); assertEquals("", codeSeen)
    }

    private val hello = """{"sender":"X","files":[{"name":"a.mp3","size":100}]}""".toByteArray()

    @Test fun `corta si llegan mas datos de los anunciados`() {
        val q = tmp.newFolder("q")
        val (got, _) = pair({ receiver(q).run(it) }, { s -> SecureChannel.open(s, true).run { send(0, hello); receive(0, 1000); send(0, """{"index":0}""".toByteArray()); receive(0, 1000); send(1, ByteArray(5000)) } })
        assertTrue(got.isFailure); assertTrue(delivered.isEmpty()); assertEquals(0, q.list()!!.size)
    }

    @Test fun `una conexion cortada no deja restos`() {
        val q = tmp.newFolder("q")
        val (got, _) = pair({ receiver(q).run(it) }, { s -> SecureChannel.open(s, true).run { send(0, hello); receive(0, 1000); send(0, """{"index":0}""".toByteArray()); receive(0, 1000); send(1, ByteArray(50)) } })
        assertTrue(got.isFailure); assertTrue(delivered.isEmpty()); assertEquals(0, q.list()!!.size)
    }

    @Test fun `huella incorrecta se descarta`() {
        val mp3 = audio("a.mp3")
        val (got, _) = pair({ receiver(tmp.newFolder("q")).run(it) }, { s ->
            SecureChannel.open(s, true).run {
                send(0, """{"sender":"X","files":[{"name":"a.mp3","size":${mp3.size}}]}""".toByteArray()); receive(0, 1000); send(0, """{"index":0}""".toByteArray()); receive(0, 1000)
                mp3.toList().chunked(60_000).forEach { send(1, it.toByteArray()) }
                send(0, """{"sha256":"00"}""".toByteArray()); receive(0, 1000)
            }
        })
        assertFalse(got.getOrThrow().single().ok); assertTrue(delivered.isEmpty())
    }

    @Test fun `tamano negativo o lista enorme se rechaza`() {
        for (files in listOf("""{"name":"a.mp3","size":-5}""", (1..5001).joinToString(",") { """{"name":"a.mp3","size":5}""" })) {
            val (got, _) = pair({ receiver(tmp.newFolder()).run(it) }, { s -> SecureChannel.open(s, true).run { send(0, """{"sender":"X","files":[$files]}""".toByteArray()); receive(0, 1000) } })
            assertTrue(got.isFailure); assertEquals("", codeSeen)
        }
    }

    @Test fun `un desconocido que no habla el protocolo se descarta`() {
        val (got, _) = pair({ receiver(tmp.newFolder("q")).run(it) }, { it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()) })
        assertTrue(got.isFailure)
    }
}
