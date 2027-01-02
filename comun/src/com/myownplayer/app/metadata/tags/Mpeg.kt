package com.myownplayer.app.metadata.tags

import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** MP3 y AAC: ID3v2 al principio y, al final, quizá APE e ID3v1. */
internal object Mpeg : Container {
    private class Layout(val id3: List<Long>, val start: Long, val end: Long, val apeStart: Long, val apeEnd: Long, val v1: ByteArray?)

    private fun layout(f: RandomAccessFile): Layout {
        val tags = ArrayList<Long>()
        var start = 0L
        while (tags.size < 8) {
            val size = Id3.sizeOf(f.at(start, 10)) ?: break
            tags += start
            start += size
        }
        var end = f.length()
        val v1 = f.at(end - 128, 128).takeIf { it.size == 128 && it.has("TAG") && end - 128 >= start }
        if (v1 != null) end -= 128
        val apeEnd = end
        val foot = f.at(end - 32, 32)
        if (foot.size == 32 && foot.has("APETAGEX")) {
            val size = foot.le32(12) + if (foot.le32(20) and 0x80000000L != 0L) 32 else 0
            if (size in 32..MAX_TAG && end - size >= start) end -= size
        }
        return Layout(tags, start, end, end, apeEnd, v1)
    }

    private fun id3(f: RandomAccessFile, l: Layout): Id3? = Id3.merge(l.id3.map { at ->
        // Un tamaño declarado mayor que el archivo no impide leer lo que sí está.
        Id3.parse(f.at(at, minOf(Id3.sizeOf(f.at(at, 10)) ?: 0, MAX_TAG.toLong()).toInt()))
    })

    private class ApeItem(val key: String, val flags: Long, val data: ByteArray)

    private fun ape(f: RandomAccessFile, l: Layout): List<ApeItem> {
        if (l.apeStart == l.apeEnd) return emptyList()
        val b = f.tag(l.apeStart, l.apeEnd - l.apeStart)
        var at = if (b.has("APETAGEX")) 32 else 0
        val out = ArrayList<ApeItem>()
        while (at + 9 < b.size - 32) {
            val size = b.le32(at)
            var key = at + 8
            while (key < b.size - 32 && b[key] != 0.toByte()) key++
            if (size > b.size - 32 - key - 1) break
            out += ApeItem(b.latin(at + 8, key), b.le32(at + 4), b.copyOfRange(key + 1, key + 1 + size.toInt()))
            at = key + 1 + size.toInt()
        }
        return out
    }

    private fun apeKey(key: String) = when (val k = key.uppercase()) { "YEAR" -> "DATE"; "TRACK" -> "TRACKNUMBER"; else -> k }

    private fun apeFields(items: List<ApeItem>) = items.filter { it.flags and 6 == 0L && it.data.isNotEmpty() }
        .associate { apeKey(it.key) to String(it.data).split('\u0000').filter(String::isNotEmpty) }.filterValues { it.isNotEmpty() }

    private fun v1Fields(b: ByteArray?): Map<String, List<String>> {
        if (b == null) return emptyMap()
        fun text(from: Int, to: Int) = b.latin(from, to).substringBefore('\u0000').trim()
        return mapOf(
            "TITLE" to text(3, 33), "ARTIST" to text(33, 63), "ALBUM" to text(63, 93), "DATE" to text(93, 97),
            "TRACKNUMBER" to if (b.u8(125) == 0 && b.u8(126) != 0) "${b.u8(126)}" else "", "GENRE" to Genres.name(b.u8(127)).orEmpty(),
        ).filterValues { it.isNotEmpty() }.mapValues { listOf(it.value) }
    }

    /** Lo que dicen las etiquetas del final, para cuando no hay ID3v2 con datos. */
    private fun tail(f: RandomAccessFile, l: Layout) = apeFields(ape(f, l)).ifEmpty { v1Fields(l.v1) }

    override fun read(f: RandomAccessFile): TagData {
        val l = layout(f)
        return TagData(id3(f, l)?.fields.orEmpty().ifEmpty { tail(f, l) }, duration(f, l))
    }

    override fun cover(f: RandomAccessFile): ByteArray? {
        val l = layout(f)
        id3(f, l)?.cover()?.let { return it }
        val item = ape(f, l).firstOrNull { it.key.equals("Cover Art (Front)", true) } ?: return null
        val name = item.data.indexOf(0)
        return if (name < 0) null else item.data.copyOfRange(name + 1, item.data.size)
    }

    override fun write(f: RandomAccessFile, out: OutputStream, change: Change) {
        val l = layout(f)
        if (l.start > l.end) throw IOException("La etiqueta es mayor que el archivo")
        val items = ape(f, l)
        val old = id3(f, l) ?: Id3(4, emptyList())
        val seed = if (old.fields.isEmpty()) tail(f, l).filterKeys { !change.replaces(it) }.mapValues { it.value.joinToString(", ") } else emptyMap()
        out.write(old.with(Change(seed, null)).with(change).toBytes())
        f.copy(l.start, l.end, out)
        val kept = items.filterNot { change.replaces(apeKey(it.key)) || (change.cover != null && it.key.startsWith("Cover Art", true)) }
        if (kept.size == items.size) f.copy(l.apeStart, l.apeEnd, out) else if (kept.isNotEmpty()) out.write(apeBytes(kept))
        l.v1?.let { out.write(v1Bytes(it, change)) }
    }

