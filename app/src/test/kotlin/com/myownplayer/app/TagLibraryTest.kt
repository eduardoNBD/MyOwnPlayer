package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.metadata.tags.AudioTags
import com.myownplayer.app.metadata.tags.CoverChange
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class TagLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun bytes(f: AudioFormat) = javaClass.classLoader!!.getResourceAsStream("audio/a.${f.extensions.first()}")!!.readBytes()
    private fun file(f: AudioFormat, b: ByteArray = bytes(f)) = tmp.newFile("${n++}.${f.extensions.first()}").apply { writeBytes(b) }
    private var n = 0
    private val writable = AudioFormat.entries - AudioFormat.AAC
    private fun File.edit(fields: Map<String, String?>, cover: CoverChange? = null) =
        tmp.newFile("${n++}.$extension").also { AudioTags.write(this, it, fields, cover) }
    private fun File.one(key: String) = AudioTags.read(this).fields[key]?.joinToString("|")
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 13, 10, 26, 10) + Random(1).nextBytes(200_000)

    private val all = mapOf("TITLE" to "Ñandú 日本語 🎵", "ARTIST" to "Año", "ALBUM" to "Álbum", "GENRE" to "Rock", "DATE" to "1999", "TRACKNUMBER" to "7/12",
        "LYRICS" to "[00:01.00]Corazón\n[00:02.00]日本語")

    @Test fun `escribe, conserva y borra en cada formato`() {
        for (f in writable) {
            val original = file(f)
            assertEquals("$f", "Prueba", original.one("TITLE"))
            val a = original.edit(all, CoverChange(png, "image/png"))
            for ((k, v) in all) assertEquals("$f $k", v, a.one(k))
            assertArrayEquals("$f", png, AudioTags.cover(a))
            assertTrue("$f", AudioTags.read(a).durationMs in 2900..3200)
            val b = a.edit(mapOf("TITLE" to "Otro", "LYRICS" to null))
            assertEquals("$f", all - "LYRICS" + ("TITLE" to "Otro"), AudioTags.read(b).fields.mapValues { it.value.single() }.filterKeys { it in all })
            assertArrayEquals("$f", png, AudioTags.cover(b))
            val c = b.edit(all.mapValues { null }, CoverChange(null))
            assertTrue("$f ${AudioTags.read(c).fields}", AudioTags.read(c).fields.keys.none { it in all })
            assertNull("$f", AudioTags.cover(c))
            assertArrayEquals("$f", AudioTags.audioHash(original), AudioTags.audioHash(c))
            // Editar muchas veces no debe hacer crecer el archivo.
            var d = a
            repeat(5) { d = d.edit(mapOf("TITLE" to "Otro")) }
            assertEquals("$f", d.length(), d.edit(mapOf("TITLE" to "Otro")).length())
        }
    }

    @Test fun `M4A por fragmentos`() {
        val f = file(AudioFormat.M4A, javaClass.classLoader!!.getResourceAsStream("audio/fragmentos.m4a")!!.readBytes())
        assertEquals("Prueba", f.one("TITLE"))
        assertTrue(AudioTags.read(f).durationMs in 2900..3200)
        val g = f.edit(all, CoverChange(png, "image/png"))
        assertEquals(all["TITLE"], g.one("TITLE"))
        assertTrue(AudioTags.read(g).durationMs in 2900..3200)
        // El índice final debe seguir señalando el principio de cada fragmento.
        val b = g.readBytes()
        val t = String(b, Charsets.ISO_8859_1).lastIndexOf("tfra") + 4
        fun n(at: Int, size: Int) = (0 until size).fold(0L) { x, i -> (x shl 8) or (b[at + i].toLong() and 0xFF) }
        val wide = if (b[t] == 1.toByte()) 8 else 4
        val count = n(t + 12, 4).toInt()
        assertTrue(count > 1)
        for (i in 0 until count) assertEquals("moof", String(b, n(t + 16 + i * (2 * wide + 3) + wide, wide).toInt() + 4, 4))
    }

    @Test fun `el AAC suelto no se toca`() {
        val f = file(AudioFormat.AAC)
        assertFalse(AudioTags.canWrite(f))
        assertThrows(java.io.IOException::class.java) { f.edit(all) }
    }

    private fun size(n: Int) = ByteArray(4) { (n shr (21 - 7 * it) and 127).toByte() }
    private fun be(n: Int) = ByteArray(4) { (n shr (24 - 8 * it)).toByte() }
    private fun id3(version: Int, body: ByteArray, flags: Int = 0) = "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, flags.toByte()) + size(body.size) + body
    private val audio by lazy { bytes(AudioFormat.MP3).let { it.drop(10 + ((it[8].toInt() shl 7) or it[9].toInt())).toByteArray() } }
    private fun frame(id: String, data: ByteArray, flags: Int = 0) = id.toByteArray() + be(data.size) + byteArrayOf(0, flags.toByte()) + data
    private fun latin(s: String) = byteArrayOf(0) + s.toByteArray(Charsets.ISO_8859_1)

    @Test fun `variantes antiguas de ID3`() {
        val v22 = file(AudioFormat.MP3, id3(2, "TT2".toByteArray() + byteArrayOf(0, 0, 5) + latin("Hola") + "PIC".toByteArray() +
            byteArrayOf(0, 0, 9, 0) + "PNG".toByteArray() + byteArrayOf(3, 0, 1, 2, 3)) + audio)
        assertEquals("Hola", v22.one("TITLE"))
        assertArrayEquals(byteArrayOf(1, 2, 3), AudioTags.cover(v22))
        v22.edit(mapOf("ARTIST" to "Ñu")).let { assertEquals("Hola", it.one("TITLE")); assertEquals("Ñu", it.one("ARTIST")); assertArrayEquals(byteArrayOf(1, 2, 3), AudioTags.cover(it)) }

        val packed = java.io.ByteArrayOutputStream().also { o -> java.util.zip.DeflaterOutputStream(o).use { it.write(latin("Comprimido")) } }.toByteArray()
        assertEquals("Comprimido", file(AudioFormat.MP3, id3(3, frame("TIT2", be(11) + packed, 0x80)) + audio).one("TITLE"))

        // UTF-16 con FF 00 protegido: la marca FF FE queda como FF 00 FE no, pero «ÿ» sí lo necesita.
        val text = byteArrayOf(1, -1, -2, -1, 0, 65, 0)
        val protected = byteArrayOf(1, -1, -2, -1, 0, 0, 65, 0)
        assertEquals("ÿA", file(AudioFormat.MP3, id3(3, "TIT2".toByteArray() + be(text.size) + byteArrayOf(0, 0) + protected, 0x80) + audio).one("TITLE"))
        assertEquals("ÿA", file(AudioFormat.MP3, id3(4, frame("TIT2", protected, 2)) + audio).one("TITLE"))

        val mixed = file(AudioFormat.MP3, id3(3, frame("TT2\u0000", latin("Hola")) + frame("PIC\u0000", byteArrayOf(0) + "JPG".toByteArray() + byteArrayOf(3, 0, 7, 8)) + frame("TP1 ", latin("Yo"))) + audio)
        assertEquals("Hola Yo", mixed.one("TITLE") + " " + mixed.one("ARTIST"))
        assertArrayEquals(byteArrayOf(7, 8), AudioTags.cover(mixed.edit(mapOf("ALBUM" to "B"))))

        // iTunes escribía en la 2.4 tamaños sin convertir.
        val long = "x".repeat(299)
        assertEquals(long, file(AudioFormat.MP3, id3(4, frame("TIT2", latin(long)) + frame("TPE1", latin("A"))) + audio).one("TITLE"))

        val genres = mapOf("(17)" to "Rock", "17" to "Rock", "(17)Rock duro" to "Rock duro", "(4)(5)" to "Disco|Funk", "((raro)" to "(raro)", "Salsa" to "Salsa")
        for ((raw, shown) in genres) assertEquals(raw, shown, file(AudioFormat.MP3, id3(3, frame("TCON", latin(raw))) + audio).one("GENRE"))
        val two = file(AudioFormat.MP3, id3(3, frame("TIT2", latin("Nuevo"))) + id3(3, frame("TIT2", latin("Viejo")) + frame("TALB", latin("Disco"))) + audio)
        assertEquals("Nuevo Disco", two.one("TITLE") + " " + two.one("ALBUM"))
        assertEquals("Disco", two.edit(mapOf("TITLE" to "Z")).one("ALBUM"))
    }

    @Test fun `no pierde lo que no conoce`() {
        val odd = frame("PRIV", byteArrayOf(1, 2, 3)) + frame("TXXX", latin("replaygain") + byteArrayOf(0) + "-3 dB".toByteArray()) + frame("TPE2", latin("Varios"))
        val secret = frame("TCOM", byteArrayOf(9, 9, 9), 0x40) // cifrado
        val b = file(AudioFormat.MP3, id3(3, odd + secret) + audio).edit(mapOf("TITLE" to "T")).readBytes()
        val text = String(b, Charsets.ISO_8859_1)
        for (part in listOf(odd, secret)) assertTrue(text.contains(String(part, Charsets.ISO_8859_1)))
    }

    @Test fun `sin ID3v2 usa y actualiza ID3v1`() {
        val v1 = ByteArray(128).also { "TAG".toByteArray().copyInto(it); "Viejo".toByteArray().copyInto(it, 3); "Grupo".toByteArray().copyInto(it, 33); it[127] = 17 }
        val f = file(AudioFormat.MP3, audio + v1)
        assertEquals("Viejo Grupo Rock", listOf("TITLE", "ARTIST", "GENRE").joinToString(" ") { f.one(it)!! })
        val g = f.edit(mapOf("TITLE" to "Nuevo"))
        assertEquals("Nuevo Grupo", g.one("TITLE") + " " + g.one("ARTIST"))
        assertTrue(String(g.readBytes().takeLast(128).toByteArray()).startsWith("TAGNuevo\u0000"))
        assertTrue(AudioTags.read(g.edit(mapOf("TITLE" to null, "ARTIST" to null, "GENRE" to null))).fields.isEmpty())
    }

    /** Archivos dañados: nunca un error que no sea IOException, ni una espera larga, ni un audio distinto. */
    @Test fun `archivos mutados`() {
        val seeds = (writable + AudioFormat.AAC).map { f -> f to (if (f in writable) file(f).edit(all, CoverChange(png.copyOf(300), "image/png")).readBytes() else bytes(f)) }
        val target = tmp.newFile("salida")
        val limit = System.nanoTime() + 8_000_000_000
        var count = 0
        var slowest = 0L
        while (System.nanoTime() < limit) {
            val rnd = Random(count)
            val (format, good) = seeds[count % seeds.size]
            val b = if (rnd.nextInt(6) == 0) good.copyOf(rnd.nextInt(1, good.size)) else good.copyOf()
            repeat(rnd.nextInt(1, 8)) {
                val zone = minOf(b.size, if (rnd.nextBoolean()) 300 else 4000)
                val at = if (rnd.nextInt(3) == 0) b.size - 1 - rnd.nextInt(zone) else rnd.nextInt(zone)
                if (rnd.nextInt(3) == 0) for (i in at until minOf(at + 4, b.size)) b[i] = if (rnd.nextBoolean()) -1 else 0 else b[at] = rnd.nextInt().toByte()
            }
            val f = File(tmp.root, "m.${format.extensions.first()}").apply { writeBytes(b) }
            val t = System.nanoTime()
            try {
                AudioTags.read(f); AudioTags.cover(f)
                try { AudioTags.write(f, target, mapOf("TITLE" to "x"), if (count % 2 == 0) CoverChange(png.copyOf(50)) else null) } catch (_: java.io.IOException) { }
            } catch (e: Throwable) { throw AssertionError("semilla $count $format", e) }
            slowest = maxOf(slowest, (System.nanoTime() - t) / 1_000_000)
            count++
        }
        println("$count archivos mutados, el más lento $slowest ms")
        assertTrue("$slowest ms", slowest < 2000)
    }

    @Test fun `tamaños falsos no agotan la memoria ni el tiempo`() {
        val huge = ByteArray(4) { -1 }
        val bombs = listOf(
            AudioFormat.MP3 to id3(3, "TIT2".toByteArray() + huge + ByteArray(20)) + audio,
            AudioFormat.MP3 to "ID3".toByteArray() + byteArrayOf(4, 0, 0, 127, 127, 127, 127) + audio,
            AudioFormat.MP3 to id3(3, frame("TIT2", huge + java.io.ByteArrayOutputStream().also { o -> java.util.zip.DeflaterOutputStream(o).use { z -> repeat(3000) { z.write(ByteArray(65536)) } } }.toByteArray(), 0x80)) + audio,
            AudioFormat.M4A to (be(16) + "ftypM4A ".toByteArray() + be(0) + ByteArray(0)).let { it + (1..50_000).fold(java.io.ByteArrayOutputStream()) { o, i -> o.apply { write(be((50_001 - i) * 8 + 8)); write("moov".toByteArray()) } }.toByteArray() + ByteArray(8) },
        )
        for ((f, b) in bombs) {
            val x = file(f, b)
            val t = System.nanoTime()
            AudioTags.read(x); AudioTags.cover(x)
            runCatching { x.edit(mapOf("TITLE" to "x")) }.exceptionOrNull()?.let { assertTrue("$it", it is java.io.IOException) }
            assertTrue("$f", System.nanoTime() - t < 3_000_000_000)
        }
    }
}
