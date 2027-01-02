package com.myownplayer.app.metadata.tags

import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Base64

/** Comentarios «CLAVE=valor» que comparten FLAC, Ogg Vorbis y Opus. Lo que no se edita se conserva byte a byte. */
internal class Comments(private val vendor: ByteArray, private val entries: List<ByteArray>) {
    private fun key(e: ByteArray) = e.indexOf('='.code.toByte()).let { if (it < 0) "" else e.latin(0, it).uppercase() }
    private fun value(e: ByteArray) = String(e, key(e).length + 1, e.size - key(e).length - 1)

    val isEmpty get() = entries.isEmpty()

    val fields: Map<String, List<String>> by lazy {
        entries.filter { key(it).let { k -> k.isNotEmpty() && k != PICTURE && k != "COVERART" } }.groupBy(::key, ::value)
            .mapValues { (_, v) -> v.filter(String::isNotEmpty) }.filterValues { it.isNotEmpty() }
    }

    fun cover(): ByteArray? {
        val pictures = entries.filter { key(it) == PICTURE }.mapNotNull { runCatching { Picture.parse(Base64.getMimeDecoder().decode(value(it))) }.getOrNull() }
        return Picture.best(pictures)
            ?: entries.firstOrNull { key(it) == "COVERART" }?.let { runCatching { Base64.getMimeDecoder().decode(value(it)) }.getOrNull() }
    }

    fun with(change: Change, embedCover: Boolean): Comments {
        val kept = entries.filterNot { e -> key(e).let { change.replaces(it) || (change.cover != null && (it == PICTURE || it.startsWith("COVERART"))) } }
        val added = change.fields.filterValues { !it.isNullOrEmpty() }.map { (k, v) -> "$k=$v".toByteArray() }
        val picture = if (embedCover) change.cover?.data?.let { "$PICTURE=".latin() + Base64.getEncoder().encode(Picture.toBytes(it, change.cover.mime)) } else null
        return Comments(vendor, kept + added + listOfNotNull(picture))
    }

    fun toBytes() = bytes {
        write(le32(vendor.size.toLong())); write(vendor); write(le32(entries.size.toLong()))
        for (e in entries) { write(le32(e.size.toLong())); write(e) }
    }

    companion object {
        private const val PICTURE = "METADATA_BLOCK_PICTURE"
        val EMPTY = Comments("MyOwnPlayer".latin(), emptyList())

        fun parse(b: ByteArray, from: Int = 0): Comments {
            var at = from
            fun take(): ByteArray {
                if (at + 4 > b.size) throw IOException("Comentarios incompletos")
                val n = b.le32(at)
                if (n > b.size - at - 4) throw IOException("Comentarios incompletos")
                return b.copyOfRange(at + 4, at + 4 + n.toInt()).also { at += 4 + it.size }
            }
            val vendor = take()
            if (at + 4 > b.size) return Comments(vendor, emptyList())
            val count = b.le32(at)
            at += 4
            val out = ArrayList<ByteArray>()
            while (out.size < count) out += take()
            return Comments(vendor, out)
        }
    }
}

/** Imagen en el formato de FLAC, que Ogg reutiliza. */
internal class Picture(val type: Int, val data: ByteArray) {
    companion object {
        fun best(all: List<Picture>) = (all.firstOrNull { it.type == 3 } ?: all.firstOrNull())?.data

        fun parse(b: ByteArray): Picture {
            val description = 8 + b.be32(4)
            if (description + 4 > b.size) throw IOException("Imagen incompleta")
            val size = description + 4 + b.be32(description.toInt()) + 16
            if (size + 4 > b.size) throw IOException("Imagen incompleta")
            val data = size.toInt() + 4
            val end = minOf(data + b.be32(data - 4), b.size.toLong()).toInt()
            val mime = b.latin(8, description.toInt())
            return Picture(if (mime == "-->") throw IOException("Es un enlace") else b.be32(0).toInt(), b.copyOfRange(data, end))
        }

        fun toBytes(data: ByteArray, mime: String) =
            be32(3) + be32(mime.length.toLong()) + mime.latin() + ByteArray(20) + be32(data.size.toLong()) + data
    }
}

internal object Flac : Container {
    private class Block(val type: Int, val start: Long, val size: Int)
    private class Layout(val start: Long, val blocks: List<Block>, val audio: Long)

    private fun layout(f: RandomAccessFile): Layout {
        var at = 0L
        for (i in 0 until 8) at += Id3.sizeOf(f.at(at, 10)) ?: break
        val start = at
        if (!f.at(at, 4).has("fLaC")) throw IOException("No es FLAC")
        at += 4
        val blocks = ArrayList<Block>()
        while (true) {
            val h = f.tag(at, 4)
            val b = Block(h.u8(0) and 127, at + 4, h.be24(1))
            at += 4 + b.size
            if (at > f.length() || b.type == 127 || blocks.size > 10_000) throw IOException("Bloques de FLAC dañados")
            blocks += b
            if (h.u8(0) > 127) return Layout(start, blocks, at)
        }
    }

