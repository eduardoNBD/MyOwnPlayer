package com.myownplayer.app.metadata

data class LyricLine(val timeMs: Long, val text: String)

data class Lyrics(val raw: String) {
    /** Líneas con tiempo; vacío si la letra es texto simple. */
    val synced: List<LyricLine> by lazy { Lrc.parse(raw) }
    val plain: String by lazy { if (synced.isEmpty()) raw.trim() else synced.joinToString("\n") { it.text } }
    fun lineAt(positionMs: Long): Int = synced.indexOfLast { it.timeMs <= positionMs }
}

object Lrc {
    private val time = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offset = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val wordTime = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    fun parse(text: String): List<LyricLine> {
        val shift = offset.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        return text.lineSequence().flatMap { source ->
            val line = source.trim().removePrefix("\uFEFF")
            var at = 0
            val times = ArrayList<Long>()
            while (true) {
                val m = time.matchAt(line, at) ?: break
                val (min, sec, frac) = m.destructured
                val ms = if (frac.isEmpty()) 0 else frac.padEnd(3, '0').toLong()
                times += min.toLong() * 60_000 + sec.toLong() * 1000 + ms
                at = m.range.last + 1
                while (at < line.length && line[at].isWhitespace()) at++
            }
            val words = line.substring(at).replace(wordTime, "").trim()
            times.map { LyricLine((it - shift).coerceAtLeast(0), words) }
        }.sortedBy { it.timeMs }.toList()
    }

    fun format(lines: List<LyricLine>): String = lines.joinToString("\n") { (t, text) ->
        "[%02d:%02d.%02d]%s".format(java.util.Locale.ROOT, t / 60_000, t / 1000 % 60, t % 1000 / 10, text)
    }
}