    private fun apeBytes(items: List<ApeItem>): ByteArray {
        val body = bytes { for (i in items) { write(le32(i.data.size.toLong())); write(le32(i.flags)); write(i.key.latin()); write(0); write(i.data) } }
        fun mark(flags: Long) = "APETAGEX".latin() + le32(2000) + le32(body.size + 32L) + le32(items.size.toLong()) + le32(flags) + ByteArray(8)
        return mark(0xA0000000) + body + mark(0x80000000)
    }

    private fun v1Bytes(old: ByteArray, change: Change): ByteArray {
        val b = old.copyOf()
        fun put(key: String, from: Int, size: Int) {
            if (key !in change.fields) return
            val text = change.fields[key].orEmpty().latin()
            for (i in 0 until size) b[from + i] = text.getOrElse(i) { 0 }
        }
        put("TITLE", 3, 30); put("ARTIST", 33, 30); put("ALBUM", 63, 30); put("DATE", 93, 4)
        if ("TRACKNUMBER" in change.fields) {
            b[125] = 0
            b[126] = (change.fields["TRACKNUMBER"]?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it in 1..255 } ?: 0).toByte()
        }
        if ("GENRE" in change.fields) b[127] = Genres.index(change.fields["GENRE"]).toByte()
        return b
    }

    override fun audio(f: RandomAccessFile, use: (ByteArray, Int) -> Unit) = layout(f).let { f.forRange(it.start, it.end, use) }

    private class Header(val kbps: Int, val hz: Int, val samples: Int, val size: Int, val side: Int)

    private fun header(b: ByteArray, at: Int): Header? {
        if (at + 4 > b.size || b.u8(at) != 0xFF || b.u8(at + 1) and 0xE6 != 0xE2) return null // solo capa III
        val version = b.u8(at + 1) shr 3 and 3
        val rate = b.u8(at + 2) shr 2 and 3
        val bitrate = b.u8(at + 2) shr 4
        if (version == 1 || rate == 3 || bitrate == 0 || bitrate == 15) return null
        val v1 = version == 3
        val kbps = (if (v1) V1 else V2)[bitrate]
        val hz = intArrayOf(44100, 48000, 32000)[rate] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        val mono = b.u8(at + 3) shr 6 == 3
        return Header(kbps, hz, if (v1) 1152 else 576, (if (v1) 144 else 72) * kbps * 1000 / hz + (b.u8(at + 2) shr 1 and 1),
            if (v1) (if (mono) 17 else 32) else if (mono) 9 else 17)
    }

    private val V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

    /** El AAC suelto no dice cuánto dura: se cuentan sus tramas, de 1024 muestras cada una. */
    private fun adts(f: RandomAccessFile, l: Layout): Long {
        val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
        var block = ByteArray(0)
        var from = l.start
        var at = l.start
        var samples = 0L
        var hz = 0
        while (at + 7 <= l.end) {
            if (at + 7 > from + block.size) { from = at; block = f.at(at, 1 shl 18); if (block.size < 7) break }
            val i = (at - from).toInt()
            if (block.u8(i) != 0xFF || block.u8(i + 1) and 0xF6 != 0xF0) break
            val size = ((block.u8(i + 3) and 3) shl 11) or (block.u8(i + 4) shl 3) or (block.u8(i + 5) shr 5)
            if (size < 7) break
            hz = rates.getOrElse(block.u8(i + 2) shr 2 and 15) { return 0 }
            samples += 1024L * ((block.u8(i + 6) and 3) + 1)
            at += size
        }
        return if (hz == 0) 0 else samples * 1000 / hz
    }

    private fun duration(f: RandomAccessFile, l: Layout): Long {
        val b = f.at(l.start, 1 shl 16)
        if (b.size > 7 && b.u8(0) == 0xFF && b.u8(1) and 0xF6 == 0xF0) return adts(f, l)
        for (i in 0 until b.size - 4) {
            val h = header(b, i) ?: continue
            if (i + h.size + 4 <= b.size && header(b, i + h.size) == null) continue
            val xing = i + 4 + h.side
            val frames = when {
                xing + 12 <= b.size && (b.has("Xing", xing) || b.has("Info", xing)) && b.u8(xing + 7) and 1 != 0 -> b.be32(xing + 8)
                i + 54 <= b.size && b.has("VBRI", i + 36) -> b.be32(i + 50)
                else -> 0
            }
            return if (frames > 0) frames * h.samples * 1000 / h.hz else (l.end - l.start - i) * 8 / h.kbps
        }
        return 0
    }
}
