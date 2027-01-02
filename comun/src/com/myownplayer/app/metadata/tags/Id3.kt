package com.myownplayer.app.metadata.tags

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Inflater

/** [opaque]: cifrado o ilegible; se conserva tal cual, con sus indicadores. */
internal class Frame(val id: String, val data: ByteArray, val flags: Int = 0, val opaque: Boolean = false)

/** ID3v2.2, 2.3 y 2.4. La 2.2 se guarda como 2.3; las demás conservan su versión. */
internal class Id3(val version: Int, val frames: List<Frame>) {

    val fields: Map<String, List<String>> by lazy {
        val out = LinkedHashMap<String, List<String>>()
        fun add(key: String, values: List<String>) {
            val clean = values.filter { it.isNotEmpty() }
            if (clean.isNotEmpty()) out.merge(key, clean) { a, b -> a + b }
        }
        for (f in frames) if (!f.opaque && f.data.isNotEmpty()) when (f.id) {
            "TIT2" -> add("TITLE", texts(f.data))
            "TPE1" -> add("ARTIST", texts(f.data))
            "TALB" -> add("ALBUM", texts(f.data))
            "TRCK" -> add("TRACKNUMBER", texts(f.data))
            "TDRC" -> add("DATE", texts(f.data))
            "TCON" -> add("GENRE", texts(f.data).flatMap(Genres::parse).distinct())
            "USLT" -> if (f.data.size > 4) described(f.data, 4).let { (d, t) -> add(if (d.isEmpty()) LYRICS else "$LYRICS:${d.uppercase()}", listOf(t)) }
            "TXXX" -> described(f.data, 1).let { (d, t) -> if (isLyrics(d)) add(d.uppercase(), listOf(t)) }
        }
        if ("DATE" !in out) text("TYER")?.let { year ->
            val day = text("TDAT")?.takeIf { it.length == 4 && year.length == 4 && it.all(Char::isDigit) }
            add("DATE", listOf(if (day == null) year else "$year-${day.drop(2)}-${day.take(2)}"))
        }
        out
    }

    private fun text(id: String) = frames.firstOrNull { it.id == id && !it.opaque && it.data.isNotEmpty() }?.let { texts(it.data).firstOrNull() }

    fun cover(): ByteArray? {
        val all = frames.filter { it.id == "APIC" && !it.opaque }.mapNotNull { runCatching { picture(it.data) }.getOrNull() }
        return (all.firstOrNull { it.first == 3 } ?: all.firstOrNull())?.second
    }

    private fun picture(d: ByteArray): Pair<Int, ByteArray>? {
        val mime = terminator(d, 1, 1)
        if (d.latin(1, mime) == "-->") return null
        val start = terminator(d, mime + 2, unit(d.u8(0))) + unit(d.u8(0))
        return d.u8(mime + 1) to d.copyOfRange(start, d.size)
    }

    fun with(change: Change): Id3 {
        val v = if (version == 4) 4 else 3
        val kept = frames.filterNot { f ->
            val key = if (f.opaque) null else when (f.id) {
                "TIT2" -> "TITLE"; "TPE1" -> "ARTIST"; "TALB" -> "ALBUM"; "TRCK" -> "TRACKNUMBER"; "TCON" -> "GENRE"
                "TDRC", "TYER", "TDAT", "TIME" -> "DATE"
                "USLT" -> LYRICS
                "TXXX" -> f.data.takeIf { it.isNotEmpty() }?.let { described(it, 1).first }?.takeIf(::isLyrics)
                else -> null
            }
            (key != null && change.replaces(key)) || (f.id == "APIC" && change.cover != null)
        }
        val added = ArrayList<Frame>()
        for ((key, value) in change.fields) {
            if (value.isNullOrEmpty()) continue
            when (key) {
                "TITLE" -> added += Frame("TIT2", encode(value, v))
                "ARTIST" -> added += Frame("TPE1", encode(value, v))
                "ALBUM" -> added += Frame("TALB", encode(value, v))
                "TRACKNUMBER" -> added += Frame("TRCK", encode(value, v))
                "GENRE" -> added += Frame("TCON", encode(value, v))
                "DATE" -> if (v == 4) added += Frame("TDRC", encode(value, v)) else {
                    val day = Regex("""(\d{4})-(\d\d)-(\d\d).*""").matchEntire(value)?.groupValues
                    added += Frame("TYER", encode(day?.get(1) ?: value, v))
                    if (day != null) added += Frame("TDAT", encode(day[3] + day[2], v))
                }
                LYRICS -> added += Frame("USLT", encode(value, v).let { t ->
                    val e = t[0].toInt()
                    byteArrayOf(t[0]) + "XXX".latin() + (if (e == 1) byteArrayOf(-1, -2, 0, 0) else byteArrayOf(0)) + t.copyOfRange(1, t.size)
                })
            }
        }
        change.cover?.data?.let { added += Frame("APIC", byteArrayOf(0) + change.cover.mime.latin() + byteArrayOf(0, 3, 0) + it) }
        return Id3(v, kept + added)
    }