    private fun comments(f: RandomAccessFile, l: Layout) =
        l.blocks.firstOrNull { it.type == 4 }?.let { Comments.parse(f.tag(it.start, it.size.toLong())) } ?: Comments.EMPTY

    private fun id3(f: RandomAccessFile, l: Layout): Id3? = if (l.start == 0L || l.start > MAX_TAG) null else Id3.parse(f.tag(0, l.start))

    override fun read(f: RandomAccessFile): TagData {
        val l = layout(f)
        val info = l.blocks.firstOrNull { it.type == 0 && it.size >= 18 }?.let { f.tag(it.start, 18) }
        val hz = info?.let { it.be24(10) shr 4 } ?: 0
        val samples = info?.let { it.be64(10) and 0xFFFFFFFFFL } ?: 0
        val c = comments(f, l)
        return TagData(if (c.isEmpty) id3(f, l)?.fields.orEmpty() else c.fields, if (hz > 0) samples * 1000 / hz else 0)
    }

    override fun cover(f: RandomAccessFile): ByteArray? {
        val l = layout(f)
        val all = l.blocks.filter { it.type == 6 }.take(50).mapNotNull { b -> runCatching { Picture.parse(f.tag(b.start, b.size.toLong())) }.getOrNull() }
        return Picture.best(all) ?: comments(f, l).cover() ?: id3(f, l)?.cover()
    }

    override fun write(f: RandomAccessFile, out: OutputStream, change: Change) {
        val l = layout(f)
        var c = comments(f, l)
        if (c.isEmpty) c = c.with(Change(id3(f, l)?.fields.orEmpty().mapValues { it.value.joinToString(", ") }, null), false)
        else f.copy(0, l.start, out)
        out.write("fLaC".latin())
        fun block(type: Int, data: ByteArray) {
            if (data.size >= 1 shl 24) throw IOException("La imagen o la letra es demasiado grande para FLAC")
            out.write(type); out.write(be24(data.size)); out.write(data)
        }
        for (b in l.blocks) if (b.type != 1 && b.type != 4 && !(b.type == 6 && change.cover != null)) block(b.type, f.tag(b.start, b.size.toLong()))
        block(4, c.with(change, false).toBytes())
        change.cover?.data?.let { block(6, Picture.toBytes(it, change.cover.mime)) }
        block(1 or 0x80, ByteArray(1024))
        f.copy(l.audio, f.length(), out)
    }

    override fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit) {
        val l = layout(f)
        l.blocks.firstOrNull { it.type == 0 }?.let { b -> f.tag(b.start, b.size.toLong()).let { use(it, it.size) } }
        f.forRange(l.audio, f.length(), use)
    }
}

/** Ogg Vorbis, Opus y FLAC en Ogg: los comentarios son el segundo paquete del flujo. */
internal object Ogg : Container {
    private class Page(val at: Long, val head: ByteArray) {
        val serial = head.le32(14)
        val granule = head.le64(6)
        val body = (27 until head.size).sumOf { head.u8(it) }
        val start = at + head.size
        val end = start + body
        /** El último paquete termina dentro de esta página. */
        val closed = head.size == 27 || head.u8(head.size - 1) < 255
    }

    private fun page(f: RandomAccessFile, at: Long): Page? {
        val h = f.at(at, 27)
        if (h.size < 27 || !h.has("OggS")) return null
        val table = f.at(at + 27, h.u8(26))
        return Page(at, h + table).takeIf { table.size == h.u8(26) && it.end <= f.length() }
    }

    /** Páginas de cabecera tras la primera, hasta donde empieza el audio, y sus paquetes ya unidos. */
    private class Headers(val first: Page, val from: Long, val to: Long, val pages: Int, val packets: List<ByteArray>, val foreign: List<Page>)

    private fun headers(f: RandomAccessFile): Headers {
        val first = page(f, 0) ?: throw IOException("No es Ogg")
        var at = first.end
        // Otros flujos mezclados anuncian su primera página antes de que siga el nuestro.
        while (true) { val p = page(f, at) ?: break; if (p.serial == first.serial) break; at = p.end }
        val from = at
        val packets = ArrayList<ByteArray>()
        val foreign = ArrayList<Page>()
        var open = java.io.ByteArrayOutputStream()
        var total = 0L
        var pages = 0
        while (true) {
            val p = page(f, at) ?: throw IOException("Cabecera Ogg incompleta")
            at = p.end
            if (p.serial != first.serial) { foreign += p; continue }
            if (p.granule != 0L && p.granule != -1L) throw IOException("Cabecera Ogg no válida")
            total += p.body
            if (total > MAX_TAG || ++pages > 100_000) throw IOException("La etiqueta es demasiado grande")
            val body = f.at(p.start, p.body)
            var pos = 0
            for (i in 27 until p.head.size) {
                val n = p.head.u8(i)
                open.write(body, pos, n)
                pos += n
                if (n < 255) { packets += open.toByteArray(); open = java.io.ByteArrayOutputStream() }
            }
            if (p.closed && packets.isNotEmpty()) return Headers(first, from, at, pages, packets, foreign)
        }
    }

