package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 學旋律 v3：Kotlin 移植要跟 Python 原型（pitch_algo.py v3.1）算出一樣的結果。
 * 對照資料 src/test/resources/v3_*.txt 由 make_fixture.py 用 pitch_algo.py 產生：
 * 合成聲音含 漸弱顫音長音、第二諧波很強的 D4、快速換音、雜訊、A4。
 */
class LearnV3Test {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()

    /** 跟 App 錄音時一樣，每 10 ms 一窗做 YIN、存局部谷 */
    private fun rawFromPcm(): NoteGenerator.RawTrack {
        val b = ByteBuffer.wrap(res("v3_pcm.f32")).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val pcm = FloatArray(b.remaining()).also { b.get(it) }
        val sr = 11025
        val n = ((pcm.size * 1000L + sr * 10 - 1) / (sr * 10)).toInt()
        val yin = Yin(sr, 512, fmin = 80.0, fmax = 1000.0, threshold = 0.2)
        val raw = NoteGenerator.RawTrack(n).apply { hasValleys = true }
        val win = FloatArray(512)
        val V = NoteGenerator.RawTrack.V
        val lags = IntArray(V); val qs = FloatArray(V); val ms = FloatArray(V)
        for (k in 0 until n) {
            val st = (k.toLong() * sr * 10 / 1000).toInt()
            for (j in 0 until 512) win[j] = if (st + j < pcm.size) pcm[st + j] else 0f
            val r = PitchUtil.rms(win, 0, 512).toFloat()
            raw.rms[k] = r
            if (r >= 0.0015f) {
                yin.analyze(win)
                val c = yin.valleys(V, lags, qs, ms)
                raw.vN[k] = c.toByte()
                for (q in 0 until c) { raw.vLag[k * V + q] = lags[q].toShort(); raw.vQ[k * V + q] = qs[q]; raw.vMidi[k * V + q] = ms[q] }
            }
        }
        return raw
    }

    private fun readNotes(name: String) = String(res(name)).trim().lines().map { l -> l.trim().split(" ").map { it.toLong() } }

    @Test fun trackMatchesPython() {
        val y = LearnV3.track(rawFromPcm())
        val ref = String(res("v3_track.txt")).trim().lines().map { it.trim().toFloat() }
        assertEquals(ref.size, y.size)
        var voicedDiff = 0; var maxErr = 0f
        for (i in y.indices) {
            val a = !y[i].isNaN(); val b = ref[i] >= 0f
            if (a != b) voicedDiff++ else if (a) maxErr = maxOf(maxErr, kotlin.math.abs(y[i] - ref[i]))
        }
        assertTrue("有無音高不同的格數 $voicedDiff", voicedDiff <= 3)
        assertTrue("音高最大誤差 $maxErr", maxErr < 0.05f)
    }

    @Test fun notesMatchPython() {
        val y = LearnV3.track(rawFromPcm())
        val free = LearnV3.notes(y).map { listOf(it.startMs, it.endMs, it.pitch.toLong()) }
        assertEquals(readNotes("v3_notes.txt"), free)
        val words = listOf(longArrayOf(500, 1500), longArrayOf(1500, 2500), longArrayOf(2900, 4100), longArrayOf(4400, 5840))
        val byWord = LearnV3.notes(y, words).map { listOf(it.startMs, it.endMs, it.pitch.toLong()) }
        assertEquals(readNotes("v3_word_notes.txt"), byWord)
    }

    /** 第二諧波很強的 D4（MIDI 62）不能被判成高八度 D5 */
    @Test fun strongSecondHarmonicStaysLow() {
        val notes = LearnV3.notes(LearnV3.track(rawFromPcm()))
        val d4 = notes.first { it.startMs in 2700..3000 }
        assertEquals(62, d4.pitch)
    }

    @Test fun rawWithValleysRoundTrips() {
        val raw = rawFromPcm()
        val back = NoteGenerator.decodeRaw(NoteGenerator.encodeRaw(raw))
        assertTrue(back.hasValleys)
        assertEquals(raw.vN.toList(), back.vN.toList())
        assertEquals(raw.vMidi.toList(), back.vMidi.toList())
        val y1 = LearnV3.track(raw); val y2 = LearnV3.track(back)
        for (i in y1.indices) assertTrue(y1[i] == y2[i] || (y1[i].isNaN() && y2[i].isNaN()))
    }

    @Test fun generateKeepsLyricsOnWords() {
        val y = LearnV3.track(rawFromPcm())
        val line = LyricLine(500, "啊啊", listOf(Word(500, 1000, 0, 1), Word(1500, 1000, 1, 2)))
        val ph = LearnV3.generate(y, listOf(line))
        assertEquals(1, ph.size)
        assertEquals("啊", ph[0].notes[0].text)
        assertTrue(ph[0].notes.all { it.pitch == 57 })
    }
}
