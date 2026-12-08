package com.tim.karaoke

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToLong

/**
 * 一個音符。pitch 為 MIDI 編號（60 = C4）。
 * type：':' 一般、'*' 金色（加倍計分）、'F' 自由唱（不計分）、'R'/'G' 饒舌（不計音高，只要有聲音）
 */
data class Note(
    val startMs: Long,
    val durMs: Long,
    val pitch: Int,
    val text: String,
    val type: Char = ':',
) {
    val endMs get() = startMs + durMs
    val pitched get() = type == ':' || type == '*'
    val scored get() = type != 'F'
    val weight get() = if (type == '*') 2.0 else 1.0
}

/** 一句（UltraStar 的換行之間） */
class Phrase(val notes: List<Note>) {
    val startMs get() = notes.first().startMs
    val endMs get() = notes.last().endMs
    val text get() = notes.joinToString("") { if (it.text.trim() == "~") "" else it.text }.trim()
}

class SongData(
    val title: String,
    val artist: String,
    val phrases: List<Phrase>,
) {
    val notes: List<Note> = phrases.flatMap { it.notes }
}

/**
 * UltraStar TXT 讀寫。規格：https://usdx.eu/format
 * - 時間（ms）= GAP + beat × 60000 / (BPM × 4)
 * - 音高 0 = C4 = MIDI 60
 * - 只讀 P1（合唱檔的第一聲部）；支援 #RELATIVE:YES
 */
object UltraStar {
    private val NOTE = Regex("""^([:*FRG])\s*(-?\d+)\s+(\d+)\s+(-?\d+)(?:\s(.*))?$""")

    fun decode(bytes: ByteArray): String {
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val s = try {
            utf8.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("GB18030"))
        }
        return s.removePrefix("﻿")
    }

    fun parse(text: String): SongData {
        val tags = HashMap<String, String>()
        var bpm = 0.0
        var gap = 0.0
        var relative = false
        var relOffset = 0
        val phrases = ArrayList<Phrase>()
        var cur = ArrayList<Note>()

        fun ms(beat: Int): Long = (gap + beat * 60000.0 / (bpm * 4)).roundToLong()
        fun flush() {
            if (cur.isNotEmpty()) phrases += Phrase(cur)
            cur = ArrayList()
        }

        for (raw in text.lines()) {
            val line = raw.trimEnd('\r')
            if (line.isBlank()) continue
            when {
                line.startsWith("#") -> {
                    val i = line.indexOf(':')
                    if (i > 1) {
                        val k = line.substring(1, i).trim().uppercase()
                        val v = line.substring(i + 1).trim()
                        tags[k] = v
                        when (k) {
                            "BPM" -> bpm = v.replace(',', '.').toDoubleOrNull() ?: 0.0
                            "GAP" -> gap = v.replace(',', '.').toDoubleOrNull() ?: 0.0
                            "RELATIVE" -> relative = v.equals("yes", true)
                        }
                    }
                }
                line.startsWith("E") -> break
                line.startsWith("P") -> {
                    // 合唱：只取 P1
                    if (line.trim() != "P1" && line.trim() != "P 1") break
                }
                line.startsWith("-") -> {
                    flush()
                    if (relative) {
                        val p = line.substring(1).trim().split(Regex("""\s+""")).mapNotNull { it.toIntOrNull() }
                        relOffset += if (p.size >= 2) p[1] else p.firstOrNull() ?: 0
                    }
                }
                else -> {
                    if (bpm <= 0) continue
                    val m = NOTE.find(line) ?: continue
                    val type = m.groupValues[1][0]
                    val beat = m.groupValues[2].toInt() + relOffset
                    val len = m.groupValues[3].toInt()
                    val pitch = m.groupValues[4].toInt() + 60
                    val start = ms(beat)
                    val end = ms(beat + len)
                    cur += Note(start, (end - start).coerceAtLeast(1), pitch, m.groupValues[5], type)
                }
            }
        }
        flush()
        return SongData(tags["TITLE"] ?: "", tags["ARTIST"] ?: "", phrases)
    }

    /**
     * 輸出 UltraStar 檔（給自動產生的音準線存檔／之後在電腦上用 UltraStar 編輯器修）。
     * 固定 1 beat = 10 ms（檔案 BPM 1500）。
     */
    fun write(title: String, artist: String, phrases: List<Phrase>, audioFile: String = ""): String {
        val sb = StringBuilder()
        val all = phrases.flatMap { it.notes }
        val gap = all.minOfOrNull { it.startMs } ?: 0L
        sb.append("#VERSION:1.1.0\n")
        sb.append("#TITLE:").append(title).append('\n')
        sb.append("#ARTIST:").append(artist).append('\n')
        if (audioFile.isNotEmpty()) sb.append("#AUDIO:").append(audioFile).append('\n')
        sb.append("#BPM:1500\n")
        sb.append("#GAP:").append(gap).append('\n')
        fun beat(ms: Long) = ((ms - gap) / 10.0).roundToLong()
        phrases.forEachIndexed { idx, p ->
            if (idx > 0) sb.append("- ").append(beat(p.startMs)).append('\n')
            for (n in p.notes) {
                val b = beat(n.startMs)
                val len = (beat(n.endMs) - b).coerceAtLeast(1)
                sb.append(n.type).append(' ').append(b).append(' ').append(len).append(' ')
                    .append(n.pitch - 60).append(' ').append(n.text).append('\n')
            }
        }
        sb.append("E\n")
        return sb.toString()
    }
}