    /** Longitud de lo que precede a los comentarios dentro de su paquete. */
    private fun prefix(packet: ByteArray) = when {
        packet.has("\u0003vorbis") -> 7
        packet.has("OpusTags") -> 8
        packet.size > 4 && packet.u8(0) and 127 == 4 -> 4
        else -> throw IOException("Ogg sin comentarios")
    }

    private fun comments(h: Headers) = Comments.parse(h.packets[0], prefix(h.packets[0]))

    override fun read(f: RandomAccessFile): TagData = TagData(comments(headers(f)).fields, runCatching { duration(f) }.getOrDefault(0))

    override fun cover(f: RandomAccessFile): ByteArray? = comments(headers(f)).cover()

    private fun duration(f: RandomAccessFile): Long {
        val first = page(f, 0) ?: return 0
        val id = f.at(first.start, minOf(first.body, 64))
        val opus = id.has("OpusHead")
        val hz = when { opus -> 48000L; id.has("\u0001vorbis") -> id.le32(12); id.has("\u007FFLAC") -> id.be24(27).toLong() shr 4; else -> 0 }
        if (hz == 0L) return 0
        val from = maxOf(0, f.length() - (1 shl 17))
        val tail = f.at(from, 1 shl 17)
        for (i in tail.size - 27 downTo 0) {
            if (!tail.has("OggS", i) || tail.le32(i + 14) != first.serial) continue
            val granule = tail.le64(i + 6)
            if (granule > 0) return (granule - if (opus) id.le16(10) else 0).coerceAtLeast(0) * 1000 / hz
        }
        return 0
    }

    override fun write(f: RandomAccessFile, out: OutputStream, change: Change) {
        val h = headers(f)
        val old = h.packets[0]
        val body = comments(h).with(change, true).toBytes()
        val packet = when (val n = prefix(old)) {
            4 -> if (body.size >= 1 shl 24) throw IOException("La imagen es demasiado grande") else byteArrayOf(old[0]) + be24(body.size) + body
            7 -> old.copyOf(n) + body + byteArrayOf(1)
            else -> old.copyOf(n) + body
        }
        f.copy(0, h.from, out)
        for (p in h.foreign) f.copy(p.at, p.end, out)
        val first = h.first.head.le32(18) + 1
        val pages = paginate(listOf(packet) + h.packets.drop(1), h.first.head, first)
        pages.forEach(out::write)
        val shift = pages.size - h.pages
        var at = h.to
        while (at < f.length()) {
            val p = page(f, at)
            if (shift == 0 || p == null) { f.copy(at, f.length(), out); break } // un resto ilegible se deja como estaba
            if (p.serial != h.first.serial) f.copy(p.at, p.end, out)
            else {
                val b = p.head + f.at(p.start, p.body)
                le32(b.le32(18) + shift).copyInto(b, 18)
                out.write(sign(b))
            }
            at = p.end
        }
    }

    private fun paginate(packets: List<ByteArray>, model: ByteArray, first: Long): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        val table = java.io.ByteArrayOutputStream()
        val body = java.io.ByteArrayOutputStream()
        var continued = false
        var ends = false
        fun flush(open: Boolean) {
            val head = "OggS".latin() + byteArrayOf(0, if (continued) 1 else 0) + (if (ends) ByteArray(8) else ByteArray(8) { -1 }) +
                model.copyOfRange(14, 18) + le32(first + out.size) + ByteArray(4) + byteArrayOf(table.size().toByte())
            out += sign(head + table.toByteArray() + body.toByteArray())
            table.reset(); body.reset()
            continued = open
            ends = false
        }
        for (p in packets) {
            var at = 0
            while (true) {
                val n = minOf(255, p.size - at)
                table.write(n)
                body.write(p, at, n)
                at += n
                if (n < 255) { ends = true; if (table.size() == 255) flush(false); break }
                if (table.size() == 255) flush(true)
            }
        }
        if (table.size() > 0) flush(false)
        return out
    }

    private val crc = IntArray(256) { var r = it shl 24; repeat(8) { _ -> r = if (r < 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }; r }

    private fun sign(page: ByteArray): ByteArray {
        for (i in 22..25) page[i] = 0
        var c = 0
        for (b in page) c = (c shl 8) xor crc[(c ushr 24) xor (b.toInt() and 0xFF)]
        le32(c.toLong() and 0xFFFFFFFFL).copyInto(page, 22)
        return page
    }

    /** Todo salvo los comentarios y la numeración de páginas. */
    override fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit) {
        val h = headers(f)
        f.forRange(h.first.start, h.first.end, use)
        for (p in h.packets.drop(1)) use(p, p.size)
        var at = h.to
        while (at < f.length()) {
            val p = page(f, at) ?: return f.forRange(at, f.length(), use)
            val b = p.head + f.at(p.start, p.body)
            if (p.serial == h.first.serial) for (i in 18..25) b[i] = 0
            use(b, b.size)
            at = p.end
        }
    }
}
