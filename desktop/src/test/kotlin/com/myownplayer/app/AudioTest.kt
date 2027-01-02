package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.playback.*
import com.myownplayer.app.share.FfmpegCheck
import com.myownplayer.app.share.Inspection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Altavoz de mentira que «suena» a la velocidad indicada. */
class FakeOut(private val speed: Int = 20) : AudioOut {
    @Volatile var frames = 0L
    @Volatile var closed = false
    @Volatile private var paused = false
    var peak = 0
    override fun write(data: ByteArray, count: Int) {
        while (paused && !closed) Thread.sleep(2)
        if (closed) return
        for (i in 0 until count - 1 step 2) peak = maxOf(peak, abs((data[i].toInt() and 0xFF) or (data[i + 1].toInt() shl 8)))
        Thread.sleep(count / 4 * 1000L / Ffmpeg.RATE / speed)
        frames += count / 4
    }
    override val played get() = frames
    override fun pause() { paused = true }
    override fun resume() { paused = false }
    override fun drain() = Unit
    override fun close() { closed = true }
}

class AudioTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun sample(name: String) = File(tmp.root, name).apply { if (!exists()) writeBytes(AudioTest::class.java.classLoader.getResourceAsStream("audio/$name")!!.readBytes()) }
    private fun until(text: String, ms: Long = 5000, test: () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!test()) { assertTrue(text, System.nanoTime() < end); Thread.sleep(5) } }

    @Test fun `descodifica todos los formatos`() {
        for (f in AudioFormat.entries) {
            val p = Ffmpeg.decode(sample("a.${f.extensions.first()}"), 0)
            val b = p.inputStream.readAllBytes()
            assertTrue("$f ${b.size}", b.size / 4 * 1000L / Ffmpeg.RATE in 2900..3200)
            assertTrue("$f suena", b.any { it.toInt() !in -2..2 })
            val half = Ffmpeg.decode(sample("a.${f.extensions.first()}"), 2000).inputStream.readAllBytes()
            assertTrue("$f desde la mitad: ${half.size / 192} ms", half.size / 4 * 1000L / Ffmpeg.RATE in 850..1250)
        }
    }

    @Test fun `analiza lo que se recibe`() {
        for (f in AudioFormat.entries) assertEquals(Inspection.Safe(f), FfmpegCheck.inspect(sample("a.${f.extensions.first()}"), "tema.mp3"))
        assertEquals("Contiene video, no es una canción", (FfmpegCheck.inspect(sample("video.mp4"), "tema.m4a") as Inspection.Blocked).reason)
        // Una portada dentro de la canción no es un video.
        val cover = File(tmp.root, "portada.mp3")
        com.myownplayer.app.metadata.tags.AudioTags.write(sample("a.mp3"), cover, emptyMap(), com.myownplayer.app.metadata.tags.CoverChange(javaClass.classLoader.getResourceAsStream("icono.png")!!.readBytes(), "image/png"))
        assertEquals(Inspection.Safe(AudioFormat.MP3), FfmpegCheck.inspect(cover, "tema.mp3"))
        val junk = File(tmp.root, "basura.mp3").apply { writeBytes(Random(1).nextBytes(50_000)) }
        assertTrue(FfmpegCheck.inspect(junk, "tema.mp3") is Inspection.Blocked)
    }

    @Test fun `archivos corruptos no cuelgan ni cierran nada`() {
        val end = System.nanoTime() + 10_000_000_000
        var n = 0
        while (System.nanoTime() < end) {
            val rnd = Random(n)
            val f = AudioFormat.entries[n++ % AudioFormat.entries.size]
            val b = sample("a.${f.extensions.first()}").readBytes()
            repeat(rnd.nextInt(1, 30)) { b[rnd.nextInt(if (rnd.nextBoolean()) minOf(2000, b.size) else b.size)] = rnd.nextInt().toByte() }
            val x = File(tmp.root, "x.${f.extensions.first()}").apply { writeBytes(b) }
            val t = System.nanoTime()
            FfmpegCheck.inspect(x, x.name)
            val checked = System.nanoTime() - t
            assertTrue("$f semilla ${n - 1}: $checked", checked < 8_000_000_000)
            // Al reproducir se puede cortar en cualquier momento, aunque FFmpeg siga calculando.
            val p = Ffmpeg.decode(x, 0)
            val killer = java.util.Timer(true).apply { schedule(object : java.util.TimerTask() { override fun run() { p.destroyForcibly() } }, 500) }
            val block = ByteArray(8192)
            runCatching { while (p.inputStream.read(block) >= 0) Unit }
            killer.cancel(); p.destroyForcibly()
            assertTrue("$f semilla ${n - 1} se puede cortar", p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS))
        }
        println("$n archivos corruptos")
    }

    @Test fun `nombres raros se tratan como archivos`() {
        for (name in listOf("-i.mp3", "http:x.mp3", "concat:a|b.mp3", "%03d.mp3", "día ñ 日本 'x\".mp3").filter { Os.current != Os.WINDOWS || it.none { c -> c in ":|\"" } }) {
            val f = File(tmp.root, name).apply { writeBytes(sample("a.mp3").readBytes()) }
            assertTrue(name, Ffmpeg.decode(f, 0).inputStream.readAllBytes().size > 400_000)
        }
        // Una lista que apunta a otro archivo no debe abrirlo.
        val list = File(tmp.root, "lista.mp3").apply { writeText("#EXTM3U\nfile://${sample("a.wav").path}\n") }
        assertEquals(0, Ffmpeg.decode(list, 0).inputStream.readAllBytes().size)
    }

    @Test fun `una cabecera absurda no retiene el análisis`() {
        val b = sample("a.wav").readBytes(); run { b[24] = 0x80.toByte(); b[25] = 0x3e; b[26] = 0; b[27] = 0x51 }
        val t = System.nanoTime()
        assertTrue(FfmpegCheck.inspect(File(tmp.root, "x.wav").apply { writeBytes(b) }, "x.wav") is Inspection.Blocked)
        assertTrue(System.nanoTime() - t < 8_000_000_000)
    }

    private fun engine(outs: MutableList<FakeOut>, log: MutableList<String>, speed: Int = 20) =
        Engine(Equalizer(Ffmpeg.RATE), { FakeOut(speed).also(outs::add) }, { log += "sigue" }, { log += "fin" }, { _, m, d -> log += "error $d $m" })

    @Test fun `encadena canciones sin cortar la salida`() {
        val outs = CopyOnWriteArrayList<FakeOut>(); val log = CopyOnWriteArrayList<String>()
        val e = engine(outs, log)
        e.play(sample("a.mp3"), 0, false); e.next = sample("a.flac")
        until("pasa a la siguiente") { "sigue" in log }
        e.next = null
        assertTrue("${e.positionMs}", e.positionMs < 500)
        until("termina") { "fin" in log }
        assertEquals(1, outs.size)
        assertTrue(outs[0].frames * 1000 / Ffmpeg.RATE in 5900..6300)
        assertEquals(listOf("sigue", "fin"), log)
    }

    @Test fun `pausa, salto y cambio`() {
        val outs = CopyOnWriteArrayList<FakeOut>(); val log = CopyOnWriteArrayList<String>()
        val e = engine(outs, log, 1)
        e.play(sample("a.ogg"), 1000, true)
        Thread.sleep(150)
        assertEquals(0, outs.size); assertEquals(1000, e.positionMs)
        e.pause(false)
        until("avanza") { e.positionMs > 1200 }
        e.pause(true); Thread.sleep(80); val p = e.positionMs; Thread.sleep(200)
        assertTrue(e.positionMs - p < 30)
        repeat(50) { e.play(sample("a.mp3"), it * 50L, false) }
        until("suena la última") { e.positionMs > 2500 }
        assertTrue(outs.dropLast(1).all { it.closed })
        e.stop()
        assertTrue(log.toString(), log.isEmpty())
        until("sin procesos") { ProcessHandle.current().descendants().noneMatch { it.isAlive && it.info().command().orElse("").contains("ffmpeg") } }
    }

    @Test fun `recupera el permiso de ejecución`() {
        val f = File(tmp.root, "ffmpeg").apply { writeText("x"); setExecutable(false) }
        val r = Ffmpeg.runnable(f, tmp.root)
        assertTrue(r.canExecute()); assertEquals(f, r)
    }

    @Test fun `avisa si no se puede`() {
        val outs = CopyOnWriteArrayList<FakeOut>(); val log = CopyOnWriteArrayList<String>()
        engine(outs, log).play(File(tmp.root, "no.mp3"), 0, false)
        until("error") { log.any { it.startsWith("error false") } }
        val bad = Engine(Equalizer(Ffmpeg.RATE), { error("sin altavoz") }, {}, {}, { _, m, d -> log += "error $d $m" })
        bad.play(sample("a.mp3"), 0, false)
        until("altavoz") { log.any { it.startsWith("error true") } }
    }

    private fun tone(hz: Int, level: Double = .1, set: (Equalizer) -> Unit): Double {
        val n = Ffmpeg.RATE
        val b = ByteArray(n * 4)
        for (i in 0 until n) { val v = (sin(2 * PI * hz * i / n) * level * 32767).toInt(); for (c in 0..1) { b[i * 4 + c * 2] = v.toByte(); b[i * 4 + c * 2 + 1] = (v shr 8).toByte() } }
        Equalizer(Ffmpeg.RATE).also(set).process(b, b.size)
        var sum = 0.0
        for (i in n / 2 until n) { val v = ((b[i * 4].toInt() and 0xFF) or (b[i * 4 + 1].toInt() shl 8)) / 32767.0; sum += v * v }
        return 20 * log10(sqrt(sum / (n / 2)) / (level / sqrt(2.0)))
    }

    @Test fun `el ecualizador sube y baja lo que dice`() {
        for ((i, hz) in Equalizer.BANDS.withIndex()) for (db in listOf(-12, -6, 6, 12)) {
            val got = tone(hz) { it.set(List(10) { b -> if (b == i) db * 100 else 0 }, 0, 1f) }
            assertEquals("$hz Hz $db dB", db.toDouble(), got, 1.0)
        }
        assertEquals(0.0, tone(1000) { it.set(List(10) { 0 }, 0, 1f) }, .01)
        assertEquals(10.0, tone(40) { it.set(emptyList(), 1000, 1f) }, 1.5)
        assertEquals(0.0, tone(4000) { it.set(emptyList(), 1000, 1f) }, .3)
        assertEquals(-12.0, tone(1000) { it.set(emptyList(), 0, .5f) }, .3)
        assertTrue(tone(1000) { it.set(emptyList(), 0, 0f) } < -80)
        // Con la música ya al máximo no debe distorsionar: se limita a 0 dB.
        assertEquals(0.0, tone(1000, .99) { it.set(List(10) { 1200 }, 0, 1f) }, .5)
    }

    @Test fun `la cola no pierde ni repite canciones`() {
        val q = PlayQueue(Random(3))
        val ids = (1L..50L).toList()
        q.set(ids, 7, true)
        val heard = mutableListOf(q.current!!)
        while (true) { q.moveTo(q.following(true) ?: break); heard += q.current!! }
        assertEquals(ids, heard.sorted()); assertEquals(8L, heard[0])
        q.repeat = RepeatMode.ALL; assertNotNull(q.following(true))
        q.repeat = RepeatMode.ONE; assertEquals(q.index, q.following(true)); assertNotEquals(q.index, q.following(false))
        q.repeat = RepeatMode.OFF
        q.set(listOf(1, 2, 3), 0, true); q.add(listOf(9), true)
        assertEquals(9L, q.items[q.following(true)!!])
        q.set(listOf(1, 2, 3), 1, false); q.add(listOf(4), false)
        assertEquals(listOf(1L, 2L, 3L, 4L), q.items)
        assertTrue(q.remove(1)); assertEquals(3L, q.current)
        assertFalse(q.remove(0)); assertEquals(3L, q.current)
        assertTrue(q.remove(1).let { q.remove(0) }); assertNull(q.current)
        // Al azar, nada debe salirse de la lista.
        val r = Random(5)
        repeat(5000) {
            when (r.nextInt(7)) { 0 -> q.add(List(r.nextInt(4)) { r.nextLong(99) }, r.nextBoolean()); 1 -> q.remove(r.nextInt(6)); 2 -> q.shuffle = !q.shuffle; 3 -> q.following(r.nextBoolean())?.let(q::moveTo); 4 -> q.preceding()?.let(q::moveTo); 5 -> q.repeat = RepeatMode.entries.random(r); 6 -> if (q.items.size > 40) q.set(listOf(1), 0, r.nextBoolean()) }
            if (q.items.isNotEmpty()) { assertNotNull(q.current); q.following(false)?.let { assertTrue(it in q.items.indices) } }
        }
    }
}
