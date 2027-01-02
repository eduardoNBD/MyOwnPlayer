package com.myownplayer.app.metadata.tags

import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** M4A, M4B y ALAC: los metadatos están en moov/udta/meta/ilst. */
internal object Mp4 : Container {
    private class Top(val type: String, val start: Long, val head: Int, val end: Long)
    /** Caja dentro de moov, por su posición en la memoria. */
    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private fun top(f: RandomAccessFile): List<Top> {
        val out = ArrayList<Top>()
        var at = 0L
        while (at + 8 <= f.length()) {
            val h = f.at(at, 16)
            val small = h.be32(0)
            val head = if (small == 1L) 16 else 8
            val size = when (small) { 0L -> f.length() - at; 1L -> if (h.size < 16) -1 else h.be64(8); else -> small }
            if (size < head || size > f.length() - at || out.size > 100_000) throw IOException("Estructura MP4 dañada")
            out += Top(h.latin(4, 8), at, head, at + size)
            at += size
        }
        return out
    }

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var at = from
        while (at + 8 <= to) {
            val size = b.be32(at).let { if (it == 0L) (to - at).toLong() else it }
            if (size < 8 || size > to - at) throw IOException("Estructura MP4 dañada")
            out += Box(b.latin(at + 4, at + 8), at, at + 8, at + size.toInt())
            at += size.toInt()
        }
        return out
    }

    private fun box(type: String, body: ByteArray) = be32(body.size + 8L) + type.latin() + body

    private fun moov(f: RandomAccessFile, all: List<Top>): Pair<Top, ByteArray> {
        val t = all.firstOrNull { it.type == "moov" } ?: throw IOException("MP4 sin índice")
        return t to f.tag(t.start + t.head, t.end - t.start - t.head)
    }

    /** meta suele llevar 4 bytes de versión, pero los archivos de QuickTime no. */
    private fun metaBody(b: ByteArray, meta: Box) = if (b.has("hdlr", meta.body + 4)) meta.body else meta.body + 4

    private fun ilst(b: ByteArray): List<Box> {
        for (udta in boxes(b, 0, b.size)) if (udta.type == "udta") for (meta in lenient(b, udta.body, udta.end)) if (meta.type == "meta")
            boxes(b, metaBody(b, meta), meta.end).firstOrNull { it.type == "ilst" }?.let { return boxes(b, it.body, it.end) }
        return emptyList()
    }

    /** QuickTime permite terminar udta con un entero nulo. */
    private fun lenient(b: ByteArray, from: Int, to: Int) =
        boxes(b, from, if (to - from >= 4 && b.be32(to - 4) == 0L && runCatching { boxes(b, from, to) }.isFailure) to - 4 else to)

    private fun data(b: ByteArray, item: Box) = boxes(b, item.body, item.end).filter { it.type == "data" && it.end - it.body >= 8 }

    private fun key(b: ByteArray, item: Box): String? = when (item.type) {
        "\u00A9nam" -> "TITLE"; "\u00A9ART" -> "ARTIST"; "\u00A9alb" -> "ALBUM"; "\u00A9gen", "gnre" -> "GENRE"
        "\u00A9day" -> "DATE"; "trkn" -> "TRACKNUMBER"; "\u00A9lyr" -> LYRICS
        "----" -> boxes(b, item.body, item.end).firstOrNull { it.type == "name" && it.end - it.body > 4 }
            ?.let { String(b, it.body + 4, it.end - it.body - 4).uppercase() }?.takeIf(::isLyrics)
        else -> null
    }

    private fun values(b: ByteArray, item: Box): List<String> = data(b, item).mapNotNull { d ->
        val at = d.body + 8
        val size = d.end - at
        when {
            item.type == "trkn" -> if (size < 4) null else {
                val total = if (size >= 6) b.be16(at + 4) else 0
                b.be16(at + 2).takeIf { it > 0 }?.let { if (total > 0) "$it/$total" else "$it" }
            }
            item.type == "gnre" -> if (size < 2) null else Genres.name(b.be16(at) - 1)
            b.be24(d.body + 1) == 2 -> String(b, at, size, Charsets.UTF_16BE)
            else -> String(b, at, size)
        }?.takeIf { it.isNotEmpty() }
    }

    override fun read(f: RandomAccessFile): TagData {
        val all = top(f)
        val b = moov(f, all).second
        val fields = LinkedHashMap<String, List<String>>()
        runCatching {
            for (item in ilst(b)) {
                val v = values(b, item)
                if (v.isNotEmpty()) key(b, item)?.let { fields.merge(it, v) { a, c -> if (item.type == "gnre" || it == "GENRE") a else a + c } }
            }
        }
        return TagData(fields, runCatching { duration(b).takeIf { it > 0 } ?: fragments(f, all, b) }.getOrDefault(0))
    }

    private fun duration(b: ByteArray): Long {
        val h = boxes(b, 0, b.size).firstOrNull { it.type == "mvhd" } ?: return 0
        val v1 = b[h.body] == 1.toByte()
        val scale = b.be32(h.body + if (v1) 20 else 12)
        val length = if (v1) b.be64(h.body + 24) else b.be32(h.body + 16)
        return if (scale == 0L || length !in 0 until 0xFFFFFFFFL) 0 else length * 1000 / scale
    }

    /** Un archivo por fragmentos no declara su duración: se suman las muestras de cada uno. */
    private fun fragments(f: RandomAccessFile, all: List<Top>, moov: ByteArray): Long {
        fun child(b: ByteArray, x: Box?, type: String) = x?.let { boxes(b, it.body, it.end).firstOrNull { c -> c.type == type } }
        val children = boxes(moov, 0, moov.size)
        val header = child(moov, child(moov, children.firstOrNull { it.type == "trak" }, "mdia"), "mdhd") ?: return 0
        val scale = moov.be32(header.body + if (moov[header.body] == 1.toByte()) 20 else 12)
        val usual = child(moov, children.firstOrNull { it.type == "mvex" }, "trex")?.let { moov.be32(it.body + 12) } ?: 0
        var total = 0L
        for (x in all) if (x.type == "moof") {
            val b = f.tag(x.start, x.end - x.start)
            val parts = boxes(b, x.head, b.size).firstOrNull { it.type == "traf" }?.let { boxes(b, it.body, it.end) } ?: continue
            val own = parts.firstOrNull { it.type == "tfhd" }?.let { h ->
                val flags = b.be24(h.body + 1)
                if (flags and 8 == 0) null else b.be32(h.body + 8 + (if (flags and 1 != 0) 8 else 0) + (if (flags and 2 != 0) 4 else 0))
            } ?: usual
            for (run in parts) if (run.type == "trun") {
                val flags = b.be24(run.body + 1)
                val count = b.be32(run.body + 4)
                if (flags and 0x100 == 0) { total += count * own; continue }
                val first = run.body + 8 + (if (flags and 1 != 0) 4 else 0) + (if (flags and 4 != 0) 4 else 0)
                val step = 4 * Integer.bitCount(flags and 0xF00)
                if (count * step > run.end - first) return 0
                for (i in 0 until count.toInt()) total += b.be32(first + i * step)
            }
        }
        // Más de un mes no es una canción, sino un archivo dañado.
        return if (scale == 0L) 0 else (total / scale * 1000 + total % scale * 1000 / scale).takeIf { it in 0..2_700_000_000 } ?: 0
    }

    override fun cover(f: RandomAccessFile): ByteArray? {
        val b = moov(f, top(f)).second
        return ilst(b).filter { it.type == "covr" }.firstNotNullOfOrNull { data(b, it).firstOrNull() }?.let { b.copyOfRange(it.body + 8, it.end) }
    }

    private fun item(key: String, value: String): ByteArray? {
        fun text(type: String) = box(type, box("data", be32(1) + be32(0) + value.toByteArray()))
        return when (key) {
            "TITLE" -> text("\u00A9nam"); "ARTIST" -> text("\u00A9ART"); "ALBUM" -> text("\u00A9alb"); "GENRE" -> text("\u00A9gen")
            "DATE" -> text("\u00A9day"); LYRICS -> text("\u00A9lyr")
            "TRACKNUMBER" -> {
                val n = value.split('/').map { it.trim().toIntOrNull()?.coerceIn(0, 65535) ?: 0 }
                if (n[0] == 0) null else box("trkn", box("data", ByteArray(8) + be16(0) + be16(n[0]) + be16(n.getOrElse(1) { 0 }) + be16(0)))
            }
            else -> null
        }
    }

    override fun write(f: RandomAccessFile, out: OutputStream, change: Change) {
        val all = top(f)
        val (t, b) = moov(f, all)
        val items = bytes {
            for (i in ilst(b)) if (key(b, i)?.let(change::replaces) != true && !(i.type == "covr" && change.cover != null)) write(b, i.start, i.end - i.start)
            for ((k, v) in change.fields) if (!v.isNullOrEmpty()) item(k, v)?.let(::write)
            change.cover?.data?.let { write(box("covr", box("data", be32(if (change.cover.mime == "image/png") 14 else 13) + be32(0) + it))) }
        }
        val moov = rebuild(b, box("ilst", items))
        val delta = moov.size - (t.end - t.start)
        if (delta != 0L) shift(moov, t.start, delta)
        f.copy(0, t.start, out)
        out.write(moov)
        // En los archivos por fragmentos también hay posiciones absolutas fuera de moov.
        for (x in all) if (x.start > t.start) {
            if (delta == 0L || (x.type != "moof" && x.type != "mfra")) { f.copy(x.start, x.end, out); continue }
            val b2 = f.tag(x.start, x.end - x.start)
            val boxes = boxes(b2, x.head, b2.size)
            if (x.type == "moof") for (h in boxes.filter { it.type == "traf" }.flatMap { boxes(b2, it.body, it.end) }) {
                if (h.type == "tfhd" && b2.u8(h.body + 3) and 1 != 0) move(b2, h.body + 8, 8, t.start, delta)
            } else for (r in boxes) if (r.type == "tfra") {
                val wide = if (b2[r.body] == 1.toByte()) 8 else 4
                val sizes = b2.u8(r.body + 11)
                val step = 2 * wide + (sizes shr 4 and 3) + (sizes shr 2 and 3) + (sizes and 3) + 3
                val count = b2.be32(r.body + 12)
                if (count * step > r.end - r.body - 16) throw IOException("Índice MP4 dañado")
                for (i in 0 until count.toInt()) move(b2, r.body + 16 + i * step + wide, wide, t.start, delta)
            }
            out.write(b2)
        }
        f.copy(all.last().end, f.length(), out)
    }

    private fun move(b: ByteArray, at: Int, wide: Int, after: Long, delta: Long) {
        val old = if (wide == 4) b.be32(at) else b.be64(at)
        if (old <= after) return
        val new = old + delta
        if (wide == 4 && new > 0xFFFFFFFFL) throw IOException("El archivo es demasiado grande")
        (if (wide == 4) be32(new) else be64(new)).copyInto(b, at)
    }

    /** Devuelve la caja moov completa con la lista nueva en lugar de la anterior. */
    private fun rebuild(b: ByteArray, ilst: ByteArray): ByteArray {
        val hdlr = box("hdlr", ByteArray(8) + "mdirappl".latin() + ByteArray(9))
        var done = false
        fun meta(m: Box?): ByteArray {
            done = true
            if (m == null) return box("meta", ByteArray(4) + hdlr + ilst)
            val from = metaBody(b, m)
            return box("meta", bytes {
                write(b, m.body, from - m.body)
                var placed = false
                for (c in boxes(b, from, m.end)) when (c.type) {
                    "ilst" -> if (!placed) { write(ilst); placed = true }
                    "free" -> Unit
                    else -> write(b, c.start, c.end - c.start)
                }
                if (!placed) write(ilst)
            })
        }
        // La lista se busca igual que al leer: el primer meta que tenga ilst, o si no el primero de iTunes.
        val children = boxes(b, 0, b.size)
        val metas = children.filter { it.type == "udta" }.flatMap { lenient(b, it.body, it.end) }.filter { it.type == "meta" }
        val target = metas.firstOrNull { m -> boxes(b, metaBody(b, m), m.end).any { it.type == "ilst" } } ?: metas.firstOrNull { b.has("mdir", metaBody(b, it) + 16) }
        val home = children.firstOrNull { u -> u.type == "udta" && (target == null || target.start in u.body until u.end) }
        val body = bytes {
            for (c in children) {
                if (c !== home) { write(b, c.start, c.end - c.start); continue }
                write(box("udta", bytes {
                    for (m in lenient(b, c.body, c.end)) if (target != null && m.start == target.start) write(meta(m)) else write(b, m.start, m.end - m.start)
                    if (target == null) write(meta(null))
                }))
            }
            if (!done) write(box("udta", meta(null)))
        }
        return box("moov", body)
    }

    /** Al cambiar el tamaño de moov, el audio que va detrás se mueve y hay que corregir dónde empieza cada trozo. */
    private fun shift(moov: ByteArray, after: Long, delta: Long) {
        fun children(x: Box, type: String) = boxes(moov, x.body, x.end).filter { it.type == type }
        for (table in boxes(moov, 8, moov.size).filter { it.type == "trak" }.flatMap { children(it, "mdia") }.flatMap { children(it, "minf") }
            .flatMap { children(it, "stbl") }.flatMap { boxes(moov, it.body, it.end) }) {
            val wide = when (table.type) { "stco" -> 4; "co64" -> 8; else -> continue }
            val count = moov.be32(table.body + 4)
            if (count * wide > table.end - table.body - 8) throw IOException("Índice MP4 dañado")
            for (i in 0 until count.toInt()) move(moov, table.body + 8 + i * wide, wide, after, delta)
        }
    }

    /** El audio tal como lo encuentra el índice: también detecta un desplazamiento mal corregido. */
    override fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit) {
        val all = top(f)
        val b = moov(f, all).second
        for (t in all) if (t.type == "mdat") f.forRange(t.start + t.head, t.end, use)
        fun children(x: Box, type: String) = boxes(b, x.body, x.end).filter { it.type == type }
        for (table in boxes(b, 0, b.size).filter { it.type == "trak" }.flatMap { children(it, "mdia") }.flatMap { children(it, "minf") }
            .flatMap { children(it, "stbl") }.flatMap { boxes(b, it.body, it.end) }) {
            val wide = when (table.type) { "stco" -> 4; "co64" -> 8; else -> continue }
            val count = minOf(b.be32(table.body + 4), (table.end - table.body - 8L) / wide).toInt()
            for (i in 0 until count) {
                val at = table.body + 8 + i * wide
                val first = f.at(if (wide == 4) b.be32(at) else b.be64(at), 16)
                use(first, first.size)
            }
        }
    }
}