    fun toBytes(padding: Int = 1024): ByteArray {
        val body = bytes {
            for (f in frames) {
                write(f.id.latin())
                write(if (version == 4) synchsafe(f.data.size) else be32(f.data.size.toLong()))
                write(be16(f.flags))
                write(f.data)
            }
            write(ByteArray(padding))
        }
        if (body.size > MAX_TAG) throw IOException("Los metadatos son demasiado grandes")
        return "ID3".latin() + byteArrayOf(version.toByte(), 0, 0) + synchsafe(body.size) + body
    }

    companion object {
        /** Tamaño total de la etiqueta que empieza en esta cabecera, o nulo si no lo es. */
        fun sizeOf(head: ByteArray): Long? {
            if (head.size < 10 || !head.has("ID3") || head.u8(3) == 0xFF || (6..9).any { head.u8(it) > 127 }) return null
            return 10L + unsynchsafe(head, 6) + if (head.u8(5) and 0x10 != 0) 10 else 0
        }

        fun parse(tag: ByteArray): Id3 {
            val size = minOf(tag.size - 10, if (tag.size < 10) 0 else unsynchsafe(tag, 6))
            if (size <= 0) return Id3(4, emptyList())
            val version = tag.u8(3)
            val flags = tag.u8(5)
            if (version !in 2..4 || (version == 2 && flags and 0x40 != 0)) return Id3(3, emptyList())
            var body = tag.copyOfRange(10, 10 + size)
            val unsync = flags and 0x80 != 0
            if (unsync && version < 4) body = resync(body)
            var at = 0
            if (version > 2 && flags and 0x40 != 0 && body.size >= 4) {
                val extended = if (version == 4) unsynchsafe(body, 0).toLong() else body.be32(0) + 4
                if (extended <= body.size) at = extended.toInt()
            }
            val frames = ArrayList<Frame>()
            val head = if (version == 2) 6 else 10
            while (at + head < body.size && body[at] != 0.toByte()) {
                val id = body.latin(at, at + if (version == 2) 3 else 4)
                if (!valid(id)) break
                val length = when (version) {
                    2 -> body.be24(at + 3).toLong()
                    3 -> body.be32(at + 4)
                    else -> size24(body, at)
                }
                val start = at + head
                if (length > body.size - start) break
                val end = start + length.toInt()
                val data = body.copyOfRange(start, end)
                when (version) {
                    2 -> V22[id]?.let { frames += Frame(it, if (id == "PIC") picture22(data) else data) }
                    else -> {
                        // iTunes llegó a guardar identificadores de la 2.2 («TT2») dentro de la 2.3.
                        val old = V22[id.short()]
                        val f = frame(old ?: id, data, body.be16(at + 8), version, unsync)
                        frames += if (old == "APIC" && !f.opaque) Frame(old, picture22(f.data), f.flags) else f
                    }
                }
                at = end
            }
            return Id3(if (version == 4) 4 else 3, frames)
        }

        /** Junta varias etiquetas seguidas: manda la primera y las demás solo aportan lo que le falta. */
        fun merge(tags: List<Id3>): Id3? {
            val base = tags.firstOrNull { it.frames.isNotEmpty() } ?: return tags.firstOrNull()
            val frames = base.frames.toMutableList()
            for (t in tags) if (t !== base && t.version == base.version) {
                val present = frames.mapTo(HashSet()) { it.id }
                frames += t.frames.filter { it.id !in present }
            }
            return Id3(base.version, frames)
        }

        private fun String.short() = trimEnd(' ', '\u0000')
        private fun valid(id: String) = id.short().let { s -> s.length >= 3 && s.all { it in 'A'..'Z' || it in '0'..'9' } }

        /** Algunos programas escriben en la 2.4 el tamaño normal en lugar del de 7 bits por byte. */
        private fun size24(b: ByteArray, at: Int): Long {
            val plain = b.be32(at + 4)
            if ((4..7).any { b.u8(at + it) > 127 }) return plain
            val safe = unsynchsafe(b, at + 4).toLong()
            fun fits(size: Long): Boolean {
                val next = at + 10 + size
                return next == b.size.toLong() || (next < b.size && b[next.toInt()] == 0.toByte()) ||
                    (next + 10 <= b.size && valid(b.latin(next.toInt(), next.toInt() + 4)))
            }
            return if (safe != plain && !fits(safe) && fits(plain)) plain else safe
        }

        private fun frame(id: String, raw: ByteArray, flags: Int, version: Int, tagUnsync: Boolean): Frame {
            val v4 = version == 4
            val group = flags and (if (v4) 0x40 else 0x20) != 0
            val packed = flags and (if (v4) 0x08 else 0x80) != 0
            val encrypted = flags and (if (v4) 0x04 else 0x40) != 0
            val sized = if (v4) flags and 0x01 != 0 else packed
            val unsync = v4 && (tagUnsync || flags and 0x02 != 0)
            if (encrypted) return Frame(id, raw, flags, opaque = true)
            return try {
                var at = 0
                if (!v4 && sized) at += 4
                if (group) at++
                if (v4 && sized) at += 4
                var data = raw.copyOfRange(at, raw.size)
                if (unsync) data = resync(data)
                if (packed) data = inflate(data)
                Frame(id, data, flags and 0xFF00)
            } catch (e: Exception) {
                Frame(id, raw, flags, opaque = true)
            }
        }

        private fun inflate(data: ByteArray): ByteArray {
            val inflater = Inflater()
            try {
                inflater.setInput(data)
                val buffer = ByteArray(1 shl 14)
                val out = ByteArrayOutputStream()
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0 || out.size() + n > MAX_TAG) throw IOException("Bloque comprimido no válido")
                    out.write(buffer, 0, n)
                }
                return out.toByteArray()
            } finally {
                inflater.end()
            }
        }

        private fun resync(b: ByteArray): ByteArray {
            val out = ByteArray(b.size)
            var n = 0
            var i = 0
            while (i < b.size) {
                out[n++] = b[i]
                i += if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) 2 else 1
            }
            return out.copyOf(n)
        }

        private fun picture22(d: ByteArray): ByteArray {
            if (d.size < 5) return d
            val mime = when (d.latin(1, 4).uppercase()) { "PNG" -> "image/png"; "JPG" -> "image/jpeg"; else -> "image/" }
            return byteArrayOf(d[0]) + mime.latin() + byteArrayOf(0) + d.copyOfRange(4, d.size)
        }

        private fun unsynchsafe(b: ByteArray, at: Int) = (0..3).fold(0) { n, i -> (n shl 7) or (b.u8(at + i) and 127) }
        private fun synchsafe(n: Int) = ByteArray(4) { (n shr (21 - 7 * it) and 127).toByte() }

        private fun unit(encoding: Int) = if (encoding == 1 || encoding == 2) 2 else 1

        private fun terminator(b: ByteArray, from: Int, unit: Int): Int {
            var i = from
            while (i + unit <= b.size) {
                if (b[i] == 0.toByte() && (unit == 1 || b[i + 1] == 0.toByte())) return i
                i += unit
            }
            throw IOException("Texto sin terminar")
        }

        private fun decode(b: ByteArray, from: Int, to: Int, encoding: Int): String = when (encoding) {
            1 -> when {
                to - from >= 2 && b.u8(from) == 0xFE && b.u8(from + 1) == 0xFF -> String(b, from + 2, to - from - 2, Charsets.UTF_16BE)
                to - from >= 2 && b.u8(from) == 0xFF && b.u8(from + 1) == 0xFE -> String(b, from + 2, to - from - 2, Charsets.UTF_16LE)
                else -> String(b, from, to - from, Charsets.UTF_16LE)
            }
            2 -> String(b, from, to - from, Charsets.UTF_16BE)
            3 -> String(b, from, to - from, Charsets.UTF_8)
            else -> b.latin(from, to)
        }

        /** Valores separados por un carácter nulo; en UTF-16 cada uno puede llevar su propia marca. */
        private fun texts(d: ByteArray): List<String> =
            decode(d, 1, d.size, d.u8(0)).split('\u0000').map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }

        /** Descripción y texto de TXXX y USLT. */
        private fun described(d: ByteArray, from: Int): Pair<String, String> {
            val e = d.u8(0)
            val end = try { terminator(d, from, unit(e)) } catch (_: IOException) { return "" to "" }
            return decode(d, from, end, e) to decode(d, end + unit(e), d.size, e).trimEnd('\u0000')
        }

        private fun encode(text: String, version: Int): ByteArray = when {
            version == 4 -> byteArrayOf(3) + text.toByteArray()
            text.all { it.code < 128 } -> byteArrayOf(0) + text.latin()
            else -> byteArrayOf(1, -1, -2) + text.toByteArray(Charsets.UTF_16LE)
        }

        private val V22 = ("TT1 TIT1 TT2 TIT2 TT3 TIT3 TP1 TPE1 TP2 TPE2 TP3 TPE3 TP4 TPE4 TCM TCOM TXT TEXT TLA TLAN TCO TCON " +
            "TAL TALB TPA TPOS TRK TRCK TRC TSRC TYE TYER TDA TDAT TIM TIME TRD TRDA TMT TMED TFT TFLT TBP TBPM TCR TCOP TPB TPUB " +
            "TEN TENC TSS TSSE TOF TOFN TLE TLEN TDY TDLY TKE TKEY TOT TOAL TOA TOPE TOL TOLY TOR TORY TXX TXXX TCP TCMP TS2 TSO2 " +
            "TSA TSOA TSC TSOC TSP TSOP TST TSOT WAF WOAF WAR WOAR WAS WOAS WCM WCOM WCP WCOP WPB WPUB WXX WXXX UFI UFID MCI MCDI " +
            "ULT USLT SLT SYLT COM COMM GEO GEOB CNT PCNT POP POPM PIC APIC").split(' ').chunked(2).associate { it[0] to it[1] }
    }
}

