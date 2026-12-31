package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.metadata.Lrc
import com.myownplayer.app.share.*
import com.myownplayer.app.youtube.YouTubeLink
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Ataques reproducibles contra las entradas que controla un tercero. */
class AttackTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun audio(n: String) = javaClass.classLoader!!.getResourceAsStream("audio/$n")!!.readBytes()
    private fun millis(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }

    private fun <T> serve(server: (Socket) -> T, attacker: (Socket) -> Unit, seconds: Long = 25): Result<T> =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { s ->
            val a = CompletableFuture.supplyAsync { runCatching { s.accept().use(server) } }
            CompletableFuture.runAsync { runCatching { Socket(s.inetAddress, s.localPort).use(attacker) } }
            a.get(seconds, TimeUnit.SECONDS)
        }

    private fun receiver() = Receiver(tmp.newFolder(), AudioSignature::inspect, { Long.MAX_VALUE }, { _, _, _ -> true }, { _, _, _ -> "ok" }, { _, _, _, _, _ -> })

    @Test fun `texto compartido enorme no congela la app`() {
        val text = "youtube.com/watch?".repeat(15_000)
        assertTrue(millis { YouTubeLink.videoId(text) } < 500)
    }

    @Test fun `letra maliciosa no congela la app`() {
        val text = "[00:01]".repeat(28_000)
        val ms = millis { Lrc.parse(text) }
        assertTrue("$ms ms", ms < 500)
    }

    @Test fun `un goteo de bytes no bloquea la recepcion`() {
        // Un byte por segundo: cada lectura cumple su límite, pero el saludo nunca acaba.
        val r = serve({ receiver().run(it) }, { s ->
            val o = DataOutputStream(s.getOutputStream()); o.writeInt(0x4D4F5032); o.writeInt(512)
            repeat(512) { o.write(1); Thread.sleep(1000) }
        })
        assertTrue(r.isFailure)
    }

    @Test fun `respuestas gigantes del receptor se recortan`() {
        val f = File(tmp.newFolder(), "a.mp3").apply { writeBytes(audio("a.mp3")) }
        val r = serve({ SendSession("Ana", listOf(Outgoing(f, null))).run(it, {}) { _, _, _, _, _ -> } }, { s ->
            SecureChannel.open(s, false).run {
                receive(0, 1 shl 20); send(0, """{"accepted":true}""".toByteArray()); receive(0, 1000); send(0, "{}".toByteArray())
                var left = f.length(); while (left > 0) left -= receive(1, 1 shl 16).size
                receive(0, 1000); send(0, """{"name":"${"x".repeat(1_000_000)}","ok":true,"message":"${"y".repeat(1_000_000)}"}""".toByteArray())
            }
        }).getOrThrow().single()
        assertTrue(r.name.length <= 200 && r.message.length <= 200)
    }

    @Test fun `clave fuera de la curva se rechaza`() {
        val good = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public.encoded
        for (bad in listOf(good.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }, good.copyOf().also { it.fill(0, it.size - 64) }, ByteArray(91))) {
            val r = serve({ SecureChannel.open(it, false) }, { s ->
                val o = DataOutputStream(s.getOutputStream()); val i = DataInputStream(s.getInputStream())
                fun w(b: ByteArray) { o.writeInt(b.size); o.write(b) }
                val nonce = ByteArray(32)
                o.writeInt(0x4D4F5032); w(java.security.MessageDigest.getInstance("SHA-256").digest(bad + nonce)); w(bad); w(nonce); i.readAllBytes()
            })
            assertTrue(r.isFailure)
        }
    }

    @Test fun `cambiar la clave despues del compromiso se detecta`() {
        val r = serve({ SecureChannel.open(it, false) }, { s ->
            val o = DataOutputStream(s.getOutputStream()); fun w(b: ByteArray) { o.writeInt(b.size); o.write(b) }
            val k = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public.encoded
            o.writeInt(0x4D4F5032); w(ByteArray(32)); w(k); w(ByteArray(32)); s.getInputStream().readAllBytes()
        })
        assertTrue(r.exceptionOrNull()!!.message!!.contains("identidad"))
    }

    @Test fun `mensajes alterados o repetidos se rechazan`() {
        for (replay in listOf(true, false)) {
            var first = ByteArray(0)
            val r = serve({ c -> SecureChannel.open(c, false).run { receive(0, 100); receive(0, 100) } }, { s ->
                // Un intermediario que ve los bytes: captura el primer mensaje y lo reenvía o altera.
                val spy = object : Socket() {
                    val out = object : java.io.OutputStream() {
                        val all = java.io.ByteArrayOutputStream()
                        override fun write(b: Int) { all.write(b); s.getOutputStream().write(b) }
                        override fun write(b: ByteArray, o: Int, n: Int) { all.write(b, o, n); s.getOutputStream().write(b, o, n) }
                    }
                    override fun getInputStream() = s.getInputStream()
                    override fun getOutputStream() = out
                }
                val ch = SecureChannel.open(spy, true); spy.out.all.reset()
                ch.send(0, "hola".toByteArray()); first = spy.out.all.toByteArray()
                if (!replay) first[first.size - 1] = (first.last() + 1).toByte()
                s.getOutputStream().write(first); s.getOutputStream().flush(); Thread.sleep(300)
            })
            assertTrue(r.exceptionOrNull() is javax.crypto.AEADBadTagException)
        }
    }

    @Test fun `nombres hostiles caben en el sistema de archivos`() {
        for (n in listOf("日".repeat(300), "😀".repeat(300), "a😀".repeat(300), "x".repeat(300), "a\u0000b\n", "/", "..", ".mp3", "CON")) {
            val s = safeName("$n.mp3", AudioFormat.MP3)
            assertTrue(s, ".$s.mop-tmp (99)".toByteArray().size <= 255 && '/' !in s && !s.startsWith("."))
            assertFalse("carácter partido", s.toByteArray().decodeToString().contains('?'))
        }
    }

    @Test fun `el analizador resiste archivos mutados`() {
        val rnd = Random(7)
        val file = File(tmp.newFolder(), "x")
        for (f in AudioFormat.entries) {
            val base = audio("a.${f.extensions.first()}")
            repeat(400) {
                val b = base.copyOf(if (it % 4 == 0) rnd.nextInt(base.size) else base.size)
                repeat(rnd.nextInt(1, 12)) { if (b.isNotEmpty()) b[rnd.nextInt(minOf(b.size, 300))] = rnd.nextInt().toByte() }
                file.writeBytes(b); AudioSignature.inspect(file, "x.${f.extensions.first()}")
            }
        }
    }
}
