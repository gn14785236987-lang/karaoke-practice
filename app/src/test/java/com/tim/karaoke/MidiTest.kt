package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MidiTest {
    private fun vlq(out: ByteArrayOutputStream, v0: Long) {
        var v = v0
        val stack = ArrayList<Int>()
        stack += (v and 0x7F).toInt()
        v = v shr 7
        while (v > 0) { stack += ((v and 0x7F) or 0x80).toInt(); v = v shr 7 }
        for (b in stack.reversed()) out.write(b)
    }

    private fun track(events: ByteArrayOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream().apply(events)
        vlq(body, 0); body.write(byteArrayOf(0xFF.toByte(), 0x2F, 0))
        val b = body.toByteArray()
        return "MTrk".toByteArray() + byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b
    }

    /** ppq 480，tempo 120 BPM → 1 拍 = 500 ms */
    private fun file(vararg tracks: ByteArray): ByteArray {
        val h = byteArrayOf(0x4D, 0x54, 0x68, 0x64, 0, 0, 0, 6, 0, 1, 0, tracks.size.toByte(), 0x01, 0xE0.toByte())
        return tracks.fold(h) { a, t -> a + t }
    }

    @Test fun picksMelodyTrackWithLyricsAndTempo() {
        // track 0：tempo 120（500000 us）
        val t0 = track {
            vlq(this, 0); write(byteArrayOf(0xFF.toByte(), 0x51, 3, 0x07, 0xA1.toByte(), 0x20))
        }
        // track 1：人聲旋律 10 個音，每個 1 拍，帶歌詞；用 running status
        val words = listOf("一", "二", "三", "四", "五", "六", "七", "八", "九", "十")
        val t1 = track {
            for ((i, w) in words.withIndex()) {
                val wb = w.toByteArray()
                vlq(this, 0); write(0xFF); write(0x05); vlq(this, wb.size.toLong()); write(wb)
                vlq(this, 0)
                if (i == 0) write(0x90)
                write(60 + i); write(100)
                vlq(this, 480); write(60 + i); write(0)   // running status, vel 0 = note off
            }
        }
        // track 2：和弦伴奏（三個音同時），不該被選
        val t2 = track {
            for (i in 0 until 10) {
                vlq(this, 0); write(0x91); write(48); write(80)
                vlq(this, 0); write(0x91); write(52); write(80)
                vlq(this, 0); write(0x91); write(55); write(80)
                vlq(this, 960); write(0x81); write(48); write(0)
                vlq(this, 0); write(0x81); write(52); write(0)
                vlq(this, 0); write(0x81); write(55); write(0)
            }
        }
        val r = Midi.parse(file(t0, t1, t2))
        assertEquals(10, r.notes.size)
        assertEquals(60, r.notes[0].pitch)
        assertEquals(69, r.notes[9].pitch)
        assertEquals(500L, r.notes[1].startMs)
        assertEquals(500L, r.notes[1].durMs)
        assertEquals("一", r.notes[0].text)
        assertEquals("十", r.notes[9].text)

        // 依歌詞行分句：第 0、5 個音各開一行
        val ph = Midi.toPhrases(r.notes, listOf(0L, 2500L))
        assertEquals(2, ph.size)
        assertEquals(5, ph[0].notes.size)
        // 沒行資訊 → 音符連續 → 一句
        assertEquals(1, Midi.toPhrases(r.notes).size)
    }

    @Test fun qrcPlaintext() {
        val qrc = """<?xml version="1.0" encoding="utf-8"?><QrcInfos><LyricInfo><Lyric_1 LyricType="1" LyricContent="[ti:晴天]
[1000,900]故(1000,300)事(1300,600)
[2000,500]的(2000,500)
"/></LyricInfo></QrcInfos>"""
        val lines = Lrc.parse(qrc)
        assertEquals(2, lines.size)
        assertEquals("故事", lines[0].text)
        assertEquals(1300L, lines[0].words[1].startMs)
        assertEquals(600L, lines[0].words[1].durMs)
        assertTrue(lines[1].words.isNotEmpty())
    }
}