internal object Genres {
    private val names = ("Blues|Classic Rock|Country|Dance|Disco|Funk|Grunge|Hip-Hop|Jazz|Metal|New Age|Oldies|Other|Pop|R&B|Rap|Reggae|Rock|" +
        "Techno|Industrial|Alternative|Ska|Death Metal|Pranks|Soundtrack|Euro-Techno|Ambient|Trip-Hop|Vocal|Jazz-Funk|Fusion|Trance|Classical|" +
        "Instrumental|Acid|House|Game|Sound Clip|Gospel|Noise|Alternative Rock|Bass|Soul|Punk|Space|Meditative|Instrumental Pop|" +
        "Instrumental Rock|Ethnic|Gothic|Darkwave|Techno-Industrial|Electronic|Pop-Folk|Eurodance|Dream|Southern Rock|Comedy|Cult|Gangsta|" +
        "Top 40|Christian Rap|Pop/Funk|Jungle|Native American|Cabaret|New Wave|Psychedelic|Rave|Showtunes|Trailer|Lo-Fi|Tribal|Acid Punk|" +
        "Acid Jazz|Polka|Retro|Musical|Rock & Roll|Hard Rock|Folk|Folk Rock|National Folk|Swing|Fusion|Bebop|Latin|Revival|Celtic|Bluegrass|" +
        "Avant-garde|Gothic Rock|Progressive Rock|Psychedelic Rock|Symphonic Rock|Slow Rock|Big Band|Chorus|Easy Listening|Acoustic|Humour|" +
        "Speech|Chanson|Opera|Chamber Music|Sonata|Symphony|Booty Bass|Primus|Porn Groove|Satire|Slow Jam|Club|Tango|Samba|Folklore|Ballad|" +
        "Power Ballad|Rhythmic Soul|Freestyle|Duet|Punk Rock|Drum Solo|A Cappella|Euro-House|Dancehall|Goa|Drum & Bass|Club-House|" +
        "Hardcore Techno|Terror|Indie|Britpop|Worldbeat|Polsk Punk|Beat|Christian Gangsta Rap|Heavy Metal|Black Metal|Crossover|" +
        "Contemporary Christian|Christian Rock|Merengue|Salsa|Thrash Metal|Anime|Jpop|Synthpop|Abstract|Art Rock|Baroque|Bhangra|Big Beat|" +
        "Breakbeat|Chillout|Downtempo|Dub|EBM|Eclectic|Electro|Electroclash|Emo|Experimental|Garage|Global|IDM|Illbient|Industro-Goth|" +
        "Jam Band|Krautrock|Leftfield|Lounge|Math Rock|New Romantic|Nu-Breakz|Post-Punk|Post-Rock|Psytrance|Shoegaze|Space Rock|Trop Rock|" +
        "World Music|Neoclassical|Audiobook|Audio Theatre|Neue Deutsche Welle|Podcast|Indie Rock|G-Funk|Dubstep|Garage Rock|Psybient").split('|')

    fun name(index: Int): String? = names.getOrNull(index)
    fun index(name: String?): Int = names.indexOfFirst { it.equals(name?.trim(), true) }

    /** «17», «(17)» y «(17)Rock» son formas antiguas de decir Rock. */
    fun parse(text: String): List<String> {
        text.toIntOrNull()?.let { return listOf(name(it) ?: text) }
        val found = ArrayList<String>()
        var rest = text
        while (true) {
            val m = Regex("""^\((\d{1,3}|RX|CR)\)""").find(rest) ?: break
            found += when (val v = m.groupValues[1]) { "RX" -> "Remix"; "CR" -> "Cover"; else -> name(v.toInt()) ?: v }
            rest = rest.substring(m.value.length)
        }
        rest = rest.removePrefix("(").takeIf { rest.startsWith("((") } ?: rest
        return if (rest.isBlank()) found else listOf(rest.trim())
    }
}
