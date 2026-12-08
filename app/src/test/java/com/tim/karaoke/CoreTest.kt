package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class CoreTest {
    private fun voice(f0: Double, sr: Int, n: Int): FloatArray {
        val harm = doubleArrayOf(1.0, 1.4, 0.6, 0.3)   // 第二諧波比基頻強，考驗八度錯誤
        val rnd = java.util.Random(1)
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            var s = 0.0
            for (k in harm.indices) s += harm[k] * sin(2 * PI * f0 * (k + 1) * t)
            (s / 3.3 + 0.03 * rnd.nextGaussian()).toFloat()
        }
    }

    @Test fun yinDetectsVocalRange() {
        val sr = 44100
        val yin = Yin(sr, 2048)
        for (midi in 40..81) {
            val f0 = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val hz = yin.detect(voice(f0, sr, 2048))
            assertTrue("midi $midi 沒偵測到", hz > 0)
            val err = PitchUtil.hzToMidi(hz) - midi
            assertTrue("midi $midi 誤差 ${err * 100} cents", abs(err) < 0.3)
        }
    }

    @Test fun yinSilenceReturnsNothing() {
        val rnd = java.util.Random(2)
        val noise = FloatArray(2048) { (0.1 * rnd.nextGaussian()).toFloat() }
        assertEquals(-1.0, Yin(44100, 2048).detect(noise), 0.0)
    }

    @Test fun foldedDiffAllowsOctave() {
        assertEquals(0.3, PitchUtil.foldedDiff(72.3, 60.0), 1e-9)
        assertEquals(-1.2, PitchUtil.foldedDiff(46.8, 60.0), 1e-9)
        assertEquals("C4", PitchUtil.midiName(60))
        assertEquals("A4", PitchUtil.midiName(69))
    }

    private val sample = """
        #TITLE:測試歌
        #ARTIST:Tester
        #BPM:300
        #GAP:1000
        : 0 4 0 你
        * 4 4 2 好
        - 10
        : 12 4 -1 嗎
        F 16 2 0 啊
        E
    """.trimIndent()

    @Test fun ultraStarParse() {
        val s = UltraStar.parse(sample)
        assertEquals("測試歌", s.title)
        assertEquals(2, s.phrases.size)
        val n = s.notes
        assertEquals(4, n.size)
        // 1 beat = 60000 / (300*4) = 50 ms
        assertEquals(1000L, n[0].startMs)
        assertEquals(200L, n[0].durMs)
        assertEquals(60, n[0].pitch)
        assertEquals(62, n[1].pitch)
        assertEquals('*', n[1].type)
        assertEquals(1600L, n[2].startMs)
        assertEquals(59, n[2].pitch)
        assertEquals("你好", s.phrases[0].text)
    }

    @Test fun ultraStarRoundTrip() {
        val s = UltraStar.parse(sample)
        val back = UltraStar.parse(UltraStar.write(s.title, s.artist, s.phrases))
        assertEquals(s.notes.size, back.notes.size)
        for ((a, b) in s.notes.zip(back.notes)) {
            assertTrue(abs(a.startMs - b.startMs) <= 10)
            assertTrue(abs(a.durMs - b.durMs) <= 10)
            assertEquals(a.pitch, b.pitch)
            assertEquals(a.type, b.type)
        }
        assertEquals(2, back.phrases.size)
    }

    @Test fun scorerCountsHitsAndOctaves() {
        val notes = UltraStar.parse(sample).notes
        val sc = Scorer(notes)
        // 第一個音 C4（1000~1200ms）：唱 C5（高八度）→ 命中
        for (t in 1000L until 1200L step 20) assertTrue(sc.addFrame(t, 72.2).hit)
        // 第二個音 D4（1200~1400）：一半唱對，一半沒聲音
        for (t in 1200L until 1300L step 20) sc.addFrame(t, 62.0)
        for (t in 1300L until 1400L step 20) sc.addFrame(t, Double.NaN)
        assertEquals(1.0, sc.noteScore(0), 1e-9)
        assertEquals(0.5, sc.noteScore(1), 1e-9)
        // 截至 1400ms：(1×200 + 0.5×200×2) / (200 + 400) = 2/3 → 原始 66.67，顯示曲線後 80 + 6.67×0.5
        assertEquals(83.33, sc.total(1400), 0.01)
        // 顯示曲線：0→0、45→60、60→80、100→100
        assertEquals(0.0, Scorer.curve(0.0), 1e-9)
        assertEquals(60.0, Scorer.curve(45.0), 1e-9)
        assertEquals(80.0, Scorer.curve(60.0), 1e-9)
        assertEquals(100.0, Scorer.curve(100.0), 1e-9)
        // 升 2 個半音後，原本唱的 62 對第一個音（目標 62）命中
        sc.keyShift = 2
        assertTrue(sc.addFrame(1050, 62.0).hit)
        // 自由唱音符不計分
        assertEquals(-1, sc.noteAt(500))
    }

    @Test fun lrcParsesKrcWords() {
        val krc = "[1000,800]<0,300,0>你<300,500,0>好\n[2000,500]<0,500,0>嗎"
        val lines = Lrc.parse(krc)
        assertEquals(2, lines.size)
        assertEquals("你好", lines[0].text)
        assertEquals(1300L, lines[0].words[1].startMs)
    }

    @Test fun generatorMakesNotesPerWordAndSplitsMelisma() {
        // 0~3 s 音高軌跡：0.5~1.0 s 唱 60；1.0~1.3 s 唱 64、1.3~1.6 s 唱 65（同一個字轉音）
        val track = FloatArray(300) { Float.NaN }
        for (i in 50 until 100) track[i] = 60.1f
        for (i in 100 until 130) track[i] = 63.9f
        for (i in 130 until 160) track[i] = 65.2f
        val lines = listOf(
            LyricLine(500, "你好", listOf(Word(500, 500, 0, 1), Word(1000, 600, 1, 2))),
            LyricLine(2000, "啊", listOf(Word(2000, 500, 0, 1))),   // 沒聲音 → 自由唱
        )
        val ph = NoteGenerator.generate(track, lines)
        assertEquals(2, ph.size)
        val n = ph[0].notes
        assertEquals(listOf(60, 64, 65), n.map { it.pitch })
        assertEquals(listOf("你", "好", "~"), n.map { it.text })
        assertEquals(500L, n[0].startMs)
        assertEquals(1600L, n.last().endMs)
        assertEquals('F', ph[1].notes[0].type)
        // 產生的檔案可再讀回
        val back = UltraStar.parse(UltraStar.write("t", "a", ph))
        assertEquals(4, back.notes.size)
    }
}
