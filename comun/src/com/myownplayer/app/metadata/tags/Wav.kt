package com.myownplayer.app.metadata.tags

import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** WAV: un bloque id3 y, a veces, otro LIST INFO más antiguo. */
internal object Wav : Container {
    private class Chunk(val id: String, val start: Long, val size: Long) {
        val isId3 get() = id == "id3 " || id == "ID3 "
    }

    private fun chunks(f: RandomAccessFile): List<Chunk> {
        val out = ArrayList<Chunk>()
        var at = 12L
        while (at + 8 <= f.length() && out.size < 10_000) {
            val h = f.at(at, 8)
            // Quien graba sin saber el final deja un tamaño falso: el bloque llega hasta donde acaba el archivo.
            val size = minOf(h.le32(4), f.length() - at - 8).let { if (it == 0L && h.has("data")) f.length() - at - 8 else it }
            out += Chunk(h.latin(0, 4), at + 8, size)
            at += 8 + size + (size and 1)
        }
        return out
    }

    private fun id3(f: RandomAccessFile, all: List<Chunk>): Id3? = Id3.merge(all.filter { it.isId3 && it.size in 10..MAX_TAG }.take(8)
        .map { f.tag(it.start, it.size) }.filter { Id3.sizeOf(it) != null }.map(Id3::parse))

    private val INFO = mapOf("INAM" to "TITLE", "IART" to "ARTIST", "IPRD" to "ALBUM", "IGNR" to "GENRE", "ICRD" to "DATE", "IPRT" to "TRACKNUMBER", "ITRK" to "TRACKNUMBER")

    private fun isInfo(f: RandomAccessFile, c: Chunk) = c.id == "LIST" && c.size in 4..MAX_TAG && f.at(c.start, 4).has("INFO")

    private fun info(f: RandomAccessFile, c: Chunk): List<Pair<String, ByteArray>> {
        val b = f.tag(c.start, c.size)
        val out = ArrayList<Pair<String, ByteArray>>()
        var at = 4
        while (at + 8 <= b.size) {
            val size = minOf(b.le32(at + 4), b.size - at - 8L).toInt()
            out += b.latin(at, at + 4) to b.copyOfRange(at + 8, at + 8 + size)
            at += 8 + size + (size and 1)
        }
        return out
    }

    private fun infoFields(f: RandomAccessFile, all: List<Chunk>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (c in all) if (isInfo(f, c)) for ((id, data) in info(f, c)) {
            val text = String(data).substringBefore('\u0000').trim()
            if (text.isNotEmpty()) INFO[id]?.let { out.putIfAbsent(it, listOf(text)) }
        }
        return out
    }

    override fun read(f: RandomAccessFile): TagData {
        val all = chunks(f)
        val rate = all.firstOrNull { it.id == "fmt " && it.size >= 16 }?.let { f.tag(it.start, 16).le32(8) } ?: 0
        val data = all.firstOrNull { it.id == "data" }?.size ?: 0
        return TagData(id3(f, all)?.fields.orEmpty().ifEmpty { infoFields(f, all) }, if (rate > 0) data * 1000 / rate else 0)
    }

    override fun cover(f: RandomAccessFile): ByteArray? = id3(f, chunks(f))?.cover()

    override fun write(f: RandomAccessFile, out: OutputStream, change: Change) {
        val all = chunks(f)
        if (all.none { it.id == "data" }) throw IOException("WAV sin audio")
        val old = id3(f, all) ?: Id3(4, emptyList())
        val seed = if (old.fields.isEmpty()) infoFields(f, all).filterKeys { !change.replaces(it) }.mapValues { it.value.first() } else emptyMap()
        val tag = old.with(Change(seed, null)).with(change).toBytes(0)
        val lists = all.filter { isInfo(f, it) }.associateWith { c ->
            val kept = info(f, c).mapNotNull { (id, data) ->
                val key = INFO[id]
                if (key == null || key !in change.fields) id to data
                else change.fields[key]?.takeIf(String::isNotEmpty)?.let { id to it.toByteArray() + byteArrayOf(0) }
            }
            bytes { write("INFO".latin()); for ((id, d) in kept) { write(id.latin()); write(le32(d.size.toLong())); write(d); if (d.size % 2 == 1) write(0) } }
        }
        val kept = all.filterNot { it.isId3 }
        val total = 4 + (kept.map { lists[it]?.size?.toLong() ?: it.size } + tag.size.toLong()).sumOf { 8 + it + (it and 1) }
        if (total > 0xFFFFFFFFL) throw IOException("El archivo es demasiado grande")
        out.write("RIFF".latin() + le32(total) + "WAVE".latin())
        for (c in kept) {
            val size = lists[c]?.size?.toLong() ?: c.size
            out.write(c.id.latin() + le32(size))
            lists[c]?.let(out::write) ?: f.copy(c.start, c.start + c.size, out)
            if (size and 1 == 1L) out.write(0)
        }
        out.write("id3 ".latin() + le32(tag.size.toLong()))
        out.write(tag)
        if (tag.size % 2 == 1) out.write(0)
    }

    override fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit) {
        for (c in chunks(f)) if (c.id == "data" || c.id == "fmt ") f.forRange(c.start, c.start + c.size, use)
    }
}
