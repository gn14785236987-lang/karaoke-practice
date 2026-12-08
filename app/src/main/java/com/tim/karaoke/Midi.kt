package com.tim.karaoke

import java.nio.charset.Charset
import kotlin.math.abs

/**
 * 標準 MIDI 檔（SMF type 0/1）→ 音準線。
 * KTV／K 歌 App 的「MIDI 打分」檔通常是一條人聲主旋律，可能帶歌詞事件（meta 0x05）。
 *
 * 主旋律軌挑選：每個 (軌, 聲道) 一組，排除鼓（聲道 10），
 * 分數 = 音符數 × (1 − 重疊比例)²，平均音高不在人聲範圍（MIDI 45~84）打折。
 */
object Midi {
    private class RawNote(val startTick: Long, var endTick: Long, val pitch: Int)
    private class Lyric(val tick: Long, val text: String)

    class Result(val notes: List<Note>, val lyrics: List<Pair<Long, String>>)

    fun parse(bytes: ByteArray): Result {
        var p = 0
        fun u8() = bytes[p++].toInt() and 0xFF
        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Int = (u16() shl 16) or u16()
        fun tag(): String = String(bytes, p, 4, Charsets.US_ASCII).also { p += 4 }
        fun vlq(): Long {
            var v = 0L
            while (true) {
                val b = u8()
                v = (v shl 7) or (b and 0x7F).toLong()
                if (b and 0x80 == 0) return v
            }
        }

        require(bytes.size >= 14 && tag() == "MThd") { "不是 MIDI 檔" }
        val hlen = u32()
        u16() // format
        val ntrk = u16()
        val division = u16()
        p += hlen - 6
        require(division and 0x8000 == 0) { "不支援 SMPTE 時間格式的 MIDI" }
        val ppq = division

        val tempos = ArrayList<LongArray>()   // [tick, usPerQuarter]
        val groups = HashMap<Int, ArrayList<RawNote>>()   // key = track*16 + channel
        val lyricsByTrack = HashMap<Int, ArrayList<Lyric>>()
        val textByTrack = HashMap<Int, ArrayList<Lyric>>()

        for (t in 0 until ntrk) {
            if (p + 8 > bytes.size) break
            val id = tag()
            val len = u32()
            val end = (p + len).coerceAtMost(bytes.size)
            if (id != "MTrk") { p = end; continue }
            var tick = 0L
            var status = 0
            val open = HashMap<Int, ArrayList<RawNote>>()   // ch*128+pitch → 堆疊
            while (p < end) {
                tick += vlq()
                var b = u8()
                if (b < 0x80) {
                    p--; b = status
                    if (b == 0) { p = end; break }   // 檔案壞掉：沒有 running status
                } else if (b < 0xF0) status = b
                when {
                    b == 0xFF -> {
                        val type = u8()
                        val l = vlq().toInt()
                        val data = bytes.copyOfRange(p, (p + l).coerceAtMost(end))
                        p += l
                        when (type) {
                            0x51 -> if (l >= 3) tempos += longArrayOf(
                                tick,
                                ((data[0].toLong() and 0xFF) shl 16) or ((data[1].toLong() and 0xFF) shl 8) or (data[2].toLong() and 0xFF)
                            )
                            0x05 -> lyricsByTrack.getOrPut(t) { ArrayList() } += Lyric(tick, decodeText(data))
                            0x01 -> textByTrack.getOrPut(t) { ArrayList() } += Lyric(tick, decodeText(data))
                            0x2F -> p = end
                        }
                    }
                    b == 0xF0 || b == 0xF7 -> { val l = vlq().toInt(); p += l }
                    else -> {
                        val hi = b and 0xF0
                        val ch = b and 0x0F
                        val d1 = u8()
                        val d2 = if (hi == 0xC0 || hi == 0xD0) 0 else u8()
                        val key = ch * 128 + d1
                        if (hi == 0x90 && d2 > 0) {
                            val n = RawNote(tick, -1, d1)
                            open.getOrPut(key) { ArrayList() } += n
                            groups.getOrPut(t * 16 + ch) { ArrayList() } += n
                        } else if (hi == 0x80 || (hi == 0x90 && d2 == 0)) {
                            val st = open[key]
                            if (!st.isNullOrEmpty()) st.removeAt(0).endTick = tick
                        }
                    }
                }
            }
            for (st in open.values) for (n in st) if (n.endTick < 0) n.endTick = tick
            p = end
        }

        // tick → ms
        tempos.sortBy { it[0] }
        if (tempos.isEmpty() || tempos[0][0] != 0L) tempos.add(0, longArrayOf(0, 500_000))
        val segMs = DoubleArray(tempos.size)
        for (i in 1 until tempos.size) {
            segMs[i] = segMs[i - 1] + (tempos[i][0] - tempos[i - 1][0]) * tempos[i - 1][1] / 1000.0 / ppq
        }
        fun ms(tick: Long): Long {
            var i = tempos.size - 1
            while (i > 0 && tempos[i][0] > tick) i--
            return Math.round(segMs[i] + (tick - tempos[i][0]) * tempos[i][1] / 1000.0 / ppq)
        }

        // 挑主旋律
        var bestKey = -1
        var bestScore = -1.0
        for ((key, list) in groups) {
            if (key % 16 == 9 || list.size < 8) continue
            val sorted = list.sortedBy { it.startTick }
            var total = 0L
            var overlap = 0L
            for (i in sorted.indices) {
                val n = sorted[i]
                val d = n.endTick - n.startTick
                total += d
                if (i + 1 < sorted.size) overlap += (n.endTick - sorted[i + 1].startTick).coerceIn(0, d)
            }
            val mean = sorted.sumOf { it.pitch }.toDouble() / sorted.size
            val mono = 1.0 - if (total > 0) overlap.toDouble() / total else 1.0
            var s = sorted.size * mono * mono   // 和弦（重疊多）重罰
            if (mean < 45 || mean > 84) s *= 0.2
            if (s > bestScore) { bestScore = s; bestKey = key }
        }
        val melody = (groups[bestKey] ?: emptyList<RawNote>()).sortedBy { it.startTick }

        // 歌詞：先找主旋律同軌，再找任何有歌詞事件的軌；沒有 lyric 事件時用 text 事件
        val track = if (bestKey >= 0) bestKey / 16 else -1
        val lyr = lyricsByTrack[track] ?: lyricsByTrack.values.maxByOrNull { it.size }
            ?: textByTrack[track]?.takeIf { it.size >= melody.size / 2 } ?: emptyList()
        val lyrics = lyr.map { ms(it.tick) to it.text }

        // 每個音符配上同時間（±20 tick）的歌詞字
        val notes = ArrayList<Note>()
        var li = 0
        val sortedLyr = lyr.sortedBy { it.tick }
        for ((i, n) in melody.withIndex()) {
            var endT = n.endTick
            val next = melody.getOrNull(i + 1)
            if (next != null && next.startTick < endT) endT = next.startTick   // 強制單音
            if (endT <= n.startTick) continue
            var text = ""
            while (li < sortedLyr.size && sortedLyr[li].tick < n.startTick - ppq / 24) li++
            if (li < sortedLyr.size && abs(sortedLyr[li].tick - n.startTick) <= ppq / 24) {
                text = sortedLyr[li].text; li++
            }
            val st = ms(n.startTick)
            notes += Note(st, (ms(endT) - st).coerceAtLeast(1), n.pitch, cleanLyric(text))
        }
        return Result(notes, lyrics)
    }

