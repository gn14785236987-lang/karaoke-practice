package com.tim.karaoke

/** 逐字時間：startMs 為歌曲絕對時間；from/to 為在 text 中的字元範圍 */
data class Word(val startMs: Long, val durMs: Long, val from: Int, val to: Int)

data class LyricLine(val timeMs: Long, val text: String, val words: List<Word> = emptyList())

object Lrc {
    fun leadIn(lines: List<LyricLine>, index: Int, position: Long): String? {
        val next = lines.getOrNull(index + 1) ?: return null
        val remaining = next.timeMs - position
        if (remaining !in 1L..3000L) return null
        val previous = lines.getOrNull(index)
        val eligible = when {
            previous == null -> next.timeMs >= 3000
            previous.words.isEmpty() -> next.timeMs - previous.timeMs >= 8000
            else -> next.timeMs - previous.words.maxOf { it.startMs + it.durMs } >= 3000
        }
        if (!eligible) return null
        return "●".repeat(((remaining + 999) / 1000).toInt())
    }

    /**
     * 間奏倒數做成「有逐字時間的歌詞」：三顆 ● 每秒由左到右填滿一顆，填滿那一刻剛好開唱，
     * 動態和逐字歌詞完全一樣。withText＝後面接下一句歌詞。不在倒數時回傳 null。
     */
    fun leadInLine(lines: List<LyricLine>, index: Int, position: Long, withText: Boolean): LyricLine? {
        leadIn(lines, index, position) ?: return null
        val next = lines[index + 1]
        val from = next.timeMs - 3000
        return LyricLine(from, if (withText) "●●● " + next.text else "●●●", List(3) { Word(from + it * 1000L, 1000, it, it + 1) })
    }

    private val TS = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val WORD_TAG = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
    private val KRC_LINE = Regex("""^\[(\d+),(\d+)]""")
    private val KRC_WORD = Regex("""<(\d+),(\d+),\d+>([^<]*)""")
    private val KRC_DETECT = Regex("""(?m)^\[\d+,\d+]<\d+,\d+,\d+>""")

    private val QRC_DETECT = Regex("""(?m)^\[\d+,\d+][^<\n]*\(\d+,\d+\)""")
    private val QRC_WORD = Regex("""([^()]*)\((\d+),(\d+)\)""")
    private val QRC_XML = Regex("""LyricContent="([^"]*)"""")

    /** 自動判斷 QRC（QQ 音樂逐字，明文）、KRC（酷狗逐字）或 LRC */
    fun parse(text: String): List<LyricLine> {
        val body = QRC_XML.find(text)?.groupValues?.get(1)
            ?.replace("&#10;", "\n")?.replace("&amp;", "&")?.replace("&quot;", "\"")?.replace("&apos;", "'")
            ?: text
        return when {
            QRC_DETECT.containsMatchIn(body) -> parseQrc(body)
            KRC_DETECT.containsMatchIn(text) -> parseKrc(text)
            else -> parseLrc(text)
        }
    }

    /** QRC：[行開始,行長]字(絕對開始,長度)字(…)… */
    private fun parseQrc(text: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in text.lines()) {
            val line = raw.trim()
            val m = KRC_LINE.find(line) ?: continue
            val start = m.groupValues[1].toLong()
            val body = line.substring(m.range.last + 1)
            val sb = StringBuilder()
            val words = ArrayList<Word>()
            for (w in QRC_WORD.findAll(body)) {
                val t = w.groupValues[1]
                if (t.isEmpty()) continue
                val from = sb.length
                sb.append(t)
                words += Word(w.groupValues[2].toLong(), w.groupValues[3].toLong(), from, sb.length)
            }
            if (sb.isBlank()) continue
            out += LyricLine(start, sb.toString(), words)
        }
        out.sortBy { it.timeMs }
        return out
    }

    private fun parseKrc(text: String): List<LyricLine> {
        var offset = 0L
        val out = ArrayList<LyricLine>()
        for (raw in text.lines()) {
            val line = raw.trim()
            val om = OFFSET.find(line)
            if (om != null) {
                offset = om.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            val m = KRC_LINE.find(line) ?: continue
            val start = m.groupValues[1].toLong()
            val body = line.substring(m.range.last + 1)
            val sb = StringBuilder()
            val words = ArrayList<Word>()
            for (w in KRC_WORD.findAll(body)) {
                val t = w.groupValues[3]
                if (t.isEmpty()) continue
                val from = sb.length
                sb.append(t)
                words += Word(
                    (start + w.groupValues[1].toLong() - offset).coerceAtLeast(0),
                    w.groupValues[2].toLong(), from, sb.length
                )
            }
            if (sb.isBlank()) continue
            out += LyricLine((start - offset).coerceAtLeast(0), sb.toString(), words)
        }
        out.sortBy { it.timeMs }
        return out
    }

    /** 解析 LRC，支援一行多時間標籤、[offset:]、增強型逐字標籤（移除）。同時間多行會合併。 */
    private fun parseLrc(text: String): List<LyricLine> {
        var offset = 0L
        val map = java.util.TreeMap<Long, MutableList<String>>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val om = OFFSET.find(line)
            if (om != null) {
                offset = om.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            var pos = 0
            val times = ArrayList<Long>(2)
            while (true) {
                val m = TS.find(line, pos) ?: break
                if (m.range.first != pos) break
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val f = m.groupValues[3]
                val ms = when (f.length) {
                    0 -> 0L
                    1 -> f.toLong() * 100
                    2 -> f.toLong() * 10
                    else -> f.substring(0, 3).toLong()
                }
                times += min * 60_000 + sec * 1000 + ms
                pos = m.range.last + 1
            }
            if (times.isEmpty()) continue
            val content = line.substring(pos).replace(WORD_TAG, "").trim()
            if (content.isEmpty()) continue
            for (t in times) map.getOrPut(t) { mutableListOf() }.add(content)
        }
        // LRC 規範：offset 為正 → 歌詞提早出現
        return map.entries.map { e ->
            LyricLine((e.key - offset).coerceAtLeast(0), e.value.distinct().joinToString(" / "))
        }
    }

    /** 回傳 timeMs <= pos 的最後一行索引，沒有則 -1 */
    fun indexAt(lines: List<LyricLine>, pos: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= pos) {
                ans = mid; lo = mid + 1
            } else hi = mid - 1
        }
        return ans
    }
}