    private fun cleanLyric(s: String) = s.replace("\r", "").replace("\n", "").replace("/", "").replace("\\", "")

    private fun decodeText(b: ByteArray): String {
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            dec.decode(java.nio.ByteBuffer.wrap(b)).toString()
        } catch (_: Exception) {
            String(b, Charset.forName("GB18030"))
        }
    }

    /**
     * 分句：有歌詞行時間 → 依行切；否則音符間隔 > 700 ms 切。
     */
    fun toPhrases(notes: List<Note>, lineStarts: List<Long> = emptyList()): List<Phrase> {
        if (notes.isEmpty()) return emptyList()
        val starts = lineStarts.sorted()
        // 音符屬於第幾行：開始時間（容許提早 150 ms）之前有幾個行首
        fun lineOf(n: Note): Int {
            var lo = 0
            var hi = starts.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] <= n.startMs + 150) lo = mid + 1 else hi = mid
            }
            return lo
        }
        val out = ArrayList<Phrase>()
        var cur = ArrayList<Note>()
        for ((i, n) in notes.withIndex()) {
            val brk = i > 0 && if (starts.isNotEmpty()) lineOf(n) != lineOf(notes[i - 1])
            else n.startMs - notes[i - 1].endMs > 700
            if (brk && cur.isNotEmpty()) { out += Phrase(cur); cur = ArrayList() }
            cur += n
        }
        if (cur.isNotEmpty()) out += Phrase(cur)
        return out
    }
}
